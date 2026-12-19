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

package net.ccbluex.liquidbounce.features.command.commands.client

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import meteordevelopment.meteorclient.addons.AddonManager
import meteordevelopment.meteorclient.systems.modules.Modules
import net.ccbluex.liquidbounce.features.command.CommandRegistrar
import net.ccbluex.liquidbounce.features.command.arguments.ClientStringArgumentType
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.CmdLiteralScope
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.features.command.brigadier.register
import net.ccbluex.liquidbounce.features.command.brigadier.suggestions
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.AddonInventory
import net.ccbluex.liquidbounce.frankenstein.auth.AuthCommandRegistrar
import net.ccbluex.liquidbounce.frankenstein.autoconfig.AutoConfigCommandRegistrar
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.CevFeatures
import net.ccbluex.liquidbounce.frankenstein.FrankensteinBridge
import net.ccbluex.liquidbounce.frankenstein.WurstBridge
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionModIntegrations
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionModManager
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionStateFile
import net.ccbluex.liquidbounce.frankenstein.goals.GoalCommandRegistrar
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.ccbluex.liquidbounce.frankenstein.modules.GhostFlight
import net.ccbluex.liquidbounce.frankenstein.modules.GhostKillAura
import net.ccbluex.liquidbounce.frankenstein.modules.OpSecCommandRegistrar
import net.ccbluex.liquidbounce.frankenstein.scripts.ScriptManager
import net.ccbluex.liquidbounce.frankenstein.scripts.ScriptState
import net.ccbluex.liquidbounce.frankenstein.smart.SmartReports
import net.ccbluex.liquidbounce.frankenstein.split.SplitAccountMode
import net.ccbluex.liquidbounce.frankenstein.split.SplitClientManager
import net.ccbluex.liquidbounce.frankenstein.split.SplitCommandResult
import net.ccbluex.liquidbounce.frankenstein.split.SplitCommandType
import net.ccbluex.liquidbounce.frankenstein.split.SplitLaunchRequest
import net.ccbluex.liquidbounce.frankenstein.split.SplitLayout
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerCommand
import net.ccbluex.liquidbounce.frankenstein.split.SplitRole
import net.ccbluex.liquidbounce.frankenstein.split.SplitStatusSnapshot
import net.ccbluex.liquidbounce.integration.backend.isBrowserDisabled
import net.ccbluex.liquidbounce.integration.interop.ClientInteropServer
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.McpStatusView
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.buildMcpStatusView
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.SplitHudComponent
import net.ccbluex.liquidbounce.utils.client.MessageMetadata
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.ccbluex.liquidbounce.utils.client.warning
import net.ccbluex.liquidbounce.utils.input.inputByName
import net.ccbluex.liquidbounce.utils.text.asText
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import net.wurstclient.WurstClient
import java.util.Locale

/**
 * MeteorBounce Command
 *
 * Reports the state of the headless Meteor and Wurst sandboxes (modules loaded and adapted into the
 * LiquidBounce UI, ghost module sync, Meteor addons), manages interconnect families and opens the
 * CevAPI screens.
 */
@Suppress("TooManyFunctions")
object CommandMeteorBounce : CommandRegistrar {

    private val metadata = MessageMetadata(id = "CMeteorBounce", remove = false)

    private fun say(text: Component) {
        if (NullableBypass.mc() == null) {
            logger.info("(Chat) ${text.string}")
            return
        }
        chat(text, metadata = metadata)
    }

    private val familyIds = suggestions<ClientCommandSource> { InterconnectManager.getAllFamilies().map { it.id } }

