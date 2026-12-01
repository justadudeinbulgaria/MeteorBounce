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

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.routing.put
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.EvaluationService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleCodec
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleEngine
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Zone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesApi
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesService
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

// GET /api/v1/client/baritone/rules (with the revision in X-Rules-Revision)
private fun Route.getRules() = get("/rules") {
    val (text, revision) = withContext(Dispatchers.Minecraft) { RuleCodec.encode(RulesService.state) to RulesService.revision }
    call.response.headers.append(REVISION_HEADER, revision.toString())
    call.respondText(text, ContentType.Application.Json)
}

// PUT /api/v1/client/baritone/rules (the whole rules state; refused with the reason when invalid).
// With If-Match: refused (409) when the rules changed since that revision, e.g. a trigger switched
// profile in game, so a page never saves over changes it has not seen.
private fun Route.putRules() = put("/rules") {
    val state = RulesApi.validate(call.receiveText()).getOrElse { call.badRequest(it.message ?: "Invalid rules") }
    val expected = call.request.headers["If-Match"]?.trim('"')?.toLongOrNull()
    val result = withContext(Dispatchers.Minecraft) {
        if (expected != null && expected != RulesService.revision) return@withContext null
        // The leave log is the client's record, never replaced by what a page sends back
        RulesService.update(state.copy(leaveLog = RulesService.state.leaveLog))
        RuleCodec.encode(RulesService.state) to RulesService.revision
    }
    if (result == null) {
        call.respond(HttpStatusCode.Conflict, JsonObject().apply { addProperty("reason", "The rules changed in game; reloaded them") })
        return@put
    }
    call.response.headers.append(REVISION_HEADER, result.second.toString())
    call.respondText(result.first, ContentType.Application.Json)
}

private const val REVISION_HEADER = "X-Rules-Revision"

private data class EvaluateRequest(val radius: Int? = null)

// POST /api/v1/client/baritone/evaluate {"radius": 96?} (starts a zone evaluation around the player)
private fun Route.postEvaluate() = post("/evaluate") {
    val radius = runCatching { call.receive<EvaluateRequest>().radius }.getOrNull()
    withContext(Dispatchers.Minecraft) { EvaluationService.requestNow(radius) }
    call.respond(JsonObject().apply { addProperty("scanning", EvaluationService.scanning) })
}

// GET /api/v1/client/baritone/zones (last evaluation and the active profile's own zones)
private fun Route.getZones() = get("/zones") {
    val evaluation = EvaluationService.latest
    call.respondText(RuleCodec.gson.toJson(ZonesView(
        scanning = EvaluationService.scanning,
        rating = evaluation?.rating,
        breakdown = evaluation?.breakdown?.mapKeys { it.key.name }.orEmpty(),
        found = evaluation?.zones.orEmpty().map { FoundZoneView(it.key, it.group, it.kind.name, it.zone.severity?.name, it.reason, it.zone) },
        own = RulesService.activeProfile.rules.zones,
        lastScan = EvaluationService.lastStats,
    )), ContentType.Application.Json)
}

private data class FoundZoneView(val key: String, val group: String, val kind: String, val severity: String?, val reason: String, val zone: Zone)

private data class ZonesView(
    val scanning: Boolean,
    val rating: Int?,
    val breakdown: Map<String, Int>,
    val found: List<FoundZoneView>,
    val own: List<Zone>,
    /** Cost of the last finished scan (ticks, CPU time, worst tick) */
    val lastScan: EvaluationService.ScanStats?,
)

private data class ZoneActionRequest(val key: String)

// POST /api/v1/client/baritone/zones/keep|dismiss {"key": "..."}
private fun Route.postZoneAction() = post("/zones/{action}") {
    val key = call.receive<ZoneActionRequest>().key
    val done = withContext(Dispatchers.Minecraft) {
        when (call.parameters["action"]) {
            "keep" -> EvaluationService.keep(key)
            "dismiss" -> EvaluationService.dismiss(key)
            else -> false
        }
    }
    call.respond(JsonObject().apply { addProperty("success", done) })
}

// GET /api/v1/client/baritone/leave-log (why MeteorBounce left servers, newest first)
private fun Route.getLeaveLog() = get("/leave-log") {
    call.respondText(RuleCodec.gson.toJson(RulesService.state.leaveLog), ContentType.Application.Json)
}

// GET /api/v1/client/baritone/rules/test (triggers whose conditions hold right now, and why)
private fun Route.getRulesTest() = get("/rules/test") {
    val fired = withContext(Dispatchers.Minecraft) { RuleEngine.test() }
    call.respond(JsonArray().apply {
        fired.forEach { f ->
            add(JsonObject().apply {
                addProperty("trigger", f.trigger)
                addProperty("why", f.why)
                add("actions", JsonArray().apply { f.actions.forEach { add(it.javaClass.simpleName) } })
            })
        }
    })
}

// GET /api/v1/client/baritone/rules/recent (triggers that fired lately, newest first)
private fun Route.getRecentFirings() = get("/rules/recent") {
    val recent = withContext(Dispatchers.Minecraft) { RuleEngine.recent.toList() }
    call.respond(JsonArray().apply {
        recent.forEach { f ->
            add(JsonObject().apply {
                addProperty("trigger", f.trigger)
                addProperty("why", f.why)
                add("actions", JsonArray().apply { f.actions.forEach { add(it.javaClass.simpleName) } })
            })
        }
    })
}

/** Rules, zones, evaluation, awareness and the leave log (the Baritone screen's Rules area and tests) */
internal fun Route.baritoneRulesRoutes() {
    getRules()
    putRules()
    getRulesTest()
    getRecentFirings()
    postEvaluate()
    getZones()
    postZoneAction()
    getLeaveLog()
    baritoneAwarenessRoutes()
}
