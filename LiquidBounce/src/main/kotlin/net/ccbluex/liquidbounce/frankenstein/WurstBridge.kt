/*
 * Wurst Bridge controller.
 *
 * Waits for LiquidBounce to finish initializing, then bootstraps the headless
 * Wurst sandbox (no Wurst mixins, GUI or analytics) and adapts Wurst hacks
 * into LiquidBounce modules.
 */
package net.ccbluex.liquidbounce.frankenstein

import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstEventTransmuter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.minecraft.server.packs.resources.ReloadableResourceManager
import net.wurstclient.WurstClient
import net.wurstclient.hack.Hack
import net.wurstclient.hacks.AltGuiHack
import net.wurstclient.hacks.ClickGuiHack
import net.wurstclient.hacks.ItemGeneratorHack
import net.wurstclient.hacks.NavigatorHack
import net.wurstclient.hacks.XpGuiHack

object WurstBridge : EventListener {

    enum class SandboxState { OFFLINE, ONLINE, FAILED }

    @Volatile
    var sandboxState = SandboxState.OFFLINE
        private set

    @Volatile
    var sandboxFailure: String? = null
        private set

    @Volatile
    private var initialized = false

    /**
     * Hacks that open Wurst's own GUI screens. The merged client uses
     * LiquidBounce's UI, so these are never adapted.
     *
     * ItemGenerator is excluded too: it floods creative-mode slot packets every
     * tick, which malforms on the ViaFabricPlus-bridged local connection and
     * kicks the client from its own singleplayer world.
     */
    private val skippedHacks = setOf(
        ClickGuiHack::class.java,
        NavigatorHack::class.java,
        ItemGeneratorHack::class.java,
        AltGuiHack::class.java,
        XpGuiHack::class.java,
    )

    fun register() {
        handler<GameTickEvent> { maybeInitialize() }
        logger.info("[Frankenstein] Wurst bridge registered; waiting for LiquidBounce initialization.")
    }

    private var staggerTicks = 0

    private fun maybeInitialize() {
        if (initialized) return
        if (!LiquidBounce.isInitialized) return
        // Wait for Meteor sandbox to finish on an earlier tick and yield 1 frame
        // so boot-to-title animations stay fluid instead of combining both bootstraps in one tick.
        if (FrankensteinBridge.sandboxState == FrankensteinBridge.SandboxState.OFFLINE) return
        if (staggerTicks < 2) {
            staggerTicks++
            return
        }

        initialized = true
        logger.info("[Frankenstein] Bootstrapping headless Wurst sandbox.")

        try {
            WurstClient.INSTANCE.initialize()
            registerTranslator()
            registerRealHacks()
            WurstEventTransmuter.register()
            // Also registered by the Meteor bridge; guarded, but needed here so LiquidBounce/Wurst
            // families still work when the Meteor sandbox fails to start
            InterconnectManager.register()
            sandboxState = SandboxState.ONLINE
            logger.info("[Frankenstein] Headless Wurst sandbox online.")
        } catch (t: Throwable) {
            sandboxState = SandboxState.FAILED
            sandboxFailure = t.message ?: t.javaClass.simpleName
            logger.error("[Frankenstein] Failed to initialize headless Wurst sandbox.", t)
        }
    }

    /**
     * Hooks Wurst's translator into resource reloads so Wurst's own
     * translation files (embedded under assets/wurst) actually load,
     * and runs one load immediately since the initial reload already
     * happened by the time the sandbox boots.
     */
    private fun registerTranslator() {
        runCatching {
            val resourceManager = mc.resourceManager
            if (resourceManager is ReloadableResourceManager) {
                resourceManager.registerReloadListener(WurstClient.INSTANCE.translator)
            }
            WurstClient.INSTANCE.translator.onResourceManagerReload(resourceManager)
        }.onFailure {
            logger.warn("[Frankenstein] Could not load Wurst translations: {}", it.message)
        }
    }

    private fun registerRealHacks() {
        for (hack: Hack in WurstClient.INSTANCE.hax.allHax) {
            if (hack.javaClass in skippedHacks) continue
            try {
                WurstHackAdapter.wrap(hack)
            } catch (t: Throwable) {
                logger.warn("[Frankenstein] Failed to adapt Wurst hack {}: {}", hack.name, t.message)
            }
        }
        logger.info("[Frankenstein] Wurst hacks exposed in LiquidBounce UI.")
    }
}
