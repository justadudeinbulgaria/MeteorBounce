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
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.CommandBaritone
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.core.registries.BuiltInRegistries

// GET /api/v1/client/baritone/blocks?query=diamond
private fun Route.getBlocks() = get("/blocks") {
    val query = call.queryParameters["query"].orEmpty().lowercase()
    val ids = BuiltInRegistries.BLOCK.keySet().asSequence()
        .map { if (it.namespace == "minecraft") it.path else it.toString() }
        .filter { query.isEmpty() || query in it }
        .sortedWith(compareBy({ !it.startsWith(query) }, { it }))
        .take(MAX_BLOCK_RESULTS)
        .toList()
    call.respond(JsonArray().apply { ids.forEach(::add) })
}

// GET /api/v1/client/baritone/players: other players in the world, nearest first
private fun Route.getPlayers() = get("/players") {
    val players = withContext(Dispatchers.Minecraft) {
        val self = mc.player ?: return@withContext emptyList()
        mc.level?.players().orEmpty()
            .filter { it !== self }
            .sortedBy { it.distanceTo(self) }
            .map { it.gameProfile.name to it.distanceTo(self).toInt() }
    }
    call.respond(JsonArray().apply {
        players.forEach { (name, distance) ->
            add(JsonObject().apply {
                addProperty("name", name)
                addProperty("distance", distance)
            })
        }
    })
}

// GET /api/v1/client/baritone/waypoints
private fun Route.getWaypoints() = get("/waypoints") {
    val waypoints = withContext(Dispatchers.Minecraft) { BaritoneService.waypoints() }
    call.respond(JsonArray().apply {
        waypoints.forEach { (name, pos) ->
            add(JsonObject().apply {
                addProperty("name", name)
                addProperty("x", pos.x)
                addProperty("y", pos.y)
                addProperty("z", pos.z)
            })
        }
    })
}

// GET /api/v1/client/baritone/schematics: files in .minecraft/schematics (the Build tab)
private fun Route.getSchematics() = get("/schematics") {
    val files = withContext(Dispatchers.Minecraft) { CommandBaritone.schematicFiles() }
    call.respond(JsonArray().apply { files.forEach(::add) })
}

// GET /api/v1/client/baritone/settings?query=: any Baritone setting with its value (set with .b set)
private fun Route.getAnySettings() = get("/settings") {
    val query = call.queryParameters["query"].orEmpty().lowercase()
    val body = withContext(Dispatchers.Minecraft) {
        JsonArray().apply {
            BaritoneService.settingNames().filter { query.isEmpty() || query in it.lowercase() }.sorted()
                .take(MAX_SETTING_RESULTS).forEach { name ->
                    add(JsonObject().apply {
                        addProperty("name", name)
                        addProperty("value", BaritoneService.getSetting(name))
                    })
                }
        }
    }
    call.respond(body)
}

private const val MAX_BLOCK_RESULTS = 60
private const val MAX_SETTING_RESULTS = 40

/** Look-ups for the Baritone screen's pickers: blocks, players, waypoints, schematics, settings */
internal fun Route.baritoneLookupRoutes() {
    getBlocks()
    getPlayers()
    getWaypoints()
    getSchematics()
    getAnySettings()
}