    @Suppress("LongMethod")
    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) {
        dispatcher.register("meteorbounce", aliases = listOf("mb", "frankenstein")) {
            exec {
                reportMeteorSandbox()
                reportWurstSandbox()
                reportInterconnect()
                reportBaritone()
                reportCredits()
                1
            }
            literal("credits") {
                exec {
                    say(regular("--- MeteorBounce Credits ---"))
                    say(variable("LiquidBounce").append(regular(" by CCBlueX (base client & systems)")))
                    say(variable("Meteor Client").append(regular(" by Meteor Development (modules & render)")))
                    say(variable("Wurst").append(regular(" by Wurst-Imperium (hacks & utility)")))
                    say(variable("Wurst7-CevAPI").append(regular(" by cev (extended hacks, utilities & exploits)")))
                    say(variable("ThunderHack-Recode").append(regular(" by Pan4ur (optimized HvH & combat engines)")))
                    say(variable("Anubis 0.9.9").append(regular(" by 4ldenz (GPL-3.0 — PvP combat, procedural visuals, AntiVanish & finders)")))
                    say(variable("Baritone").append(regular(" by leijurv, Brady & contributors, Meteor's fork (pathfinding)")))
                    1
                }
            }
            literal("thunder", aliases = listOf("thunderhack", "th")) {
                exec {
                    say(regular("=== ThunderHack-Recode HvH Modules & Optimizations ==="))
                    say(regular("Author: ").append(variable("Pan4ur (ThunderHack-Recode)")))
                    say(
                        regular("Modules [TH]: ")
                            .append(variable("AutoAnchor, ThunderCrystal, PistonAura, Blocker, HoleSnap, BowPop, FastLatency"))
                    )
                    say(
                        regular("Optimizations: ").append(
                            variable("8-corner fast exposure, dead crystal packet tracker, bounding-box motion extrapolation")
                        )
                    )
                    1
                }
            }
            literal("anubis", aliases = listOf("anubisplus")) {
                exec {
                    say(regular("=== Anubis 0.9.9 Native Ports ==="))
                    say(regular("Author: ").append(variable("4ldenz (Anubis 0.9.9, GPL-3.0-only)")))
                    say(
                        regular("Visuals [ANUBIS]: ")
                            .append(variable("TargetEsp, FloatingRelics, RelicParticles, WeaponInspect"))
                    )
                    say(
                        regular("Combat [ANUBIS]: ").append(
                            variable("ShieldBreaker, CrystalOptimizer, HoverTotem, AutoInvTotem, KeyThrow, FriendGuard, MaceSwap, SpearSwap")
                        )
                    )
                    say(
                        regular("SMP & Utility [ANUBIS]: ").append(
                            variable("AntiVanish, PlayerDetection, SpawnerNametags, NetheriteFinder, PrimeChunkFinder, CoordSnapper, AntiTrap")
                        )
                    )
                    1
                }
            }
            literal("cev", aliases = listOf("cevapi")) {
                exec {
                    say(regular("=== CevAPI Optional Features & HUD ==="))
                    say(regular("1. QuickShulker & ChestSearch: ").append(variable("Use .mb shulker / .cev chestsearch")))
                    say(regular("2. Opponent Inspector: ").append(variable("Use .mb oppstats or .oppstats")))
                    say(regular("3. Dynamic WorldMap: ").append(variable("Use .mb map or .worldmap")))
                    say(
                        regular("4. Retro Windows XP / AltGUI: ")
                            .append(variable("Current: ${CevFeatures.preferredAltGui.name} (use .cev guimode)"))
                    )
                    say(regular("5. Container UI-Utils Suite: ").append(variable("Use .mb uiutils / .mb serverintel")))
                    1
                }
            }
            literal("addons", aliases = listOf("addon")) {
                exec {
                    reportAddons()
                    1
                }
            }
            literal("scripts", aliases = listOf("script", "js")) {
                exec {
                    reportScripts()
                    1
                }
                literal("reload") {
                    exec {
                        val snap = ScriptManager.reloadAll()
                        val loaded = snap.scripts.count { it.state == ScriptState.LOADED }
                        say(regular("Reloaded scripts: ").append(variable("$loaded/${snap.scripts.size} loaded")))
                        1
                    }
                }
                literal("example") {
                    exec {
                        val snap = ScriptManager.createStarterScript()
                        say(regular("Created starter script in ").append(variable(snap.scriptsDir)))
                        1
                    }
                }
                literal("enable") {
                    argument("name", ClientStringArgumentType.word()) { nameArg ->
                        exec { ctx ->
                            val target = ctx.get(nameArg)
                            ScriptManager.setScriptEnabled(target, true)
                            say(regular("Enabled script ").append(variable(target)))
                            1
                        }
                    }
                }
                literal("disable") {
                    argument("name", ClientStringArgumentType.word()) { nameArg ->
                        exec { ctx ->
                            val target = ctx.get(nameArg)
                            ScriptManager.setScriptEnabled(target, false)
                            say(regular("Disabled script ").append(variable(target)))
                            1
                        }
                    }
                }
                literal("run") {
                    argument("invocation", StringArgumentType.greedyString()) { invocationArg ->
                        exec { ctx ->
                            val tokens = ctx.get(invocationArg).trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                            if (tokens.isEmpty()) {
                                say(warning("Usage: .mb scripts run <command> [args...]"))
                            } else {
                                runScriptCommand(tokens.first(), tokens.drop(1))
                            }
                            1
                        }
                    }
                }
            }
            literal("mods", aliases = listOf("companions", "companion")) {
                exec {
                    openCompanionModsScreen()
                    1
                }
                literal("status") {
                    exec {
                        reportCompanionModsStatus()
                        1
                    }
                }
            }
            literal("families") {
                exec {
                    listFamilies()
                    1
                }
            }
            literal("smart", aliases = listOf("conflicts")) {
                exec {
                    SmartReports.reportSmart(metadata)
                    1
                }
            }
            literal("perf", aliases = listOf("costs")) {
                exec {
                    SmartReports.reportCosts(metadata)
                    1
                }
            }
            literal("multideploy") {
                argument("family", ClientStringArgumentType.word(), familyIds) { family ->
                    argument("enabled", BoolArgumentType.bool()) { enabled ->
                        exec { ctx ->
                            toggleMultiDeploy(ctx.get(family), ctx.get(enabled))
                            1
                        }
                    }
                }
            }
            familyAction("deploy", ::deployTogether)
            familyAction("disarm", ::disarmFamily)
            familyAction("sync", ::syncOptions)
            registerMcpSubcommands(::say)
            registerAcSubcommands(::say)
            GoalCommandRegistrar.register(this, ::say)
            OpSecCommandRegistrar.register(this, ::say)
            AuthCommandRegistrar.register(this, ::say)
            AutoConfigCommandRegistrar.registerOn(this, ::say)
            SplitCliRegistrar.register(this, ::say)
            cevShortcuts()
        }
    }

    private fun CmdLiteralScope.familyAction(name: String, action: (String) -> Unit) {
        literal(name) {
            argument("family", ClientStringArgumentType.word(), familyIds) { family ->
                exec { ctx ->
                    action(ctx.get(family))
                    1
                }
            }
        }
    }

    /** The CevAPI screens, also reachable as `.mb <screen>`. */
    private fun CmdLiteralScope.cevShortcuts() {
        literal("map", aliases = listOf("worldmap")) {
            cevScreen("Opening dynamic fullscreen WorldMap...", "Failed to open WorldMap", CevFeatures::openWorldMap)
        }
        literal("oppstats", aliases = listOf("inspect")) {
            cevScreen("Opening Opponent Inspector...", "Failed to open Opponent Inspector", CevFeatures::openOpponentInspector)
        }
        literal("xpgui") {
            cevScreen("Opening retro Windows XP ClickGUI...", "Failed to open XP GUI", CevFeatures::openXpGui)
        }
        literal("altgui") {
            cevScreen("Opening Meteor-style AltGUI...", "Failed to open AltGUI", CevFeatures::openAltGui)
        }
        literal("uiutils") {
            cevScreen(
                "Opening UI-Utils Command & Plugin Scanner...", "Failed to open UI-Utils Scanner",
                CevFeatures::openUiUtilsScanner
            )
        }
        literal("serverintel") {
            exec {
                runCevToggle("ServerIntel scanner", "Failed to toggle ServerIntel", CevFeatures::toggleServerIntel)
                1
            }
        }
        literal("shulker") {
            exec {
                runCevAction("Failed to trigger QuickShulker", CevFeatures::openQuickShulker) { it }
                1
            }
        }
        literal("keyboard", aliases = listOf("keymap", "keybinds", "bindsui")) {
            cevScreen(
                "Opening Visual Keyboard Layout Assignment UI...", "Failed to open Keyboard Assignment UI",
                CevFeatures::openKeyboardBinds
            )
        }
        literal("ui", aliases = listOf("settings", "cevuielements")) {
            cevScreen("Opening Cev UI & Graphics Settings...", "Failed to open Cev UI Settings", CevFeatures::openCevUiSettings)
        }
    }

    private fun reportMeteorSandbox() {
        when (FrankensteinBridge.sandboxState) {
            FrankensteinBridge.SandboxState.ONLINE ->
                say(
                    regular("Meteor sandbox: ")
                        .append("ONLINE".asText().withStyle(ChatFormatting.GREEN)))

            FrankensteinBridge.SandboxState.FAILED ->
                say(
                    regular("Meteor sandbox: ")
                        .append(markAsError("FAILED"))
                        .append(regular(" (${FrankensteinBridge.sandboxFailure ?: "unknown error"})")))

            FrankensteinBridge.SandboxState.OFFLINE ->
                say(regular("Meteor sandbox: ").append(warning("OFFLINE")))
        }

        if (FrankensteinBridge.sandboxState != FrankensteinBridge.SandboxState.ONLINE) {
            return
        }

        val loaded = runCatching { Modules.get().getAll().size }.getOrDefault(0)
        val active = runCatching { Modules.get().getActive().size }.getOrDefault(0)
        val adapted = ModuleManager.filter { it is MeteorModuleAdapter }.size

        say(regular("Meteor modules: ")
            .append(variable("$loaded loaded"))
            .append(regular(", "))
            .append(variable("$adapted adapted"))
            .append(regular(" into the client UI, "))
            .append(variable("$active active")))

        say(regular("Ghost sync: ")
            .append(regular("KillAura="))
            .append(ghostState(GhostKillAura.isActive))
            .append(regular(", "))
            .append(regular("Fly="))
            .append(ghostState(GhostFlight.isActive)))

        val addons = runCatching { AddonManager.ADDONS.map { it.name } }.getOrDefault(emptyList())
        if (addons.isEmpty()) {
            say(regular("Meteor addons: ").append(warning("none loaded")))
        } else {
            say(regular("Meteor addons: ").append(variable(addons.joinToString(", "))))
        }

        say(regular("Two clients, one jar.").withStyle(ChatFormatting.ITALIC))
    }

    private fun reportWurstSandbox() {
        when (WurstBridge.sandboxState) {
            WurstBridge.SandboxState.ONLINE ->
                say(
                    regular("Wurst sandbox: ")
                        .append("ONLINE".asText().withStyle(ChatFormatting.GREEN)))

            WurstBridge.SandboxState.FAILED ->
                say(
                    regular("Wurst sandbox: ")
                        .append(markAsError("FAILED"))
                        .append(regular(" (${WurstBridge.sandboxFailure ?: "unknown error"})")))

            WurstBridge.SandboxState.OFFLINE ->
                say(regular("Wurst sandbox: ").append(warning("OFFLINE")))
        }

        if (WurstBridge.sandboxState != WurstBridge.SandboxState.ONLINE) {
            return
        }

        val wurstLoaded = runCatching { WurstClient.INSTANCE.hax.allHax.size }.getOrDefault(0)
        val wurstActive = runCatching {
            WurstClient.INSTANCE.hax.allHax.count { it.isEnabled }
        }.getOrDefault(0)
        val wurstAdapted = ModuleManager.filter { it is WurstHackAdapter }.size

        say(regular("Wurst hacks: ")
            .append(variable("$wurstLoaded loaded"))
            .append(regular(", "))
            .append(variable("$wurstAdapted adapted"))
            .append(regular(" into the client UI, "))
            .append(variable("$wurstActive active")))

        say(regular("Three clients, one jar.").withStyle(ChatFormatting.ITALIC))
    }

    @Suppress("CognitiveComplexMethod")
    private fun reportAddons() {
        val snap = AddonInventory.snapshot()
        say(regular("=== Add-ons ==="))
        say(regular("LiquidBounce add-ons (${snap.liquidbounce.size}): ").append(regular("jars with a 'liquidbounce' entrypoint in mods/")))
        for (addon in snap.liquidbounce) {
            val color = if (addon.state == "LOADED") ChatFormatting.GREEN else ChatFormatting.RED
            say(variable("  ${addon.name} ${addon.detail} ").append(regular("[${addon.state}]").withStyle(color)))
        }
        say(regular("Meteor add-ons (${snap.meteor.size}): ").append(regular("jars with a 'meteor' entrypoint in mods/ or meteor-addons/")))
        for (addon in snap.meteor) {
            say(variable("  ${addon.name}").append(regular(if (addon.detail.isEmpty()) "" else " by ${addon.detail}")))
        }
        say(regular("Wurst add-ons (${snap.wurst.size}): ").append(regular("jars with a 'wurst' entrypoint in mods/ or wurst-addons/")))
        for (addon in snap.wurst) {
            say(variable("  ${addon.name}").append(regular(if (addon.detail.isEmpty()) "" else " (${addon.detail})")))
        }
        snap.baritone?.let { baritone ->
            say(regular("Baritone: ").append(variable("${baritone.name} ${baritone.detail} ")).append(regular("[${baritone.state}]")))
        }
        if (snap.failed.isNotEmpty()) {
            say(warning("Isolated add-on failures (${snap.failed.size}):"))
            for (failure in snap.failed) {
                say(regular("  [${failure.ecosystem}] ${failure.name} (${failure.stage}): ${failure.error}").withStyle(ChatFormatting.RED))
            }
        }
        if (snap.liquidbounce.isEmpty() && snap.meteor.isEmpty() && snap.wurst.isEmpty() && snap.failed.isEmpty()) {
            say(warning("No add-ons loaded. Add-ons are picked up at start, so restart after adding one."))
        }
    }

    private fun reportScripts() {
        val snap = ScriptManager.snapshot()
        say(regular("=== Rhino JS Scripts ==="))
        say(regular("Directory: ").append(variable(snap.scriptsDir))
            .append(regular(if (snap.watchActive) " [Hot-Reload ON]" else " [Watcher OFF]")))
        if (snap.scripts.isEmpty()) {
            say(warning("No scripts found. Run '.mb scripts example' to generate a starter script."))
            return
        }
        for (script in snap.scripts) {
            val color = when (script.state) {
                ScriptState.LOADED -> ChatFormatting.GREEN
                ScriptState.DISABLED -> ChatFormatting.GRAY
                ScriptState.ERROR -> ChatFormatting.RED
            }
            val summary = " (${script.moduleNames.size} mod, ${script.commandNames.size} cmd)"
            say(variable("  ${script.name}").append(regular(summary)).append(regular(" [${script.state}]").withStyle(color)))
            script.error?.let { err ->
                say(regular("    error: $err").withStyle(ChatFormatting.RED))
            }
        }
    }

    private fun runScriptCommand(cmdName: String, args: List<String>) {
        val result = ScriptManager.executeScriptCommand(cmdName, args)
        if (!result.found) {
            say(warning("Unknown script command '$cmdName'. Use '.mb scripts' to inspect loaded scripts."))
        } else if (!result.success) {
            say(markAsError(result.message ?: "Script command '$cmdName' failed."))
        } else if (!result.message.isNullOrBlank()) {
            say(regular(result.message))
        }
    }

    private fun openCompanionModsScreen() {
        if (SelfDestruct.isDestructed) {
            say(warning("Companion Mod Manager is disabled."))
            return
        }
        if (ClientInteropServer.isSkipping || isBrowserDisabled) {
            say(warning("Companion Mod Manager UI is unavailable because the client browser or interop server is disabled. Use '.mb mods status' instead."))
            return
        }
        say(regular("Opening Companion Fabric Mods manager..."))
        mc.schedule {
            if (!SelfDestruct.isDestructed) {
                CustomScreenType.COMPANION_MODS.open()
            }
        }
    }

    private fun reportCompanionModsStatus() {
        val loadedMods = CompanionModIntegrations.currentLoadedMods()
        val lines = buildCompanionModsStatusLines(
            state = CompanionModManager.loadState(),
            loadedMods = loadedMods,
            enabledModules = CompanionModIntegrations.currentEnabledModuleNames(),
            restartRequired = CompanionModManager.restartRequired,
            disabled = CompanionModManager.isDisabled(),
        )
        for (line in lines) {
            if (line.startsWith("[WARN] ")) {
                say(warning(line.removePrefix("[WARN] ")))
            } else {
                say(regular(line))
            }
        }
    }

    internal fun buildCompanionModsStatusLines(
        state: CompanionStateFile,
        loadedMods: Map<String, String>,
        enabledModules: Set<String>,
        restartRequired: Boolean,
        disabled: Boolean,
    ): List<String> = buildList {
        add("=== Companion Fabric Mods ===")
        if (disabled) {
            add("[WARN] Downloader disabled via -D${CompanionModManager.DISABLE_PROPERTY}=true")
        }
        appendManagedModLines(state, loadedMods)
        appendIntegrationLines(loadedMods)
        appendOverlapHintLines(loadedMods.keys, enabledModules)
        add(
            if (restartRequired) {
                "[WARN] Restart required: yes (Fabric only loads/unloads mods at startup)"
            } else {
                "Restart required: no"
            }
        )
    }

    private fun MutableList<String>.appendManagedModLines(
        state: CompanionStateFile,
        loadedMods: Map<String, String>,
    ) {
        val loadedLower = loadedMods.keys.mapTo(HashSet()) { it.lowercase(Locale.ROOT) }
        val managedEntries = state.managed.values.toList()
        if (managedEntries.isEmpty()) {
            add("Managed companion mods: none")
            return
        }
        add("Managed companion mods (${managedEntries.size}):")
        for (entry in managedEntries) {
            val modIdLower = entry.fabricModId?.lowercase(Locale.ROOT)
            val status = if (modIdLower != null && modIdLower in loadedLower) "LOADED" else "PENDING RESTART"
            add("  ${entry.name} ${entry.versionNumber} (${entry.fileName}) [$status]")
        }
    }

    private fun MutableList<String>.appendIntegrationLines(loadedMods: Map<String, String>) {
        val integrations = CompanionModIntegrations.detectActiveIntegrations(loadedMods)
        if (integrations.isEmpty()) {
            add("Active integrations: none detected")
            return
        }
        add("Active integrations (${integrations.size}):")
        for (integration in integrations) {
            add("  ${integration.name} ${integration.version}: ${integration.status}")
        }
    }

    private fun MutableList<String>.appendOverlapHintLines(
        loadedModIds: Set<String>,
        enabledModules: Set<String>,
    ) {
        val hints = CompanionModIntegrations.computeOverlapHints(loadedModIds, enabledModules)
        if (hints.isEmpty()) {
            add("Overlap hints: none")
            return
        }
        add("Overlap hints (${hints.size}):")
        for (hint in hints) {
            add("[WARN]   ${hint.modName} (${hint.overlappingModules.joinToString(", ")}): ${hint.advice}")
        }
    }

    private fun ghostState(active: Boolean) =
        if (active) {
            "ON".asText().withStyle(ChatFormatting.GREEN)
        } else {
            "OFF".asText().withStyle(ChatFormatting.RED)
        }

    private fun reportBaritone() {
        val status = BaritoneService.status
        val source = status.source.name.lowercase().replaceFirstChar(Char::uppercase)
        say(regular("Baritone: ").append(variable(status.headline())).append(regular(" ($source)")))
    }

    private fun reportInterconnect() {
        val families = InterconnectManager.getAllFamilies()
        val multiDeployActive = families.count { it.multiDeploy }
        val activeCount = families.sumOf { it.memberNames.count { m -> ModuleManager[m]?.enabled == true } }
        say(
            regular("Interconnect: ")
                .append(variable("${families.size} families"))
                .append(regular(", "))
                .append(variable("$multiDeployActive multi-deploy enabled"))
                .append(regular(", "))
                .append(variable("$activeCount modules active")))
    }

    private fun reportCredits() {
        say(
            regular("Credits: ")
                .append(variable("LiquidBounce (CCBlueX)"))
                .append(regular(", "))
                .append(variable("Meteor (Meteor Development)"))
                .append(regular(", "))
                .append(variable("Wurst (Wurst-Imperium)"))
                .append(regular(", "))
                .append(variable("Wurst7-CevAPI (cev)"))
                .append(regular(", "))
                .append(variable("ThunderHack-Recode (Pan4ur)"))
                .append(regular(", "))
                .append(variable("Anubis 0.9.9 (4ldenz)")))
    }

    private fun listFamilies() {
        val families = InterconnectManager.getAllFamilies()
        say(regular("--- Interconnect Module Families (${families.size}) ---"))
        for (f in families) {
            val status = if (f.multiDeploy) " [MULTI-DEPLOY]" else " [EXCLUSIVE]"
            val sync = if (f.syncOptions) " [SYNC-ON]" else ""
            say(
                variable("⬥ ${f.displayName} (${f.id})")
                    .append(regular(status).withStyle(if (f.multiDeploy) ChatFormatting.GREEN else ChatFormatting.GRAY))
                    .append(regular(sync).withStyle(ChatFormatting.AQUA))
                    .append(regular(": ${f.memberNames.joinToString(", ")}")))
        }
    }

    private fun toggleMultiDeploy(familyName: String, enabled: Boolean) {
        val success = InterconnectManager.setMultiDeploy(familyName, enabled)
        if (success) {
            say(
                regular("Multi-Deploy for family ")
                    .append(variable(familyName))
                    .append(regular(" set to "))
                    .append(if (enabled) "ENABLED".asText().withStyle(ChatFormatting.GREEN) else "DISABLED".asText().withStyle(ChatFormatting.RED)))
        } else {
            say(markAsError("Family '$familyName' not found."))
        }
    }

    private fun deployTogether(familyName: String) {
        val deployed = InterconnectManager.deployTogether(familyName)
        if (deployed.isNotEmpty()) {
            say(
                regular("Deployed family ")
                    .append(variable(familyName))
                    .append(regular(" together: "))
                    .append(variable(deployed.joinToString(", "))))
        } else {
            say(markAsError("Failed to deploy family '$familyName'."))
        }
    }

    private fun disarmFamily(familyName: String) {
        val disabled = InterconnectManager.disarmFamily(familyName)
        say(
            regular("Disarmed family ")
                .append(variable(familyName))
                .append(regular(" (disabled: ${disabled.joinToString(", ")})")))
    }

    private fun syncOptions(familyName: String) {
        val count = InterconnectManager.syncFamilySettings(familyName, null)
        say(
            regular("Synchronized ")
                .append(variable("$count options"))
                .append(regular(" across family "))
                .append(variable(familyName)))
    }

    internal fun buildMcpStatusLines(status: McpStatusView = buildMcpStatusView()): List<String> =
        buildMcpStatusLinesInternal(status)
}

