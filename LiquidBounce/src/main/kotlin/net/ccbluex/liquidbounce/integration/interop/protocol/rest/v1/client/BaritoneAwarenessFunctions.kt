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
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.AwarenessService
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleOverrides
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesService
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

// GET /api/v1/client/baritone/awareness (what module links and situations change in Baritone, and why)
private fun Route.getAwareness() = get("/awareness") {
    val body = withContext(Dispatchers.Minecraft) {
        JsonObject().apply {
            add("adjustments", JsonArray().apply {
                AwarenessService.current.forEach { a ->
                    add(JsonObject().apply {
                        addProperty("setting", a.setting)
                        addProperty("value", a.value)
                        addProperty("because", a.because)
                        addProperty("current", BaritoneService.getSetting(a.setting))
                    })
                }
            })
            add("links", JsonArray().apply { AwarenessService.links.sorted().forEach(::add) })
            add("suspended", JsonArray().apply { AwarenessService.suspended.forEach(::add) })
            addProperty("autoHighLoad", AwarenessService.autoHighLoad)
            AwarenessService.situation.let { s ->
                addProperty("dimension", s.dimension)
                addProperty("highDanger", s.highDanger)
                addProperty("lowTps", s.lowTps)
            }
        }
    }
    call.respond(body)
}

// GET /api/v1/client/baritone/map (the player, other players and the path, for the zones map)
private fun Route.getMap() = get("/map") {
    val body = withContext(Dispatchers.Minecraft) {
        val self = mc.player
        JsonObject().apply {
            addProperty("dimension", RulesService.dimension)
            add("player", self?.let { p -> JsonObject().apply { addProperty("x", p.x); addProperty("y", p.y); addProperty("z", p.z) } })
            add("players", JsonArray().apply {
                mc.level?.players()?.filter { it !== self }?.forEach { other ->
                    add(JsonObject().apply {
                        addProperty("name", other.gameProfile.name)
                        addProperty("x", other.x)
                        addProperty("z", other.z)
                        addProperty("friend", FriendManager.isFriend(other))
                    })
                }
            })
            add("path", JsonArray().apply {
                BaritoneService.upcomingPath(MAP_PATH_LIMIT).forEach { pos ->
                    add(JsonObject().apply { addProperty("x", pos.x); addProperty("z", pos.z) })
                }
            })
        }
    }
    call.respond(body)
}

// GET /api/v1/client/baritone/debug/setting?name= (one Baritone setting's current value)
private fun Route.getSettingDebug() = get("/debug/setting") {
    val name = call.request.queryParameters["name"] ?: call.badRequest("name is required")
    val value = withContext(Dispatchers.Minecraft) { BaritoneService.getSetting(name) } ?: call.badRequest("No setting $name")
    call.respond(JsonObject().apply { addProperty("name", name); addProperty("value", value) })
}

// GET /api/v1/client/baritone/debug/danger?x=&y=&z= (danger factor there; whether the search hook is in)
private fun Route.getDangerDebug() = get("/debug/danger") {
    val x = call.request.queryParameters["x"]?.toIntOrNull() ?: 0
    val y = call.request.queryParameters["y"]?.toIntOrNull() ?: 0
    val z = call.request.queryParameters["z"]?.toIntOrNull() ?: 0
    val field = net.ccbluex.liquidbounce.frankenstein.baritone.rules.DangerFields.current
    val hooked = runCatching {
        Class.forName("baritone.pathing.calc.AStarPathFinder").declaredFields.any { it.name.contains("liquidbounce") }
    }.getOrDefault(false)
    call.respond(JsonObject().apply {
        addProperty("factor", field.costFactor(x, y, z))
        addProperty("neutral", field.isNeutral)
        addProperty("hooked", hooked)
        addProperty("searches", net.ccbluex.liquidbounce.frankenstein.baritone.rules.DangerFields.searches.get())
        addProperty("profile", RulesService.activeProfile.name)
        addProperty("dimension", RulesService.dimension)
    })
}

// GET /api/v1/client/baritone/debug/overrides (what rule layers wrote into Baritone and what it replaced)
private fun Route.getOverridesDebug() = get("/debug/overrides") {
    val state = RuleOverrides.state
    call.respond(JsonObject().apply {
        add("applied", JsonObject().apply { state.applied.forEach { (k, v) -> addProperty(k, v) } })
        add("original", JsonObject().apply { state.original.forEach { (k, v) -> addProperty(k, v) } })
        add("layers", JsonObject().apply {
            RuleOverrides.layerSettings.forEach { (layer, names) -> add(layer, JsonArray().apply { names.forEach(::add) }) }
        })
    })
}

private const val MAP_PATH_LIMIT = 400

/** What module links change, the zones map and debug views (the Baritone screen and tests) */
internal fun Route.baritoneAwarenessRoutes() {
    getAwareness()
    getMap()
    getSettingDebug()
    getDangerDebug()
    getOverridesDebug()
}
