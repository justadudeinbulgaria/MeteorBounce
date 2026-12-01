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
package net.ccbluex.liquidbounce.frankenstein.tungsten

import net.ccbluex.liquidbounce.injection.mixins.minecraft.entity.projectile.MixinFireworkRocketEntityAccessor
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.projectile.FireworkRocketEntity

/** Burn time of a rocket as `FireworkRocketEntity`'s item constructor rolls it, without the random part. */
private const val TICKS_PER_FLIGHT = 10

/** Mean of `nextInt(6) + nextInt(7)` (2.5 + 3), rounded down. */
private const val MEAN_RANDOM_LIFETIME = 5

private const val MAX_BOOST_TICKS = 255

/**
 * The rocket's lifetime: [syncedLifetime] when known; a client only sees rockets built from spawn packets, whose
 * lifetime field stays 0, so it is estimated from the item's [flightDuration] as
 * `10 * (1 + flightDuration) + nextInt(6) + nextInt(7)` at the random part's mean.
 */
internal fun rocketLifetime(syncedLifetime: Int, flightDuration: Int): Int =
    if (syncedLifetime > 0) syncedLifetime else TICKS_PER_FLIGHT * (1 + flightDuration) + MEAN_RANDOM_LIFETIME

/**
 * `PlayerPhysicsSnapshot.boostTicks` for a rocket that has lived [life] ticks of [lifetime]: the native glide branch
 * pushes once per simulated tick while boostTicks > 0, then decrements. A rocket pushes at the start of each of its
 * ticks and only then increments life; the server explodes it once life exceeds lifetime. From a tick start the
 * pushes still to come are those at life = [life]..[lifetime]: the coming tick counts.
 */
internal fun rocketBoostTicks(life: Int, lifetime: Int): Int = (lifetime - life + 1).coerceIn(0, MAX_BOOST_TICKS)

/**
 * Firework rockets attached to entities, by entity id; rebuilt once per tick on the game thread (before the
 * prediction epoch captures the local start), read from any thread.
 */
internal object AttachedRockets {
    @Volatile private var byEntity: Map<Int, FireworkRocketEntity> = emptyMap()

    /** Game thread, once per tick: one pass over the level's entities. */
    fun refresh(level: ClientLevel?) {
        if (level == null) {
            byEntity = emptyMap()
            return
        }
        val found = HashMap<Int, FireworkRocketEntity>()
        for (entity in level.entitiesForRendering()) {
            if (entity !is FireworkRocketEntity || !entity.isAlive) continue
            val target = attachedId(entity)
            if (target < 0) continue
            // Several rockets on one player: the native glide branch carries one boost, keep the longest.
            val held = found[target]
            if (held == null || remainingOf(entity) > remainingOf(held)) found[target] = entity
        }
        byEntity = found
    }

    /** The rocket boost ticks still to come for [entity]; 0 unless it glides with a live rocket attached. */
    fun boostTicksOf(entity: LivingEntity): Int {
        if (!entity.isFallFlying) return 0
        val rocket = byEntity[entity.id]?.takeIf { it.isAlive && attachedId(it) == entity.id } ?: return 0
        return remainingOf(rocket)
    }

    private fun attachedId(rocket: FireworkRocketEntity): Int =
        rocket.entityData.get(MixinFireworkRocketEntityAccessor.getAttachedToTargetData()).orElse(-1)

    private fun remainingOf(rocket: FireworkRocketEntity): Int {
        val accessor = rocket as MixinFireworkRocketEntityAccessor
        val flight = rocket.item.get(DataComponents.FIREWORKS)?.flightDuration() ?: 0
        return rocketBoostTicks(accessor.life, rocketLifetime(accessor.lifetime, flight))
    }
}