@Suppress("TooManyFunctions")
internal object SplitCliRegistrar {

    private val layoutSuggestions = suggestions<ClientCommandSource> { listOf("side", "top", "pip") }
    private val swapSuggestions = suggestions<ClientCommandSource> { listOf("swap", "true", "false") }
    private val joinSuggestions = suggestions<ClientCommandSource> { listOf("lan") }

    fun buildStatusLines(snapshot: SplitStatusSnapshot): List<String> = buildList {
        add("=== Split Client ===")
        add("Role: ${snapshot.role.name} | State: ${snapshot.state.name} | Slot: ${snapshot.slotId}")
        add(
            "Layout: ${snapshot.layout.name} | Swap: ${snapshot.swapSides} | " +
                "Borderless: ${snapshot.borderless} | FocusAudio: ${snapshot.focusFollowsAudio}",
        )
        add("FocusSwapKey: ${snapshot.focusSwapKey} | Heap: ${snapshot.secondaryHeapMb} MB")
        snapshot.childPid?.let { add("Peer PID: $it") }
        snapshot.pairingCode?.let { code ->
            add("Pairing Code: $code (port ${ClientInteropServer.PORT})")
        }
        snapshot.lastError?.takeIf { it.isNotBlank() }?.let { add("Last Error: $it") }
        SplitHudComponent.formatSummaryLines(snapshot).forEach { add("Summary: $it") }
        snapshot.peer?.let { peer ->
            val worldLabel = when {
                peer.isLanWorld -> "LAN"
                !peer.connectedServer.isNullOrBlank() -> peer.connectedServer
                else -> "Menu"
            }
            add(
                "Peer: ${peer.username} | World: $worldLabel | Mode: ${peer.companionMode.name}" +
                    (if (peer.opSecLocked) " [OPSEC LOCK]" else ""),
            )
        }
    }

