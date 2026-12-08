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

import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderPredictUtility
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync
import net.ccbluex.liquidbounce.frankenstein.tungsten.WorldScenePacker
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.item.PrimedTnt
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/**
 * Trajectory-based threat forecast for [RuleSnapshots] from the native WorldScene: the local player is
 * rolled 40 ticks (2 s) forward with the current keys, then
 * - a fall already 4+ blocks old is followed along its curve to where it lands (lava, fire/cactus, void, water),
 * - primed TNT with a fuse of 1..40 ticks is evaluated at the player's predicted position at its fuse tick,
 * - in-flight arrows / tridents / fireballs whose wall-clipped paths meet the predicted body are counted once.
 * Null when the native path is unavailable (gliding, a movement module active, scene not mirrored...):
 * RuleSnapshots then keeps its classic straight-down / distance estimates. Game thread only; memoized per tick.
 */
internal class NativeThreatForecast {

    @Suppress("LongParameterList")
    class Forecast(
        /** Curved fall height (fallen so far + drop to the landing) when the fall's landing was found */
        val landingFallHeight: Int?,
        val landingInWater: Boolean,
        val landingDamage: Double,
        val landingLabel: String?,
        /** Raw (pre-armour) explosion damage of every primed TNT going off within the horizon */
        val timedTntDamage: List<Double>,
        /** Damaging projectiles predicted to hit */
        val projectileHits: Int,
        val arrowOwnerNames: Set<String>,
        /** Fall damage multiplier of the predicted landing block (Honey/Hay = 0.2, Bed = 0.5, Slime = 0.0) */
        val landingFallMultiplier: Double = DeathPredictor.FALL_MULT_DEFAULT,
    )

    private var cachedTick = Int.MIN_VALUE
    private var cachedFallKey = false
    private var cached: Forecast? = null

    /**
     * This tick's forecast. The fall is only followed while off the ground, not [gliding], going down and
     * [DeathPredictor]'s 4-block fall start is behind (walking past an edge is never a fall).
     */
    fun forecastFor(player: LocalPlayer, gliding: Boolean): Forecast? {
        val falling = !player.onGround() && !gliding && player.deltaMovement.y < 0.0 &&
            player.fallDistance >= FALL_FORECAST_START
        return forecast(player, falling)
    }

    private fun forecast(player: LocalPlayer, falling: Boolean): Forecast? {
        if (player.tickCount == cachedTick && falling == cachedFallKey) return cached
        cachedTick = player.tickCount
        cachedFallKey = falling
        cached = compute(player, falling)
        return cached
    }

    private fun compute(player: LocalPlayer, falling: Boolean): Forecast? {
        if (!mc.isSameThread) return null
        val level = mc.level ?: return null
        val ctx = TungstenWorldSync.simulationContext()
        if (ctx == 0L) return null
        val states = ThunderPredictUtility.predictTrajectoryCached(player, HORIZON)
        if (states.size < HORIZON) return null

        val landing = if (falling) findLanding(player, level, states) else null
        val bodyHeight = player.bbHeight.toDouble().coerceAtLeast(MIN_BODY_HEIGHT)
        val (hits, owners) = projectileHits(ctx, level, states, bodyHeight)
        return Forecast(
            landingFallHeight = landing?.fallHeight,
            landingInWater = landing?.inWater == true,
            landingDamage = landing?.damage ?: 0.0,
            landingLabel = landing?.label,
            timedTntDamage = timedTnt(player, level, states),
            projectileHits = hits,
            arrowOwnerNames = owners,
            landingFallMultiplier = landing?.fallMultiplier ?: DeathPredictor.FALL_MULT_DEFAULT,
        )
    }

    private class Landing(
        val fallHeight: Int?,
        val inWater: Boolean,
        val damage: Double,
        val label: String?,
        val fallMultiplier: Double = DeathPredictor.FALL_MULT_DEFAULT,
    )

