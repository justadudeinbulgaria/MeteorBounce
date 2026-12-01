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
 * CommandCustUiEnable
 *
 * Enables all custom UI and HUD rendering elements.
 * Usage: .custuienable
 */
object CommandCustUiEnable : CommandRegistrar {

    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) {
        dispatcher.register("custuienable", aliases = listOf("enablecustui", "customuienable")) {
            exec {
                CustomUiManager.enable()
                chat(
                    regular("§a[MeteorBounce] Custom UI & HUD enabled."),
                    metadata = MessageMetadata(id = "CustUi#enable")
                )
                1
            }
        }
    }
}