    fun register(scope: CmdLiteralScope, say: (Component) -> Unit) {
        scope.literal("split") {
            exec {
                reportStatus(say)
                1
            }
            literal("status") {
                exec {
                    reportStatus(say)
                    1
                }
            }
            literal("gui") {
                exec {
                    openSplitClientScreen(say)
                    1
                }
            }
            registerSessionSubcommands(say)
            registerCompanionSubcommands(say)
            registerControlSubcommands(say)
        }
    }

    private fun CmdLiteralScope.registerSessionSubcommands(say: (Component) -> Unit) {
        literal("launch") {
            optional("username", ClientStringArgumentType.word()) { usernameArg ->
                optional("layout", ClientStringArgumentType.word(), suggests = layoutSuggestions) { layoutArg ->
                    exec { ctx ->
                        executeLaunch(ctx.get(usernameArg), ctx.get(layoutArg), say)
                        1
                    }
                }
            }
        }
        literal("layout") {
            argument("mode", ClientStringArgumentType.word(), suggests = layoutSuggestions) { modeArg ->
                optional("swap", ClientStringArgumentType.word(), suggests = swapSuggestions) { swapArg ->
                    exec { ctx ->
                        executeLayout(ctx.get(modeArg), ctx.get(swapArg), say)
                        1
                    }
                }
            }
        }
        literal("swap") {
            exec {
                reportResult(SplitClientManager.swapFocus(), say)
                1
            }
        }
        literal("bind") {
            argument("key", ClientStringArgumentType.word()) { keyArg ->
                exec { ctx ->
                    executeBind(ctx.get(keyArg), say)
                    1
                }
            }
        }
        literal("pair") {
            optional("port", IntegerArgumentType.integer(1, 65535)) { portArg ->
                optional("code", ClientStringArgumentType.word()) { codeArg ->
                    exec { ctx ->
                        executePair(ctx.get(portArg), ctx.get(codeArg), say)
                        1
                    }
                }
            }
        }
        literal("close") {
            exec {
                SplitClientManager.closeSecondary(killProcess = true)
                say(regular("[Split] Closed Split Client session and restored window layout."))
                1
            }
        }
    }