    private fun findLanding(player: Player, level: ClientLevel, states: List<PlayerPhysicsSnapshot>): Landing? =
        states.firstNotNullOfOrNull { s ->
            when {
                s.y < level.minY -> Landing(
                    fallHeight = null,
                    inWater = false,
                    damage = VOID_DAMAGE,
                    label = DeathPredictor.LANDING_VOID,
                )
                s.touchedLava -> Landing(
                    fallHeight = null,
                    inWater = false,
                    damage = LAVA_DAMAGE,
                    label = "lava landing",
                )
                s.hitLethalHazard -> Landing(
                    fallHeight = null,
                    inWater = false,
                    damage = HAZARD_DAMAGE,
                    label = "hazard landing",
                )
                s.onGround || s.touchingWater -> Landing(
                    fallHeight = (player.fallDistance + (player.y - s.y)).toInt().coerceAtLeast(0),
                    inWater = s.touchingWater,
                    damage = 0.0,
                    label = null,
                    fallMultiplier = landingMultiplierAt(level, s.x.toDouble(), s.y.toDouble(), s.z.toDouble()),
                )
                else -> null
            }
        }

    private fun landingMultiplierAt(level: ClientLevel, x: Double, y: Double, z: Double): Double {
        val atFeet = blockFallMultiplier(level.getBlockState(BlockPos.containing(x, y, z)).block)
        if (atFeet < DeathPredictor.FALL_MULT_DEFAULT) return atFeet
        return blockFallMultiplier(level.getBlockState(BlockPos.containing(x, y - LANDING_PROBE_DEPTH, z)).block)
    }

    private fun timedTnt(player: Player, level: ClientLevel, states: List<PlayerPhysicsSnapshot>): List<Double> {
        val result = ArrayList<Double>(2)
        for (entity in level.entitiesForRendering()) {
            if (entity !is PrimedTnt || entity.distanceTo(player) > TNT_RANGE) continue
            val fuse = entity.fuse
            // Freshly lit TNT (fuse > 2 s) is not about to kill anyone; a dud (fuse <= 0) never will
            if (fuse !in 1..HORIZON) continue
            val s = states[(fuse - 1).coerceIn(0, states.lastIndex)]
            val d = entity.position().distanceTo(Vec3(s.x.toDouble(), s.y.toDouble(), s.z.toDouble()))
            result += DeathPredictor.explosionDamage(Explosive(ExplosiveKind.TNT_PRIMED, d))
        }
        return result
    }

    private fun projectileHits(
        ctx: Long,
        level: ClientLevel,
        states: List<PlayerPhysicsSnapshot>,
        bodyHeight: Double,
    ): Pair<Int, Set<String>> {
        var hits = 0
        val owners = HashSet<String>()
        for (proj in TungstenNative.queryProjectiles(ctx, maxProjectiles = 32, maxTicksPerProj = HORIZON)) {
            if (proj.kind !in DAMAGING_KINDS) continue
            val reached = reachesBody(
                stopTick = proj.stopTick,
                radius = proj.radius,
                bodyHeight = bodyHeight,
                states = states,
            ) { t -> proj.x(t) to (proj.y(t) to proj.z(t)) }
            if (!reached) continue
            hits++
            (level.getEntity(proj.ownerId) as? Player)?.let { owners += it.gameProfile.name }
        }
        return hits to owners
    }

    private inline fun reachesBody(
        stopTick: Int,
        radius: Float,
        bodyHeight: Double,
        states: List<PlayerPhysicsSnapshot>,
        pos: (Int) -> Pair<Float, Pair<Float, Float>>,
    ): Boolean {
        val last = minOf(stopTick, HORIZON, states.size)
        for (t in 1..last) {
            val s = states[t - 1]
            val body = AABB(
                s.x - HALF_WIDTH, s.y.toDouble(), s.z - HALF_WIDTH,
                s.x + HALF_WIDTH, s.y + bodyHeight, s.z + HALF_WIDTH,
            ).inflate(radius.toDouble())
            val (ax, a) = pos(t - 1)
            val (bx, b) = pos(t)
            val from = Vec3(ax.toDouble(), a.first.toDouble(), a.second.toDouble())
            val to = Vec3(bx.toDouble(), b.first.toDouble(), b.second.toDouble())
            if (body.contains(to) || body.clip(from, to).isPresent) return true
        }
        return false
    }

    private companion object {
        const val HORIZON = 40
        const val FALL_FORECAST_START = 4.0
        const val TNT_RANGE = 16.0
        const val HALF_WIDTH = 0.3
        const val MIN_BODY_HEIGHT = 0.4
        const val LANDING_PROBE_DEPTH = 0.2
        const val VOID_DAMAGE = 1000.0
        const val LAVA_DAMAGE = 16.0
        const val HAZARD_DAMAGE = 4.0
        val DAMAGING_KINDS = setOf(WorldScenePacker.KIND_ARROW, WorldScenePacker.KIND_TRIDENT, WorldScenePacker.KIND_FIREBALL)
    }
}
