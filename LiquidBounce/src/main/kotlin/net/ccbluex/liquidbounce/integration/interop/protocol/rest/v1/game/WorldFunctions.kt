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

@file:Suppress("CognitiveComplexMethod", "TooManyFunctions", "LongMethod")

package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.integration.interop.forbidden
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.interactBlockLikeVanilla
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.ccbluex.liquidbounce.utils.raytracing.traceFromPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// GET /api/v1/client/game/state
private fun Route.getGameState() = get("/state") {
    val level = mc.level
    val player = mc.player
    val screen = mc.gui.screen()
    val screenName = screen?.let { CustomScreenType.recognize(it)?.routeName ?: it::class.simpleName }

    val resp = JsonObject().apply {
        addProperty("inGame", inGame)
        addProperty("isPaused", mc.isPaused)
        addProperty("screen", screenName)
        addProperty("fps", mc.fps)
        addProperty("serverIp", ServerObserver.serverAddress?.host ?: ServerObserver.serverInfo?.ip)
        addProperty("dimension", level?.dimension()?.identifier()?.toString())
        addProperty("dayTime", (level?.gameTime ?: 0L) % 24000L)
        addProperty("gameTime", level?.gameTime ?: -1L)
        addProperty("isRaining", level?.isRaining ?: false)
        addProperty("isThundering", level?.isThundering ?: false)
        addProperty("difficulty", level?.difficulty?.name)
        addProperty("tps", ServerObserver.tps)
        addProperty("entitiesCount", level?.entitiesForRendering()?.count() ?: 0)

        if (player != null) {
            add("playerPos", JsonObject().apply {
                addProperty("x", player.x)
                addProperty("y", player.y)
                addProperty("z", player.z)
            })
            addProperty("playerHealth", player.health)
            addProperty("playerFood", player.foodData.foodLevel)
        }
    }

    call.respond(resp)
}

// GET /api/v1/client/game/block?x=0&y=64&z=0
private fun Route.getBlockInfo() = get("/block") {
    val level = mc.level ?: call.forbidden("Not in world")
    val x = call.queryParameters["x"]?.toDoubleOrNull() ?: call.badRequest("Missing or invalid 'x'")
    val y = call.queryParameters["y"]?.toDoubleOrNull() ?: call.badRequest("Missing or invalid 'y'")
    val z = call.queryParameters["z"]?.toDoubleOrNull() ?: call.badRequest("Missing or invalid 'z'")

    val pos = BlockPos(floor(x).toInt(), floor(y).toInt(), floor(z).toInt())
    val state = level.getBlockState(pos)
    val block = state.block
    val blockId = BuiltInRegistries.BLOCK.getKey(block).toString()

    val propertiesObj = JsonObject()
    state.properties.forEach { property ->
        propertiesObj.addProperty(property.name, state.getValue(property).toString())
    }

    val biome = runCatching { level.getBiome(pos).registeredName }.getOrNull() ?: "unknown"

    val resp = JsonObject().apply {
        addProperty("x", pos.x)
        addProperty("y", pos.y)
        addProperty("z", pos.z)
        addProperty("id", blockId)
        addProperty("name", block.name.string)
        addProperty("state", state.toString())
        add("properties", propertiesObj)
        addProperty("isAir", state.isAir)
        addProperty("isLiquid", !state.fluidState.isEmpty)
        addProperty("isSolid", state.isSolid)
        addProperty("isOpaque", state.canOcclude())
        addProperty("lightLevel", level.getMaxLocalRawBrightness(pos))
        addProperty("hardness", state.getDestroySpeed(level, pos))
        addProperty("biome", biome)
        addProperty("hasBlockEntity", level.getBlockEntity(pos) != null)
    }

    call.respond(resp)
}

// GET /api/v1/client/game/blocks?minX=..&minY=..&minZ=..&maxX=..&maxY=..&maxZ=..&filter=ore
private fun Route.getBlocksArea() = get("/blocks") {
    val level = mc.level ?: call.forbidden("Not in world")
    val minX = call.queryParameters["minX"]?.toIntOrNull() ?: call.badRequest("Missing minX")
    val minY = call.queryParameters["minY"]?.toIntOrNull() ?: call.badRequest("Missing minY")
    val minZ = call.queryParameters["minZ"]?.toIntOrNull() ?: call.badRequest("Missing minZ")
    val maxX = call.queryParameters["maxX"]?.toIntOrNull() ?: call.badRequest("Missing maxX")
    val maxY = call.queryParameters["maxY"]?.toIntOrNull() ?: call.badRequest("Missing maxY")
    val maxZ = call.queryParameters["maxZ"]?.toIntOrNull() ?: call.badRequest("Missing maxZ")
    val filter = call.queryParameters["filter"]?.lowercase(Locale.ENGLISH)

    val x1 = min(minX, maxX)
    val x2 = max(minX, maxX)
    val y1 = min(minY, maxY)
    val y2 = max(minY, maxY)
    val z1 = min(minZ, maxZ)
    val z2 = max(minZ, maxZ)

    val volume = (x2 - x1 + 1) * (y2 - y1 + 1) * (z2 - z1 + 1)
    if (volume > 16384) {
        call.badRequest("Requested bounding box volume ($volume) exceeds maximum allowed volume of 16384 blocks")
    }

    val blocksArray = JsonArray()
    val mutablePos = BlockPos.MutableBlockPos()

    for (x in x1..x2) {
        for (y in y1..y2) {
            for (z in z1..z2) {
                mutablePos.set(x, y, z)
                val state = level.getBlockState(mutablePos)
                if (state.isAir && filter == null) continue

                val id = BuiltInRegistries.BLOCK.getKey(state.block).toString()
                if (filter != null && !id.contains(filter)) continue

                blocksArray.add(JsonObject().apply {
                    addProperty("x", x)
                    addProperty("y", y)
                    addProperty("z", z)
                    addProperty("id", id)
                })
            }
        }
    }

    call.respond(blocksArray)
}