    private fun CmdLiteralScope.registerCompanionSubcommands(say: (Component) -> Unit) {
        literal("join") {
            optional("mode", ClientStringArgumentType.word(), suggests = joinSuggestions) { modeArg ->
                exec { ctx ->
                    executeJoin(ctx.get(modeArg), say)
                    1
                }
            }
        }
        literal("login") {
            exec {
                reportResult(SplitClientManager.triggerVaultLoginOnSecondary(), say)
                1
            }
        }
        literal("follow") {
            optional("radius", DoubleArgumentType.doubleArg(1.0, 64.0), default = 3.0) { radiusArg ->
                exec { ctx ->
                    val cmd = SplitPeerCommand(
                        type = SplitCommandType.FOLLOW_MAIN,
                        followRadius = ctx.get(radiusArg),
                    )
                    reportResult(SplitClientManager.sendCommandToPeer(cmd), say)
                    1
                }
            }
        }
        literal("come") {
            exec {
                reportResult(SplitClientManager.sendCommandToPeer(SplitPeerCommand(type = SplitCommandType.COME_HERE)), say)
                1
            }
        }
        literal("hold") {
            exec {
                reportResult(
                    SplitClientManager.sendCommandToPeer(SplitPeerCommand(type = SplitCommandType.HOLD_POSITION)),
                    say,
                )
                1
            }
        }
        literal("stop") {
            exec {
                reportResult(SplitClientManager.sendCommandToPeer(SplitPeerCommand(type = SplitCommandType.STOP_ALL)), say)
                1
            }
        }
    }

