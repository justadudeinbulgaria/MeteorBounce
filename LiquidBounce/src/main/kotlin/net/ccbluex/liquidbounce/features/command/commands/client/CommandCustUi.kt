/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.features.command.commands.client

import com.mojang.brigadier.CommandDispatcher
import net.ccbluex.liquidbounce.features.command.CommandRegistrar
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.register
import net.ccbluex.liquidbounce.features.misc.CustomUiManager
import net.ccbluex.liquidbounce.utils.client.MessageMetadata
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.regular

/**
 * CommandCustUi
 *
 * Controls custom UI state via `.custui <enable|disable|toggle|status>`
 */
object CommandCustUi : CommandRegistrar {

    private val metadata = MessageMetadata(id = "CustUi#status")

    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) {
        dispatcher.register("custui", aliases = listOf("customui")) {
            literal("enable", aliases = listOf("on")) {
                exec {
                    CustomUiManager.enable()
                    chat(regular("§a[MeteorBounce] Custom UI & HUD enabled."), metadata = metadata)
                    1
                }
            }
            literal("disable", aliases = listOf("off")) {
                exec {
                    CustomUiManager.disable()
                    chat(
                        regular("§c[MeteorBounce] Custom UI & HUD disabled. Use §e.custuienable §cto turn it back on."),
                        metadata = metadata
                    )
                    1
                }
            }
            literal("toggle", aliases = listOf("t")) {
                exec {
                    val stateStr = if (CustomUiManager.toggle()) "§aENABLED" else "§cDISABLED"
                    chat(regular("§e[MeteorBounce] Custom UI toggled to: $stateStr"), metadata = metadata)
                    1
                }
            }
            literal("status") {
                exec {
                    val stateStr = if (CustomUiManager.isCustomUiEnabled) "§aENABLED" else "§cDISABLED"
                    chat(regular("§7[MeteorBounce] Custom UI is currently: $stateStr"), metadata = metadata)
                    1
                }
            }
        }
    }
}
