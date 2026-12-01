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
import net.ccbluex.liquidbounce.integration.interop.notFound
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.interactEntityLikeVanilla
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.animal.Animal
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.monster.Monster
import net.minecraft.world.entity.player.Player
import java.util.Locale

private fun Entity.toJsonObject(player: Player? = mc.player): JsonObject {
    val living = this as? LivingEntity
    val typeId = BuiltInRegistries.ENTITY_TYPE.getKey(this.type).toString()

    return JsonObject().apply {
        addProperty("id", id)
        addProperty("uuid", stringUUID)
        addProperty("type", typeId)
        addProperty("name", name.string)
        addProperty("customName", customName?.string)
        add("pos", JsonObject().apply {
            addProperty("x", x)
            addProperty("y", y)
            addProperty("z", z)
        })
        add("velocity", JsonObject().apply {
            addProperty("x", deltaMovement.x)
            addProperty("y", deltaMovement.y)
            addProperty("z", deltaMovement.z)
        })
        addProperty("yaw", yRot)
        addProperty("pitch", xRot)
        addProperty("onGround", onGround())
        addProperty("isLiving", living != null)
        addProperty("isMonster", this@toJsonObject is Monster)
        addProperty("isAnimal", this@toJsonObject is Animal)
        addProperty("isPlayer", this@toJsonObject is Player)
        addProperty("isItem", this@toJsonObject is ItemEntity)
        addProperty("isGlowing", hasGlowingTag())
        addProperty("isInvisible", isInvisible)

        if (player != null) {
            addProperty("distance", distanceTo(player))
        }

        if (living != null) {
            addProperty("health", living.health)
            addProperty("maxHealth", living.maxHealth)
            addProperty("armorValue", living.armorValue)
            val mainItem = living.mainHandItem
            if (!mainItem.isEmpty) {
                addProperty("mainHand", BuiltInRegistries.ITEM.getKey(mainItem.item).toString())
            }
            val offItem = living.offhandItem
            if (!offItem.isEmpty) {
                addProperty("offHand", BuiltInRegistries.ITEM.getKey(offItem.item).toString())
            }
        }
    }
}

// GET /api/v1/client/game/entities?radius=64&type=all&limit=100
private fun Route.getEntities() = get("/entities") {
    val level = mc.level ?: call.forbidden("Not in world")
    val player = mc.player
    val radius = call.queryParameters["radius"]?.toDoubleOrNull() ?: 64.0
    val filterType = call.queryParameters["type"]?.lowercase(Locale.ENGLISH) ?: "all"
    val limit = call.queryParameters["limit"]?.toIntOrNull() ?: 200

    val radiusSq = radius * radius
    val playerPos = player?.position()

    val entities = level.entitiesForRendering()
        .asSequence()
        .filter { entity ->
            if (playerPos != null && entity.distanceToSqr(playerPos) > radiusSq) {
                return@filter false
            }
            when (filterType) {
                "all" -> true
                "living" -> entity is LivingEntity
                "monster", "enemy", "hostile" -> entity is Monster
                "animal", "passive" -> entity is Animal
                "player", "players" -> entity is Player
                "item", "items" -> entity is ItemEntity
                else -> {
                    val key = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString()
                    key.contains(filterType)
                }
            }
        }
        .let { seq ->
            if (player != null) seq.sortedBy { it.distanceToSqr(player) } else seq
        }
        .take(limit)
        .toList()

    val array = JsonArray(entities.size)
    for (entity in entities) {
        array.add(entity.toJsonObject(player))
    }

    call.respond(array)
}

// GET /api/v1/client/game/entity/{id}
private fun Route.getEntityById() = get("/entity/{id}") {
    val level = mc.level ?: call.forbidden("Not in world")
    val idStr = call.parameters["id"] ?: call.badRequest("Missing entity ID")
    val entityId = idStr.toIntOrNull() ?: call.badRequest("Invalid entity ID")

    val entity = level.getEntity(entityId) ?: call.notFound(idStr, "Entity not found")
    call.respond(entity.toJsonObject(mc.player))
}

// POST /api/v1/client/game/entity/{id}/attack
private fun Route.postAttackEntity() = post("/entity/{id}/attack") {
    val level = mc.level ?: call.forbidden("Not in world")
    val idStr = call.parameters["id"] ?: call.badRequest("Missing entity ID")
    val entityId = idStr.toIntOrNull() ?: call.badRequest("Invalid entity ID")

    val entity = level.getEntity(entityId) ?: call.notFound(idStr, "Entity not found")

    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("No player available")
        val gameMode = mc.gameMode ?: call.forbidden("No game mode available")

        gameMode.attack(player, entity)
        player.swing(InteractionHand.MAIN_HAND)
    }

    call.respond(JsonObject().apply {
        addProperty("success", true)
        addProperty("entityId", entityId)
    })
}

// POST /api/v1/client/game/entity/{id}/interact
private data class InteractEntityRequest(val hand: String? = "MAIN_HAND")

private fun Route.postInteractEntity() = post("/entity/{id}/interact") {
    val level = mc.level ?: call.forbidden("Not in world")
    val idStr = call.parameters["id"] ?: call.badRequest("Missing entity ID")
    val entityId = idStr.toIntOrNull() ?: call.badRequest("Invalid entity ID")

    val entity = level.getEntity(entityId) ?: call.notFound(idStr, "Entity not found")
    val req = runCatching { call.receive<InteractEntityRequest>() }.getOrDefault(InteractEntityRequest())

    withContext(Dispatchers.Minecraft) {
        interactEntityLikeVanilla(entity)
    }

    call.respond(JsonObject().apply {
        addProperty("success", true)
        addProperty("entityId", entityId)
    })
}

// POST /api/v1/client/game/entity/spawn
private data class SpawnEntityRequest(
    val type: String,
    val x: Double? = null,
    val y: Double? = null,
    val z: Double? = null,
    val nbt: String? = null
)

private fun Route.postSpawnEntity() = post("/entity/spawn") {
    val req = call.receive<SpawnEntityRequest>()
    withContext(Dispatchers.Minecraft) {
        val player = mc.player ?: call.forbidden("No player available")
        val px = req.x ?: player.x
        val py = req.y ?: player.y
        val pz = req.z ?: player.z
        val nbtPart = if (!req.nbt.isNullOrBlank()) " ${req.nbt}" else ""
        player.connection.sendCommand("summon ${req.type} $px $py $pz$nbtPart")
    }

    call.respond(JsonObject().apply { addProperty("success", true) })
}

internal fun Route.entityRoutes() = route("/game") {
    getEntities()
    getEntityById()
    postAttackEntity()
    postInteractEntity()
    postSpawnEntity()
}