    private fun CmdLiteralScope.registerControlSubcommands(say: (Component) -> Unit) {
        literal("baritone") {
            argument("command", StringArgumentType.greedyString()) { cmdArg ->
                exec { ctx ->
                    executeBaritone(ctx.get(cmdArg), say)
                    1
                }
            }
        }
        literal("say") {
            argument("text", StringArgumentType.greedyString()) { textArg ->
                exec { ctx ->
                    executeSay(ctx.get(textArg), say)
                    1
                }
            }
        }
        literal("toggle") {
            argument("module", ClientStringArgumentType.word()) { moduleArg ->
                exec { ctx ->
                    val cmd = SplitPeerCommand(
                        type = SplitCommandType.TOGGLE_MODULE,
                        textArg = ctx.get(moduleArg),
                    )
                    reportResult(SplitClientManager.sendCommandToPeer(cmd), say)
                    1
                }
            }
        }
    }

    private fun reportStatus(say: (Component) -> Unit) {
        val snapshot = SplitClientManager.statusSnapshot()
        for (line in buildStatusLines(snapshot)) {
            say(regular(line))
        }
    }

    private fun openSplitClientScreen(say: (Component) -> Unit) {
        if (SelfDestruct.isDestructed) {
            say(warning("[Split] Split Client is disabled after SelfDestruct."))
            return
        }
        if (ClientInteropServer.isSkipping || isBrowserDisabled) {
            say(warning("[Split] Browser UI is unavailable; use '.mb split status' or CLI subcommands."))
            return
        }
        val screenType = CustomScreenType.byName("splitclient")
        if (screenType == null) {
            say(
                warning(
                    "[Split] Split Client theme screen is not registered yet; " +
                        "use '.mb split status' or CLI subcommands.",
                ),
            )
            return
        }
        say(regular("[Split] Opening Split Client control screen..."))
        mc.schedule {
            if (!SelfDestruct.isDestructed) {
                screenType.open()
            }
        }
    }

