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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.DeathEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.minecraft.client.Minecraft
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player

/**
 * Tracks the most recently attacked combat target up to [MEMORY_CAP_MS] and resolves
 * the active target for visual modules such as TargetEsp.
 */
object AnubisCombatTarget : EventListener {

    private const val MEMORY_CAP_MS = 30_000L

    private var lastHit: LivingEntity? = null
    private var lastHitAtMs: Long = 0L

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        if (!event.isCancelled && event.entity is LivingEntity && isValidTarget(event.entity, playersOnly = false)) {
            recordHit(event.entity, System.currentTimeMillis())
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val entity = lastHit ?: return@handler
        val nowMs = System.currentTimeMillis()
        if (!isValidTarget(entity, playersOnly = false) || nowMs - lastHitAtMs > MEMORY_CAP_MS) {
            clear()
        }
    }

    @Suppress("unused")
    private val deathHandler = handler<DeathEvent> {
        clear()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        clear()
    }

    fun recordHit(entity: LivingEntity, nowMs: Long = System.currentTimeMillis()) {
        lastHit = entity
        lastHitAtMs = nowMs
    }

    /**
     * Returns the last attacked entity within [memoryMs] (clamped to 30s), or if none and
     * [crosshairPick] is true, the entity currently under the player's crosshair.
     */
    fun resolveTarget(memoryMs: Long, crosshairPick: Boolean, playersOnly: Boolean): LivingEntity? {
        val windowMs = memoryMs.coerceIn(0L, MEMORY_CAP_MS)
        val nowMs = System.currentTimeMillis()
        val remembered = lastHit
        if (remembered != null && nowMs - lastHitAtMs <= windowMs && isValidTarget(remembered, playersOnly)) {
            return remembered
        }

        if (crosshairPick) {
            val client: Minecraft? = Minecraft.getInstance()
            val picked = client?.crosshairPickEntity
            if (picked is LivingEntity && isValidTarget(picked, playersOnly)) {
                return picked
            }
        }
        return null
    }

    fun clear() {
        lastHit = null
        lastHitAtMs = 0L
    }

    private fun isValidTarget(entity: LivingEntity, playersOnly: Boolean): Boolean {
        val client: Minecraft? = Minecraft.getInstance()
        val world = client?.level
        val self = client?.player
        return entity !== self &&
            entity !is ArmorStand &&
            entity.isAlive &&
            (world == null || entity.level() === world) &&
            (!playersOnly || entity is Player)
    }
}
