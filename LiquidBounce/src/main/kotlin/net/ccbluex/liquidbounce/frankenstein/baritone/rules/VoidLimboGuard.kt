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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.player.Player
import java.lang.ref.WeakReference

/**
 * Pure state machine detecting synthetic proxy void lobbies (Velocity LimboAuth, LimboFilter,
 * NanoLimbo, queue proxies) where the server spawns the player into empty all-air chunks and deals
 * no damage while waiting for `/register`, `/login`, or queue progression.
 *
 * Safety invariants:
 * - Any ground contact since joining disables limbo suppression (walking off an End or Skyblock
 *   island is always treated as a real fall).
 * - Any damage since joining (`hurtTime > 0` or a health drop) disables limbo suppression on that
 *   tick (even logging in mid-End-void-fall triggers protection on the first void tick with 16+ HP).
 * - Any non-air block section in the loaded 3x3 chunk neighborhood disables limbo suppression
 *   immediately (real Overworld, Nether, and island worlds always contain non-air sections).
 */
internal class VoidLimboState {
    companion object {
        internal const val SUSTAINED_DAMAGE_EVENTS = 2
        internal const val CRITICAL_HEALTH_THRESHOLD = 8f
    }

    var touchedGroundSinceJoin: Boolean = false
        private set
    var tookDamageSinceJoin: Boolean = false
        private set
    var damageEventsSinceJoin: Int = 0
        private set
    private var lastObservedHealth: Float = -1f
    private var lastHurtTime: Int = 0

    fun reset() {
        touchedGroundSinceJoin = false
        tookDamageSinceJoin = false
        damageEventsSinceJoin = 0
        lastObservedHealth = -1f
        lastHurtTime = 0
    }

    fun observe(onGround: Boolean, health: Float, hurtTime: Int) {
        if (onGround) {
            touchedGroundSinceJoin = true
        }
        val healthDropped = lastObservedHealth >= 0f && health < lastObservedHealth
        val hurtRisingEdge = hurtTime > lastHurtTime
        if (healthDropped || hurtRisingEdge) {
            damageEventsSinceJoin += 1
        }
        lastObservedHealth = health
        lastHurtTime = hurtTime
        if (damageEventsSinceJoin >= SUSTAINED_DAMAGE_EVENTS ||
            (damageEventsSinceJoin >= 1 && health <= CRITICAL_HEALTH_THRESHOLD)
        ) {
            tookDamageSinceJoin = true
        }
    }

    fun isVoidLimbo(allNearbyChunksEmpty: Boolean): Boolean =
        allNearbyChunksEmpty && !touchedGroundSinceJoin && !tookDamageSinceJoin
}

/**
 * Shared game-thread tracker used by both [RuleSnapshots] / [RuleEngine] and `SmartContext` so
 * neither auto-disconnects nor enters critical panic inside synthetic proxy void lobbies.
 */
internal object VoidLimboTracker {
    private const val LIMBO_CHUNK_RADIUS = 1

    private val state = VoidLimboState()
    private var lastLevelRef: WeakReference<ClientLevel>? = null

    fun reset() {
        state.reset()
        lastLevelRef = null
    }

    fun observe(player: Player, level: ClientLevel) {
        if (lastLevelRef?.get() !== level) {
            state.reset()
            lastLevelRef = WeakReference(level)
        }
        state.observe(
            onGround = player.onGround(),
            health = player.health,
            hurtTime = player.hurtTime,
        )
    }

    fun isVoidLimbo(player: Player, level: ClientLevel): Boolean {
        observe(player, level)
        if (state.touchedGroundSinceJoin || state.tookDamageSinceJoin) return false
        return state.isVoidLimbo(allNearbyChunksEmpty(player, level))
    }

    fun isFloatingOrGliding(player: Player): Boolean =
        player.isFallFlying ||
            player.hasEffect(MobEffects.SLOW_FALLING) ||
            player.abilities.flying ||
            player.isNoGravity

    fun isInvulnerable(player: Player): Boolean =
        player.isCreative || player.isSpectator || player.abilities.invulnerable

    private fun allNearbyChunksEmpty(player: Player, level: ClientLevel): Boolean {
        val feet = player.blockPosition()
        val cx = feet.x shr 4
        val cz = feet.z shr 4
        for (dx in -LIMBO_CHUNK_RADIUS..LIMBO_CHUNK_RADIUS) {
            for (dz in -LIMBO_CHUNK_RADIUS..LIMBO_CHUNK_RADIUS) {
                val chunk = level.chunkSource.getChunk(cx + dx, cz + dz, false) ?: continue
                if (chunk.isEmpty) continue
                if (chunk.sections.any { it != null && !it.hasOnlyAir() }) return false
            }
        }
        return true
    }
}