    private fun executeLaunch(rawUsername: String?, rawLayout: String?, say: (Component) -> Unit) {
        val current = SplitClientManager.statusSnapshot()
        val parsedLayout = if (rawLayout == null) {
            current.layout
        } else {
            parseLayout(rawLayout) ?: run {
                say(warning("[Split] Unknown layout '$rawLayout'. Use side, top, or pip."))
                return
            }
        }
        val username = rawUsername?.trim()?.takeIf { it.isNotEmpty() } ?: defaultSecondaryUsername()
        val req = SplitLaunchRequest(
            slotId = current.slotId,
            layout = parsedLayout,
            swapSides = current.swapSides,
            borderless = current.borderless,
            focusFollowsAudio = current.focusFollowsAudio,
            secondaryHeapMb = current.secondaryHeapMb,
            accountMode = SplitAccountMode.CRACKED,
            offlineUsername = username,
        )
        runCatching { SplitClientManager.launchSecondary(req) }
            .onSuccess { snap ->
                say(
                    regular("[Split] Launched Secondary ")
                        .append(variable(username))
                        .append(regular(" (PID ${snap.childPid ?: "?"}, layout ${snap.layout.name})")),
                )
            }
            .onFailure { err ->
                say(markAsError("[Split] Launch failed: ${err.message ?: err.javaClass.simpleName}"))
            }
    }

