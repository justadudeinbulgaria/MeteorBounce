/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.features.command.commands.client

import com.mojang.brigadier.CommandDispatcher
import net.ccbluex.liquidbounce.features.command.CommandRegistrar
import net.ccbluex.liquidbounce.features.command.arguments.ClientStringArgumentType
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.features.command.brigadier.register
import net.ccbluex.liquidbounce.features.command.brigadier.suggestions
import net.ccbluex.liquidbounce.frankenstein.CevFeatures
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.DurabilityStatusHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.ElytraTelemetryHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.GameStatsDashboardHudComponent
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.minecraft.network.chat.Component

/**
 * CommandCev
 *
 * Controls optional CevAPI features, alternate screens, and native HUD components:
 * 1. Quick Shulker & Chest Mouse Preview
 * 2. Opponent Inspector Screen (OppStatsScreen)
 * 3. Fullscreen Dynamic World Map (WorldMapScreen)
 * 4. Windows XP Theme & AltGUI Screen Layouts
 * + Container UI-Utils & ServerIntel Suite
 */
object CommandCev : CommandRegistrar {

    @Suppress("LongMethod")
    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) {
        dispatcher.register("cev", aliases = listOf("cevapi", "cevfeatures")) {
            exec {
                reportCevStatus()
                1
            }
            literal("status") {
                exec {
                    reportCevStatus()
                    1
                }
            }
            literal("map", aliases = listOf("worldmap")) {
                cevScreen("Opening dynamic fullscreen WorldMap...", "Failed to open WorldMap", CevFeatures::openWorldMap)
            }
            literal("oppstats", aliases = listOf("inspect")) {
                cevScreen(
                    "Opening Opponent Inspector...", "Failed to open Opponent Inspector",
                    CevFeatures::openOpponentInspector
                )
            }
            literal("xpgui") {
                cevScreen("Opening retro Windows XP ClickGUI...", "Failed to open XP GUI", CevFeatures::openXpGui)
            }
            literal("altgui") {
                cevScreen("Opening Meteor-style AltGUI...", "Failed to open AltGUI", CevFeatures::openAltGui)
            }
            literal("guimode") {
                optional(
                    "mode",
                    ClientStringArgumentType.word(),
                    default = "cycle",
                    suggests = suggestions("liquid", "xp", "alt", "cycle")
                ) { mode ->
                    exec { ctx ->
                        val newMode = setGuiMode(ctx.get(mode).lowercase())
                        chat(regular("AltGUI layout preference set to: ").append(variable(newMode.name)), metadata = CEV_MESSAGE)
                        1
                    }
                }
            }
            literal("uiutils") {
                cevScreen(
                    "Opening UI-Utils Command & Plugin Scanner...", "Failed to open UI-Utils Scanner",
                    CevFeatures::openUiUtilsScanner
                )
            }
            literal("toggleuiutils") {
                exec {
                    runCevToggle("UiUtils container enhancements", "Failed to toggle UiUtils", CevFeatures::toggleUiUtils)
                    1
                }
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
            literal("chestsearch") {
                exec {
                    runCevToggle("ChestSearch & Mouse Preview", "Failed to toggle ChestSearch", CevFeatures::toggleChestSearch)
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
                cevScreen(
                    "Opening Cev UI & Graphics Settings...", "Failed to open Cev UI Settings",
                    CevFeatures::openCevUiSettings
                )
            }
        }
    }

    private fun setGuiMode(mode: String): CevFeatures.AltGuiMode {
        val selected = when (mode) {
            "xp", "windowsxp" -> CevFeatures.AltGuiMode.WINDOWS_XP
            "alt", "altgui" -> CevFeatures.AltGuiMode.ALT_GUI
            "liquid", "default" -> CevFeatures.AltGuiMode.DEFAULT_LIQUID
            else -> return CevFeatures.cycleAltGuiMode()
        }
        CevFeatures.preferredAltGui = selected
        return selected
    }

    private fun say(text: Component) = chat(text, metadata = CEV_MESSAGE)

    private fun onOff(enabled: Boolean) = if (enabled) "ON" else "OFF"

    private fun reportCevStatus() {
        say(regular("=== CevAPI Optional Features & HUD ==="))
        say(regular("1. QuickShulker & ChestSearch: ").append(variable("Use .cev shulker / .cev chestsearch")))
        say(regular("2. Opponent Inspector: ").append(variable("Use .cev oppstats or .oppstats")))
        say(regular("3. Dynamic WorldMap: ").append(variable("Use .cev map or .worldmap")))
        say(
            regular("4. Retro Windows XP / AltGUI: ")
                .append(variable("Current: ${CevFeatures.preferredAltGui.name} (use .cev guimode)"))
        )
        say(
            regular("5. Container UI-Utils Suite: ")
                .append(variable("Use .cev uiutils / .cev toggleuiutils / .cev serverintel"))
        )
        say(
            regular("Native HUD Components: ")
                .append(variable("ElytraTelemetry=" + onOff(ElytraTelemetryHudComponent.enabled)))
                .append(regular(", "))
                .append(variable("GameStats=" + onOff(GameStatsDashboardHudComponent.enabled)))
                .append(regular(", "))
                .append(variable("Durability=" + onOff(DurabilityStatusHudComponent.enabled)))
        )
    }
}