// POST /api/v1/client/game/block/break
private data class BreakBlockRequest(
    val x: Int,
    val y: Int,
    val z: Int,
    val instant: Boolean? = false,
    val side: String? = "UP"
)

private fun Route.postBreakBlock() = post("/block/break") {
    val req = call.receive<BreakBlockRequest>()
    val pos = BlockPos(req.x, req.y, req.z)
    val side = req.side?.let { Direction.byName(it) } ?: Direction.UP

    withContext(Dispatchers.Minecraft) {
        val gameMode = mc.gameMode ?: call.forbidden("No game mode available")
        val player = mc.player ?: call.forbidden("No player available")

        if (player.isCreative || req.instant == true) {
            gameMode.startDestroyBlock(pos, side)
            player.swing(InteractionHand.MAIN_HAND)
        } else {
            if (!gameMode.isDestroying || gameMode.destroyBlockPos != pos) {
                gameMode.startDestroyBlock(pos, side)
            }
            gameMode.continueDestroyBlock(pos, side)
            player.swing(InteractionHand.MAIN_HAND)
        }
    }

    call.respond(JsonObject().apply { addProperty("success", true) })
}

// POST /api/v1/client/game/block/place
private data class PlaceBlockRequest(
    val x: Int,
    val y: Int,
    val z: Int,
    val face: String? = "UP",
    val hand: String? = "MAIN_HAND"
)

private fun Route.postPlaceBlock() = post("/block/place") {
    val req = call.receive<PlaceBlockRequest>()
    val pos = BlockPos(req.x, req.y, req.z)
    val face = req.face?.let { Direction.byName(it) } ?: Direction.UP
    val hand = if (req.hand?.equals("OFF_HAND", true) == true) {
        InteractionHand.OFF_HAND
    } else {
        InteractionHand.MAIN_HAND
    }

    val hitVec = Vec3(
        pos.x + 0.5 + face.stepX * 0.5,
        pos.y + 0.5 + face.stepY * 0.5,
        pos.z + 0.5 + face.stepZ * 0.5
    )
    val hitResult = BlockHitResult(hitVec, face, pos, false)

    withContext(Dispatchers.Minecraft) {
        interactBlockLikeVanilla(hitResult)
    }

    call.respond(JsonObject().apply { addProperty("success", true) })
}

// POST /api/v1/client/game/block/set
private data class SetBlockRequest(
    val x: Int,
    val y: Int,
    val z: Int,
    val block: String
)

private fun Route.postSetBlock() = post("/block/set") {
    val req = call.receive<SetBlockRequest>()
    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("No player available")
        player.connection.sendCommand("setblock ${req.x} ${req.y} ${req.z} ${req.block}")
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

// GET /api/v1/client/game/raycast?range=6.0
private fun Route.getRaycast() = get("/raycast") {
    val range = call.queryParameters["range"]?.toDoubleOrNull() ?: 5.0
    val hit = traceFromPlayer(range = range, block = ClipContext.Block.OUTLINE)

    val resp = JsonObject().apply {
        when (hit.type) {
            HitResult.Type.BLOCK -> {
                addProperty("type", "BLOCK")
                val blockHit = hit as BlockHitResult
                val pos = blockHit.blockPos
                val blockId = mc.level?.getBlockState(pos)?.block?.let { BuiltInRegistries.BLOCK.getKey(it).toString() }
                add("hitPos", JsonObject().apply {
                    addProperty("x", hit.location.x)
                    addProperty("y", hit.location.y)
                    addProperty("z", hit.location.z)
                })
                add("block", JsonObject().apply {
                    addProperty("x", pos.x)
                    addProperty("y", pos.y)
                    addProperty("z", pos.z)
                    addProperty("side", blockHit.direction.name)
                    addProperty("id", blockId)
                })
                addProperty("distance", mc.player?.eyePosition?.distanceTo(hit.location) ?: 0.0)
            }
            HitResult.Type.ENTITY -> {
                addProperty("type", "ENTITY")
                add("hitPos", JsonObject().apply {
                    addProperty("x", hit.location.x)
                    addProperty("y", hit.location.y)
                    addProperty("z", hit.location.z)
                })
            }
            else -> {
                addProperty("type", "MISS")
            }
        }
    }

    call.respond(resp)
}

// POST /api/v1/client/game/time
private data class SetTimeRequest(val time: Long)

private fun Route.postSetTime() = post("/time") {
    val req = call.receive<SetTimeRequest>()
    withContext(Dispatchers.Minecraft) {
        mc.player?.connection?.sendCommand("time set ${req.time}")
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

// POST /api/v1/client/game/weather
private data class SetWeatherRequest(val weather: String)

private fun Route.postSetWeather() = post("/weather") {
    val req = call.receive<SetWeatherRequest>()
    withContext(Dispatchers.Minecraft) {
        mc.player?.connection?.sendCommand("weather ${req.weather}")
    }
    call.respond(JsonObject().apply { addProperty("success", true) })
}

internal fun Route.worldRoutes() = route("/game") {
    getGameState()
    getBlockInfo()
    getBlocksArea()
    postBreakBlock()
    postPlaceBlock()
    postSetBlock()
    getRaycast()
    postSetTime()
    postSetWeather()
}