    private fun executeLayout(rawLayout: String, rawSwap: String?, say: (Component) -> Unit) {
        val parsedLayout = parseLayout(rawLayout) ?: run {
            say(warning("[Split] Unknown layout '$rawLayout'. Use side, top, or pip."))
            return
        }
        val current = SplitClientManager.statusSnapshot()
        val nextSwap = when (rawSwap?.lowercase(Locale.ROOT)) {
            null -> current.swapSides
            "swap" -> !current.swapSides
            "true", "on" -> true
            "false", "off", "noswap" -> false
            else -> {
                say(warning("[Split] Invalid swap option '$rawSwap'. Use swap, true, or false."))
                return
            }
        }
        val updated = SplitClientManager.updateLayout(
            layout = parsedLayout,
            swapSides = nextSwap,
            borderless = current.borderless,
            focusFollowsAudio = current.focusFollowsAudio,
        )
        say(
            regular("[Split] Layout set to ")
                .append(variable(updated.layout.name))
                .append(regular(" (swap=${updated.swapSides})")),
        )
    }

    private fun executeBind(rawKey: String, say: (Component) -> Unit) {
        val trimmed = rawKey.trim()
        if (!trimmed.equals("none", ignoreCase = true) && inputByName(trimmed) == InputConstants.UNKNOWN) {
            say(warning("[Split] Unknown key '$trimmed'. Use a key name like 'f8' or 'none'."))
            return
        }
        val current = SplitClientManager.statusSnapshot()
        val updated = SplitClientManager.updateLayout(
            layout = current.layout,
            swapSides = current.swapSides,
            borderless = current.borderless,
            focusFollowsAudio = current.focusFollowsAudio,
            focusSwapKey = trimmed,
        )
        say(regular("[Split] Focus-swap key set to ").append(variable(updated.focusSwapKey)))
    }

    private fun executeJoin(rawMode: String?, say: (Component) -> Unit) {
        val openLan = when (rawMode?.lowercase(Locale.ROOT)) {
            null -> false
            "lan" -> true
            else -> {
                say(warning("[Split] Usage: .mb split join [lan]"))
                return
            }
        }
        reportResult(SplitClientManager.joinCurrentWorldOnSecondary(openLocalLanIfSingleplayer = openLan), say)
    }

    private fun executeBaritone(rawCmd: String, say: (Component) -> Unit) {
        val trimmed = rawCmd.trim()
        if (trimmed.isEmpty()) {
            say(warning("[Split] Usage: .mb split baritone <cmd...>"))
            return
        }
        val cmd = SplitPeerCommand(type = SplitCommandType.BARITONE_CMD, textArg = trimmed)
        reportResult(SplitClientManager.sendCommandToPeer(cmd), say)
    }

    private fun executeSay(rawText: String, say: (Component) -> Unit) {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            say(warning("[Split] Usage: .mb split say <text...>"))
            return
        }
        val cmd = SplitPeerCommand(type = SplitCommandType.SEND_CHAT, textArg = trimmed)
        reportResult(SplitClientManager.sendCommandToPeer(cmd), say)
    }

    private fun executePair(port: Int?, code: String?, say: (Component) -> Unit) {
        if (port == null && code == null) {
            runCatching { SplitClientManager.createManualPairingCode() }
                .onSuccess { snap ->
                    val created = snap.pairingCode ?: "?"
                    say(
                        regular("[Split] Pairing code ")
                            .append(variable(created))
                            .append(regular(" ready on port ${ClientInteropServer.PORT} (valid 5 min).")),
                    )
                }
                .onFailure { err ->
                    say(markAsError("[Split] ${err.message ?: "Cannot create pairing code"}"))
                }
            return
        }
        if (port == null || code.isNullOrBlank()) {
            say(warning("[Split] Usage: .mb split pair [port] [code]"))
            return
        }
        runCatching { SplitClientManager.redeemManualPairingCode(port, code) }
            .onSuccess { reportResult(it, say) }
            .onFailure { err ->
                say(markAsError("[Split] Pair failed: ${err.message ?: err.javaClass.simpleName}"))
            }
    }

    private fun reportResult(result: SplitCommandResult, say: (Component) -> Unit) {
        if (result.ok) {
            say(regular("[Split] ${result.message}"))
        } else {
            say(warning("[Split] ${result.status}: ${result.message}"))
        }
    }

    private fun parseLayout(raw: String): SplitLayout? = when (raw.trim().lowercase(Locale.ROOT)) {
        "side", "50", "side_by_side", "side_by_side_50_50" -> SplitLayout.SIDE_BY_SIDE_50_50
        "top", "top_bottom", "top_bottom_50_50" -> SplitLayout.TOP_BOTTOM_50_50
        "pip", "70", "70_30", "main_70_alt_30" -> SplitLayout.MAIN_70_ALT_30
        else -> null
    }

    private fun defaultSecondaryUsername(): String {
        val primaryName = NullableBypass.mc()?.user?.name?.trim().orEmpty()
        if (primaryName.isEmpty()) {
            return "SplitAlt"
        }
        val candidate = "${primaryName.take(12)}_Alt"
        return if (candidate.equals(primaryName, ignoreCase = true)) "SplitAlt" else candidate
    }
}
