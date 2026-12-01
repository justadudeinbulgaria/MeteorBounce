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
 * CommandCustUiDisable
 *
 * Disables all custom UI and HUD rendering elements.
 * Usage: .custuidisable
 */
object CommandCustUiDisable : CommandRegistrar {

    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) {
        dispatcher.register("custuidisable", aliases = listOf("disablecustui", "customuidisable")) {
            exec {
                CustomUiManager.disable()
                chat(
                    regular("§c[MeteorBounce] Custom UI & HUD disabled. Use §e.custuienable §cto turn it back on."),
                    metadata = MessageMetadata(id = "CustUi#disable")
                )
                1
            }
        }
    }
}
