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
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativePlayerTickSimulator
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeSimulationGate
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync
import net.minecraft.client.player.LocalPlayer
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Native multi-tick reachability for [ModuleHoleSnap] and SmartUtility's CombatHoleAlert: each candidate
 * hole is approached in closed loop (the same WASD steering LegitInput mode uses) through the mirrored
 * world, so walled-off holes or holes behind lava lose to slightly farther open ones.
 */
internal object HoleSnapPlanner {

    private const val ENTER_RADIUS = 0.3
    private const val ENTER_DEPTH = 0.6
    private const val BRAKE_SPEED_FACTOR = 2.2
    private const val BRAKE_MARGIN = 0.08
    private const val FORWARD_HALF_ANGLE = 67.5
    private const val BACKWARD_HALF_ANGLE = 112.5
    private const val STRAFE_DEAD_ANGLE = 22.5

    /**
     * WASD toward ([targetX], [targetZ]) relative to the player's yaw, releasing every key inside the
     * friction stopping distance so the player settles on the centre instead of overshooting.
     * Jumps when walking into a ledge on the ground (slab / stair / 1-block lip).
     */
    fun steerControl(s: PlayerPhysicsSnapshot, targetX: Double, targetZ: Double): NativeControlInput {
        val dx = targetX - s.x
        val dz = targetZ - s.z
        val dist = hypot(dx, dz)
        val speed = hypot(s.vx.toDouble(), s.vz.toDouble())
        if (dist < speed * BRAKE_SPEED_FACTOR + BRAKE_MARGIN) return idle(jump = false)

        // Minecraft yaw: 0 = +Z (south), -90 = +X (east)
        val targetYaw = Math.toDegrees(atan2(-dx, dz))
        val rel = wrapDegrees(targetYaw - s.yaw)
        val forward = when {
            abs(rel) < FORWARD_HALF_ANGLE -> 1
            abs(rel) > BACKWARD_HALF_ANGLE -> -1
            else -> 0
        }
        val strafe = when {
            rel > STRAFE_DEAD_ANGLE && rel < 180.0 - STRAFE_DEAD_ANGLE -> 1
            rel < -STRAFE_DEAD_ANGLE && rel > -180.0 + STRAFE_DEAD_ANGLE -> -1
            else -> 0
        }
        return NativeControlInput(
            forward = forward,
            strafe = strafe,
            jump = s.horizCollision && s.onGround,
            sneak = false,
            sprint = false,
            paddleLeft = false,
            paddleRight = false,
            boost = false,
            yawDelta = 0f,
            pitchDelta = 0f,
        )
    }

    /** Ticks until the steered player drops into [hole]'s column, or null if it cannot within [maxTicks]. */
    fun estimateTicksToHole(ctx: Long, start: PlayerPhysicsSnapshot, hole: BlockPos, maxTicks: Int): Int? {
        val cx = hole.x + 0.5
        val cz = hole.z + 0.5
        var s = start
        for (t in 1..maxTicks) {
            val step = TungstenNative.simulatePlayerTicks(ctx, s, listOf(steerControl(s, cx, cz)), tickCount = 1)
            s = step.firstOrNull() ?: return null
            if (s.hitLethalHazard || s.touchedLava || s.fallDamaged) return null
            if (hypot(s.x - cx, s.z - cz) < ENTER_RADIUS && s.y <= hole.y + ENTER_DEPTH) return t
        }
        return null
    }

    /** Fastest reachable hole (ties: nearest), or null when none of [candidates] is reachable. */
    fun rankCandidateHoles(
        ctx: Long,
        start: PlayerPhysicsSnapshot,
        candidates: List<BlockPos>,
        predictTicks: Int,
    ): BlockPos? {
        var best: BlockPos? = null
        var bestTicks = Int.MAX_VALUE
        var bestDistSq = Double.MAX_VALUE
        for (hole in candidates) {
            val ticks = estimateTicksToHole(ctx, start, hole, predictTicks) ?: continue
            val dx = hole.x + 0.5 - start.x
            val dz = hole.z + 0.5 - start.z
            val distSq = dx * dx + dz * dz
            if (ticks < bestTicks || (ticks == bestTicks && distSq < bestDistSq)) {
                best = hole
                bestTicks = ticks
                bestDistSq = distSq
            }
        }
        return best
    }

    /** CombatHoleAlert: nearest safe hole within [range] the player can physically enter, with its ETA. */
    fun nearestReachableSafeHole(player: LocalPlayer, range: Int, maxTicks: Int): Pair<BlockPos, Int>? {
        if (!NativeSimulationGate.canUseForPlayer(player, isLocalPlayer = true)) return null
        val ctx = TungstenWorldSync.simulationContext()
        if (ctx == 0L) return null
        val start = NativePlayerTickSimulator.snapshotFromPlayer(player, isLocalPlayer = true)
        return ModuleHoleSnap.nearestSafeHoles(range, limit = 6)
            .mapNotNull { hole -> estimateTicksToHole(ctx, start, hole, maxTicks)?.let { hole to it } }
            .minByOrNull { it.second }
    }

    private fun idle(jump: Boolean) = NativeControlInput(0, 0, jump, false, false, false, false, false, 0f, 0f)

    private fun wrapDegrees(deg: Double): Double {
        var w = deg % 360.0
        if (w >= 180.0) w -= 360.0
        if (w < -180.0) w += 360.0
        return w
    }
}
