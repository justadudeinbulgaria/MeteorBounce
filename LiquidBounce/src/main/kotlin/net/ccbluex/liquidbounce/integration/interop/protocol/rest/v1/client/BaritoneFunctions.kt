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

package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client

import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneEvents
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneStatus
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneStatusView
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneTask
import net.ccbluex.liquidbounce.frankenstein.baritone.CommandBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.accel.PackComparison
import net.ccbluex.liquidbounce.frankenstein.baritone.accel.ScanComparison
import net.ccbluex.liquidbounce.frankenstein.baritone.view
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

private const val OWNER_SCREEN = "screen"

private data class BaritoneCommandRequest(val command: String)

private data class BaritoneCommandResponse(val success: Boolean, val error: String?, val status: BaritoneStatusView)

private data class BaritoneQueueRequest(
    val action: String,
    val command: String? = null,
    val index: Int? = null,
    val from: Int? = null,
    val to: Int? = null
)

// GET /api/v1/client/baritone/status
private fun Route.getStatus() = get("/status") {
    call.respond(BaritoneService.status.view())
}

// POST /api/v1/client/baritone/command {"command": "goto 0 64 0"}: same grammar as .b
private fun Route.postCommand() = post("/command") {
    val command = call.receive<BaritoneCommandRequest>().command.trim()
        .removePrefix(".").removePrefix("baritone ").removePrefix("b ")
    if (command.isEmpty()) call.badRequest("Command cannot be empty")

    val error = withContext(Dispatchers.Minecraft) {
        CommandBaritone.ownerOverride.set(OWNER_SCREEN)
        try {
            CommandManager.execute("baritone $command")
            null
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        } finally {
            CommandBaritone.ownerOverride.remove()
        }
    }

    call.respond(BaritoneCommandResponse(error == null, error, BaritoneService.status.view()))
}

// GET /api/v1/client/baritone/queue
private fun Route.getQueue() = get("/queue") {
    call.respond(BaritoneService.status.view().queue)
}

// POST /api/v1/client/baritone/queue {"action": "add|remove|move|clear|start|stop|policy", ...}
private fun Route.postQueue() = post("/queue") {
    val req = call.receive<BaritoneQueueRequest>()
    val queue = BaritoneService.queue
    withContext(Dispatchers.Minecraft) {
        when (req.action) {
            "add" -> queue.add(BaritoneTask(req.command?.trim()?.takeIf(String::isNotEmpty) ?: return@withContext))
            "remove" -> req.index?.let(queue::remove)
            "move" -> if (req.from != null && req.to != null) queue.move(req.from, req.to)
            "clear" -> queue.clear()
            "start" -> BaritoneEvents.startQueue()
            "stop" -> queue.stop()
            else -> Unit
        }
    }
    call.respond(BaritoneService.status.view().queue)
}

// GET /api/v1/client/baritone/debug/pack-compare?radius=8&bench=true: native vs Baritone chunk packing
private fun Route.getPackCompare() = get("/debug/pack-compare") {
    if (!BaritoneService.available) call.badRequest("Baritone is not available")
    if (BaritoneService.source != BaritoneStatus.Source.BUNDLED) call.badRequest("Native acceleration only hooks the bundled Baritone")
    val radius = call.queryParameters["radius"]?.toIntOrNull()?.coerceIn(0, 32) ?: 8
    val bench = call.queryParameters["bench"] == "true"
    val result = withContext(Dispatchers.Minecraft) { PackComparison.run(radius, bench) }
    call.respond(result)
}

// GET /api/v1/client/baritone/debug/scan-compare?block=stone&radius=8&bench=true: native vs Baritone block scan
private fun Route.getScanCompare() = get("/debug/scan-compare") {
    if (!BaritoneService.available) call.badRequest("Baritone is not available")
    if (BaritoneService.source != BaritoneStatus.Source.BUNDLED) call.badRequest("Native acceleration only hooks the bundled Baritone")
    val block = call.queryParameters["block"]?.takeIf(String::isNotBlank) ?: "stone"
    val radius = call.queryParameters["radius"]?.toIntOrNull()?.coerceIn(1, 32) ?: 8
    val bench = call.queryParameters["bench"] == "true"
    val result = withContext(Dispatchers.Minecraft) {
        runCatching { ScanComparison.run(block, radius, bench) }
    }
    result.onSuccess { call.respond(it) }.onFailure { call.badRequest(it.message ?: "scan failed") }
}

// GET /api/v1/client/baritone/boat
private fun Route.getBoatStatus() = get("/boat") {
    call.respond(BoatPilot.status())
}

internal fun Route.baritoneRoutes() = route("/baritone") {
    getPackCompare()
    getScanCompare()
    getStatus()
    getBoatStatus()
    postCommand()
    getQueue()
    postQueue()
    baritoneRulesRoutes()
    baritoneLookupRoutes()
    baritoneCruiseRoutes()
}
