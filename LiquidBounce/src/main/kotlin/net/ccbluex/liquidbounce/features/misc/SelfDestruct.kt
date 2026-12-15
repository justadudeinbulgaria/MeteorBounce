/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */
package net.ccbluex.liquidbounce.features.misc

import com.mojang.blaze3d.platform.IconSet
import kotlinx.coroutines.cancel
import net.ccbluex.liquidbounce.api.core.ioScope
import net.ccbluex.liquidbounce.api.services.client.UpdateInstaller
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.features.addon.AddonInstaller
import net.ccbluex.liquidbounce.features.addon.AddonManager
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.EventManager.callEvent
import net.ccbluex.liquidbounce.event.events.ClientShutdownEvent
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatService
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthController
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthVaults
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionModManager
import net.ccbluex.liquidbounce.frankenstein.scripts.ScriptManager
import net.ccbluex.liquidbounce.frankenstein.split.SplitClientManager
import net.ccbluex.liquidbounce.frankenstein.split.SplitProfileIsolator
import net.ccbluex.liquidbounce.integration.interop.BridgeSessionDiscovery
import net.ccbluex.liquidbounce.integration.interop.mcp.McpBlueprintBuilder
import net.ccbluex.liquidbounce.integration.screen.ScreenManager
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.modmenu.ModMenuCompatibility
import net.fabricmc.loader.impl.FabricLoaderImpl
import net.minecraft.SharedConstants
import java.lang.Thread.sleep
import kotlin.concurrent.thread
import kotlin.io.path.deleteIfExists

private val modMenuPresent = runCatching {
    Class.forName("com.terraformersmc.modmenu.ModMenu")
    true
}.getOrDefault(false)

object SelfDestruct {

    @Volatile
    var isDestructed = false

    /**
     * Attempt to destruct the client
     */
    @JvmOverloads
    fun destructClient(wipe: Boolean = false) {
        isDestructed = true
        mc.schedule(::restoreVanilla)

        if (modMenuPresent) {
            for (id in arrayOf("liquidbounce", "mcef", "meteor-client", "wurst")) {
                ModMenuCompatibility.INSTANCE.removeModUnchecked(id)
            }
        }

        mc.gui.hud.chat.recentChat.removeIf {
            it.startsWith(CommandManager.GlobalSettings.prefix)
        }

        runCatching { SplitClientManager.onSelfDestruct(wipe = wipe) }

        // Cancel all async tasks and stop the script watcher daemon before wiping disk
        ioScope.cancel()
        runCatching { ScriptManager.shutdown() }
        runCatching { AntiCheatService.onSelfDestruct() }
        runCatching { ServerAuthController.clearSessionSecrets() }
        runCatching { ServerAuthVaults.active.clearSessionSecrets() }
        runCatching { McpBlueprintBuilder.emergencyStop() }
        runCatching { BridgeSessionDiscovery.clearLiveSession(removeBridgeScript = true) }

        callEvent(ClientShutdownEvent)
        EventManager.unregisterAll()

        // Disable all modules
        // Be careful to not trigger ConfigManager saving, but this should be prevented by [isDestructed]
        // and unregistering all events
        for (module in ModuleManager) {
            module.enabled = false
        }
        ModuleManager.clear()
    }

    private fun restoreVanilla() {
        ScreenManager.restoreOriginalScreen()
        mc.updateTitle()
        mc.window.setIcon(
            mc.vanillaPackResources,
            if (SharedConstants.getCurrentVersion().stable()) IconSet.RELEASE else IconSet.SNAPSHOT
        )
    }

    fun wipeClient() = thread(name = "wipe-client") {
        // Wait for the client to be destructed
        sleep(1000L)

        // Ensure script watcher daemon is stopped so it never recreates scripts/
        runCatching { ScriptManager.shutdown() }

        // Clear log folder
        mc.gameDirectory.resolve("logs").listFiles()?.forEach {
            runCatching {
                it.delete()
            }
        }

        // Delete LiquidBounce folder and its content
        runCatching {
            ConfigSystem.rootFolder.deleteRecursively()
        }

        val idsToWipe = buildSet {
            add("liquidbounce")
            AddonManager.addons.forEach { add(it.id) }
        }

        FabricLoaderImpl.INSTANCE.allMods.filter {
            it.metadata.id in idsToWipe
        }.forEach { mod ->
            // Delete JAR file
            runCatching {
                val origin = mod.origin

                for (path in origin.paths) {
                    runCatching {
                        path.deleteIfExists()
                    }
                }
            }

            // Remove from Fabric Loader Impl
            runCatching {
                FabricLoaderImpl.INSTANCE.modsInternal.remove(mod)
            }
        }

        // Jars staged this session belong to no mod container yet.
        AddonInstaller.wipeManagedJars()
        UpdateInstaller.wipeManagedFiles()
        CompanionModManager.wipeStagingFiles()
        runCatching { SplitProfileIsolator.wipeSplitClientArtifacts(mc.gameDirectory.toPath()) }

        // History clear
        mc.gui.hud.chat.clearMessages(true)
    }

}
