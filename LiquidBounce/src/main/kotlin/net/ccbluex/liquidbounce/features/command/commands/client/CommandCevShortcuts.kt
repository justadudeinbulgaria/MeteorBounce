/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.features.command.commands.client

import com.mojang.brigadier.CommandDispatcher
import net.ccbluex.liquidbounce.features.command.CommandRegistrar
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.CmdLiteralScope
import net.ccbluex.liquidbounce.features.command.brigadier.register
import net.ccbluex.liquidbounce.frankenstein.CevFeatures
import net.ccbluex.liquidbounce.utils.client.MessageMetadata
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable

internal val CEV_MESSAGE = MessageMetadata(id = "CCev", remove = false)

/** Runs a CevAPI action and reports its outcome in chat. */
internal fun <T> runCevAction(failure: String, action: () -> Result<T>, success: (T) -> String) {
    action().onSuccess {
        chat(regular(success(it)), metadata = CEV_MESSAGE)
    }.onFailure {
        chat(markAsError("$failure: ${it.message}"), metadata = CEV_MESSAGE)
    }
}

/** Same as [runCevAction] for on/off toggles: prints "<label>: ENABLED/DISABLED". */
internal fun runCevToggle(label: String, failure: String, action: () -> Result<Boolean>) {
    action().onSuccess { enabled ->
        chat(regular("$label: ").append(variable(if (enabled) "ENABLED" else "DISABLED")), metadata = CEV_MESSAGE)
    }.onFailure {
        chat(markAsError("$failure: ${it.message}"), metadata = CEV_MESSAGE)
    }
}

/** Declares an executor on this literal that opens a CevAPI screen. */
internal fun CmdLiteralScope.cevScreen(opening: String, failure: String, open: () -> Result<*>) {
    exec {
        runCevAction(failure, open) { opening }
        1
    }
}

/** Top-level shortcut command that opens one CevAPI screen, e.g. `.worldmap`. */
private fun CommandDispatcher<ClientCommandSource>.cevShortcut(
    name: String,
    aliases: List<String>,
    opening: String,
    failure: String,
    open: () -> Result<*>,
) {
    register(name, aliases) { cevScreen(opening, failure, open) }
}

object CommandWorldMap : CommandRegistrar {
    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) = dispatcher.cevShortcut(
        "worldmap", listOf("map"), "Opening dynamic fullscreen WorldMap...", "Failed to open WorldMap",
        CevFeatures::openWorldMap
    )
}

object CommandOppStats : CommandRegistrar {
    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) = dispatcher.cevShortcut(
        "oppstats", listOf("inspect"), "Opening Opponent Inspector...", "Failed to open Opponent Inspector",
        CevFeatures::openOpponentInspector
    )
}

object CommandXpGui : CommandRegistrar {
    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) = dispatcher.cevShortcut(
        "xpgui", emptyList(), "Opening retro Windows XP ClickGUI...", "Failed to open XP GUI",
        CevFeatures::openXpGui
    )
}

object CommandAltGui : CommandRegistrar {
    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) = dispatcher.cevShortcut(
        "altgui", emptyList(), "Opening Meteor-style AltGUI...", "Failed to open AltGUI",
        CevFeatures::openAltGui
    )
}

object CommandUiUtils : CommandRegistrar {
    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) = dispatcher.cevShortcut(
        "uiutils", emptyList(), "Opening UI-Utils Command & Plugin Scanner...", "Failed to open UI-Utils Scanner",
        CevFeatures::openUiUtilsScanner
    )
}

object CommandServerIntel : CommandRegistrar {
    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) {
        dispatcher.register("serverintel") {
            exec {
                runCevToggle("ServerIntel scanner", "Failed to toggle ServerIntel", CevFeatures::toggleServerIntel)
                1
            }
        }
    }
}

object CommandKeyboard : CommandRegistrar {
    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) = dispatcher.cevShortcut(
        "keyboard", listOf("keymap", "keybinds", "bindsui"),
        "Opening Visual Keyboard Layout Assignment UI...", "Failed to open Keyboard Assignment UI",
        CevFeatures::openKeyboardBinds
    )
}

object CommandCevUi : CommandRegistrar {
    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) = dispatcher.cevShortcut(
        "cevui", listOf("cevuielements"), "Opening Cev UI & Graphics Settings...", "Failed to open Cev UI Settings",
        CevFeatures::openCevUiSettings
    )
}
