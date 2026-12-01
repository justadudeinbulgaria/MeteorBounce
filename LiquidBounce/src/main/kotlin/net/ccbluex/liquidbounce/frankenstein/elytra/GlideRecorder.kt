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
package net.ccbluex.liquidbounce.frankenstein.elytra

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import net.ccbluex.liquidbounce.additions.shooter
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.PlayerMoveEvent
import net.ccbluex.liquidbounce.event.events.PlayerTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.MoverType
import net.minecraft.world.entity.projectile.FireworkRocketEntity
import java.util.concurrent.CompletableFuture

/**
 * Debug: flies a scripted glide (pitch swept between two values, fireworks on chosen ticks, yaw
 * fixed) and records each tick's movement and look, so [FlightModel] can be checked against the game.
 */
internal object GlideRecorder : EventListener {

    private class Plan(val ticks: Int, val pitchFrom: Float, val pitchTo: Float, val fireworkTicks: Set<Int>)

    private var plan: Plan? = null
    private var tick = 0
    private var yaw = 0f
    private var samples = JsonArray()
    private var done: CompletableFuture<JsonArray>? = null

    /** Starts a recording from the next tick; completes with one sample per tick */
    fun record(ticks: Int, pitchFrom: Float, pitchTo: Float, fireworkTicks: Set<Int>): CompletableFuture<JsonArray> {
        val future = CompletableFuture<JsonArray>()
        val player = mc.player ?: return future.also { it.completeExceptionally(IllegalStateException("not in a world")) }
        plan = Plan(ticks, pitchFrom, pitchTo, fireworkTicks)
        tick = 0
        yaw = player.yRot
        samples = JsonArray()
        done = future
        return future
    }

    /** A triangle sweep, so both rising and falling pitch are covered */
    private fun pitchAt(p: Plan, i: Int): Float {
        val period = 80
        val phase = (i % period) / (period / 2f)
        val t = if (phase <= 1f) phase else 2f - phase
        return p.pitchFrom + (p.pitchTo - p.pitchFrom) * t
    }

    @Suppress("unused")
    private val tickHandler = handler<PlayerTickEvent> {
        val p = plan ?: return@handler
        val player = mc.player ?: return@handler
        if (!player.isFallFlying && !player.onGround() && player.tryToStartFallFlying()) {
            player.connection.send(ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING))
        }
        player.yRot = yaw
        player.xRot = pitchAt(p, tick)
        if (tick in p.fireworkTicks) mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
    }

    @Suppress("unused")
    private val moveHandler = handler<PlayerMoveEvent> { event ->
        val p = plan ?: return@handler
        val player = mc.player ?: return@handler
        if (event.type != MoverType.SELF || !player.isFallFlying) return@handler
        val boosted = mc.level?.entitiesForRendering()?.any {
            it is FireworkRocketEntity && it.shooter === player
        } == true
        samples.add(JsonObject().apply {
            addProperty("x", player.x); addProperty("y", player.y); addProperty("z", player.z)
            addProperty("mx", event.movement.x); addProperty("my", event.movement.y); addProperty("mz", event.movement.z)
            addProperty("yaw", player.yRot); addProperty("pitch", player.xRot)
            addProperty("boosted", boosted)
            addProperty("collided", player.horizontalCollision || player.verticalCollision)
        })
        if (++tick >= p.ticks) {
            plan = null
            done?.complete(samples)
            done = null
        }
    }
}
