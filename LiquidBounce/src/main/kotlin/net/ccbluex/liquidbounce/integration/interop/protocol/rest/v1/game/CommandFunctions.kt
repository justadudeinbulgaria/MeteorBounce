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

@file:Suppress("CognitiveComplexMethod", "TooManyFunctions")

package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game

import com.google.gson.JsonObject
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.integration.interop.forbidden
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

private data class CommandRequest(val command: String)

// POST /api/v1/client/game/command
private fun Route.postCommand() = post("/command") {
    val req = call.receive<CommandRequest>()
    val rawCmd = req.command.trim()
    if (rawCmd.isEmpty()) {
        call.badRequest("Command cannot be empty")
    }

    val isServer = rawCmd.startsWith("/")
    val isClient = rawCmd.startsWith(".") || !isServer

    var errorMsg: String? = null
    var success = true

    withContext(Dispatchers.Minecraft) {
        try {
            if (isServer) {
                val player = mc.player ?: call.forbidden("Not in world")
                player.connection.sendCommand(rawCmd.substring(1))
            } else {
                val clean = if (rawCmd.startsWith(".")) rawCmd.substring(1) else rawCmd
                CommandManager.execute(clean)
            }
        } catch (e: Exception) {
            success = false
            errorMsg = e.message ?: e.javaClass.simpleName
        }
    }

    call.respond(JsonObject().apply {
        addProperty("success", success)
        addProperty("type", if (isServer) "SERVER" else "CLIENT")
        addProperty("command", rawCmd)
        if (errorMsg != null) {
            addProperty("error", errorMsg)
        }
    })
}

internal fun Route.commandRoutes() = route("/game") {
    postCommand()
}
