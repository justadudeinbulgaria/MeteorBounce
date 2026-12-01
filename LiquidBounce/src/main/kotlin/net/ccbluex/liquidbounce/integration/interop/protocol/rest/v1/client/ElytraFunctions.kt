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
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.google.gson.JsonObject
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.elytra.GlideRecorder
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

private data class RecordRequest(
    val ticks: Int = 200,
    val pitchFrom: Float = -30f,
    val pitchTo: Float = 20f,
    val fireworks: List<Int> = emptyList(),
)

// POST /api/v1/client/elytra/debug/record (a scripted glide, one sample per tick)
private fun Route.postRecord() = post("/debug/record") {
    val request = runCatching { call.receive<RecordRequest>() }.getOrDefault(RecordRequest())
    val future = withContext(Dispatchers.Minecraft) {
        GlideRecorder.record(request.ticks.coerceIn(1, 2_000), request.pitchFrom, request.pitchTo, request.fireworks.toSet())
    }
    call.respond(withTimeout(request.ticks * 100L + 5_000) { future.await() })
}

// GET /api/v1/client/elytra/debug/state (the pilot: phase, route, fireworks; Baritone's own elytra process)
private fun Route.getState() = get("/debug/state") {
    val state = withContext(Dispatchers.Minecraft) {
        val status = ElytraPilot.status()
        JsonObject().apply {
            addProperty("active", ElytraPilot.active)
            addProperty("phase", if (ElytraPilot.active) ElytraPilot.phase.name else null)
            addProperty("margin", ElytraPilot.margin)
            addProperty("routePoints", ElytraPilot.routeLength)
            addProperty("fireworks", status?.fireworks)
            addProperty("durability", status?.durabilityPercent)
            addProperty("baritoneElytra", BaritoneService.baritoneElytraActive())
            addProperty("groundContacts", ElytraPilot.groundContacts)
            addProperty("bumps", ElytraPilot.bumps)
            addProperty("contextOpen", ElytraPilot.contextOpen)
            addProperty("maxQueuedSearches", ElytraPilot.maxQueuedSearches)
            addProperty("landingSpot", ElytraPilot.landingSpot?.toShortString())
            addProperty("command", ElytraPilot.lastCommand?.toString())
            addProperty("flying", mc.player?.isFallFlying)
        }
    }
    call.respond(state)
}

internal fun Route.elytraRoutes() = route("/elytra") {
    postRecord()
    getState()
}
