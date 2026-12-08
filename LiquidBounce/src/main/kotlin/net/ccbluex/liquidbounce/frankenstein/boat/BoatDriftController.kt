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

package net.ccbluex.liquidbounce.frankenstein.boat

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Closed-loop slip-angle ("Tokyo Drift") controller for boats on ice and water.
 *
 * On ice (`0.98` / `0.989` slipperiness), a boat's velocity vector lags behind its yaw (`yRot`).
 * Rather than pointing straight at the immediate waypoint (which slides wide into the outside wall),
 * this controller looks ahead to the upcoming corner/apex, computes a desired velocity heading and
 * an over-rotated counter-steer yaw that cancels lateral drift, and simulates candidate paddle
 * sequences over a multi-tick horizon to guarantee corridor clearance.
 */
class BoatDriftController(
    val aggressionPercent: Int = 100,
    val brakeAtSpanEnd: Boolean = false
) {

    private enum class ThrottleMode {
        AUTO,
        FULL,
        COAST,
        BRAKE
    }

    private data class PolicyCandidate(val yawOffset: Float, val throttle: ThrottleMode)

    private val candidates = listOf(
        PolicyCandidate(0f, ThrottleMode.AUTO),
        PolicyCandidate(0f, ThrottleMode.FULL),
        PolicyCandidate(0f, ThrottleMode.COAST),
        PolicyCandidate(0f, ThrottleMode.BRAKE),
        PolicyCandidate(-16f, ThrottleMode.AUTO),
        PolicyCandidate(16f, ThrottleMode.AUTO),
        PolicyCandidate(-30f, ThrottleMode.AUTO),
        PolicyCandidate(30f, ThrottleMode.AUTO),
        PolicyCandidate(-30f, ThrottleMode.COAST),
        PolicyCandidate(30f, ThrottleMode.COAST)
    )

    fun control(state: BoatPhysicsState, waypoints: List<PathPoint>, world: DriftWorld): BoatInput {
        if (waypoints.isEmpty()) {
            return BoatInput(up = false, down = false, left = false, right = false, targetYaw = state.yaw)
        }
        val nearestIdx = nearestWaypointIndex(state.x, state.z, waypoints)
        val (aim, far) = lookaheadPoints(state, waypoints, nearestIdx)

        val aimYaw = yawTowards(state.x, state.z, aim.x + 0.5, aim.z + 0.5)
        val segYaw = tangentYawAtLookahead(state, waypoints, nearestIdx, aimYaw)
        val (baseYaw, desiredYaw) = computeDriftTargetYaw(state, aimYaw, segYaw)

        val simTicks = if (state.surface.isIce) 22 else 10
        val best = selectBestCandidate(state, baseYaw, desiredYaw, aim, far, simTicks, world)
        val brakeEnd = shouldBrakeForSpanEnd(state, waypoints, world)
        return buildFinalInput(state, best, baseYaw, desiredYaw, brakeEnd)
    }

    private fun lookaheadPoints(
        state: BoatPhysicsState,
        waypoints: List<PathPoint>,
        nearestIdx: Int
    ): Pair<PathPoint, PathPoint> {
        val speed = hypot(state.vx, state.vz)
        val aimArcDist = if (state.surface.isIce) {
            (8.0 + speed * 7.0 * (aggressionPercent / 100.0)).coerceIn(7.0, 18.0)
        } else {
            5.0
        }
        val farArcDist = if (state.surface.isIce) {
            (18.0 + speed * 14.0 * (aggressionPercent / 100.0)).coerceIn(16.0, 34.0)
        } else {
            12.0
        }
        return pointAtArcLength(waypoints, nearestIdx, aimArcDist) to
            pointAtArcLength(waypoints, nearestIdx, farArcDist)
    }

    private fun tangentYawAtLookahead(
        state: BoatPhysicsState,
        waypoints: List<PathPoint>,
        nearestIdx: Int,
        fallbackYaw: Float
    ): Float {
        val speed = hypot(state.vx, state.vz)
        val lookDist = (9.0 + speed * 9.0 * (aggressionPercent / 100.0)).coerceIn(8.0, 20.0)
        val p1 = pointAtArcLength(waypoints, nearestIdx, (lookDist - 3.0).coerceAtLeast(0.0))
        val p2 = pointAtArcLength(waypoints, nearestIdx, lookDist + 4.0)
        return if (hypot((p2.x - p1.x).toDouble(), (p2.z - p1.z).toDouble()) > 1.5) {
            yawTowards(p1.x + 0.5, p1.z + 0.5, p2.x + 0.5, p2.z + 0.5)
        } else {
            fallbackYaw
        }
    }

    @Suppress("LongParameterList")
    private fun selectBestCandidate(
        state: BoatPhysicsState,
        baseYaw: Float,
        desiredYaw: Float,
        aim: PathPoint,
        far: PathPoint,
        simTicks: Int,
        world: DriftWorld
    ): PolicyCandidate {
        var best = candidates.first()
        var bestScore = Double.NEGATIVE_INFINITY
        for (cand in candidates) {
            val score = simulateScore(state, cand, baseYaw, desiredYaw, aim, far, simTicks, world)
            if (score > bestScore) {
                bestScore = score
                best = cand
            }
        }
        return best
    }

    private fun buildFinalInput(
        state: BoatPhysicsState,
        best: PolicyCandidate,
        baseYaw: Float,
        desiredYaw: Float,
        brakeEnd: Boolean
    ): BoatInput {
        val raw = stepPolicy(state, best, baseYaw, desiredYaw, tick = 0)
        return BoatInput(
            up = if (brakeEnd) false else raw.up,
            down = if (brakeEnd) true else raw.down,
            left = raw.left,
            right = raw.right,
            targetYaw = raw.targetYaw
        )
    }

    private fun shouldBrakeForSpanEnd(
        state: BoatPhysicsState,
        waypoints: List<PathPoint>,
        world: DriftWorld
    ): Boolean {
        if (!brakeAtSpanEnd || waypoints.isEmpty()) return false
        val speed = hypot(state.vx, state.vz)
        if (speed <= BoatMachine.SAFE_DISMOUNT_SPEED_BPT) return false
        val last = waypoints.last()
        val distToEnd = hypot(last.x + 0.5 - state.x, last.z + 0.5 - state.z)
        val (_, brakeDist) = BoatVelocitySimulator.simulateBraking(
            initial = state,
            world = world,
            safeSpeedBlocksPerTick = BoatMachine.SAFE_DISMOUNT_SPEED_BPT,
            maxTicks = 120,
        )
        val triggerDist = maxOf(brakeDist + BoatMachine.BRAKE_MARGIN_BLOCKS, if (state.surface.isIce) 8.0 else 4.0)
        return distToEnd <= triggerDist
    }

    private fun computeDriftTargetYaw(
        state: BoatPhysicsState,
        aimYaw: Float,
        segYaw: Float
    ): Pair<Float, Float> {
        if (!state.surface.isIce) return aimYaw to aimYaw
        val speed = hypot(state.vx, state.vz)
        if (speed < 0.15) return aimYaw to aimYaw
        val velYaw = Math.toDegrees(atan2(-state.vx, state.vz)).toFloat()
        val segTurn = BoatModel.wrapDegrees(segYaw - velYaw)
        val baseYaw = if (abs(segTurn) > 18f) segYaw else aimYaw
        val maxOversteer = (24f * (aggressionPercent / 100f)).coerceIn(8f, 32f)
        val oversteer = BoatModel.exactCounterSteerDegrees(
            state = state,
            targetHeadingYaw = baseYaw,
            horizonTicks = 10,
            maxCounterSteerDeg = maxOversteer
        )
        return baseYaw to BoatModel.wrapDegrees(baseYaw + oversteer)
    }

    @Suppress("LongParameterList")
    private fun simulateScore(
        initial: BoatPhysicsState,
        cand: PolicyCandidate,
        baseYaw: Float,
        desiredYaw: Float,
        aim: PathPoint,
        far: PathPoint,
        ticks: Int,
        world: DriftWorld
    ): Double {
        var cur = initial
        var clearancePenalty = abs(cand.yawOffset) * 0.05
        for (t in 0 until ticks) {
            val act = stepPolicy(cur, cand, baseYaw, desiredYaw, t)
            val nextSurf = world.surfaceAt(floor(cur.x).toInt(), floor(cur.z).toInt())
            cur = BoatModel.step(cur, act.up, act.down, act.left, act.right, nextSurf)
            val bx = floor(cur.x).toInt()
            val bz = floor(cur.z).toInt()
            if (!world.passable(bx, bz)) {
                return -10_000.0 + t * 50.0
            }
            if (!neighborsClear(cur.x, cur.z, world)) {
                clearancePenalty += 4.5
            }
            if (hypot(far.x + 0.5 - cur.x, far.z + 0.5 - cur.z) <= 2.0) {
                break
            }
        }
        val startDistAim = hypot(aim.x + 0.5 - initial.x, aim.z + 0.5 - initial.z)
        val endDistAim = hypot(aim.x + 0.5 - cur.x, aim.z + 0.5 - cur.z)
        val startDistFar = hypot(far.x + 0.5 - initial.x, far.z + 0.5 - initial.z)
        val endDistFar = hypot(far.x + 0.5 - cur.x, far.z + 0.5 - cur.z)
        val progress = (startDistAim - endDistAim) * 2.0 + (startDistFar - endDistFar) * 2.5
        val yawError = abs(BoatModel.wrapDegrees(cur.yaw - desiredYaw)) / 25.0
        val velAlign = velocityAlignment(cur, far)
        return progress + velAlign * 5.0 - yawError - clearancePenalty
    }

    private fun stepPolicy(
        state: BoatPhysicsState,
        cand: PolicyCandidate,
        baseYaw: Float,
        desiredYaw: Float,
        tick: Int
    ): BoatInput {
        val rawYaw = BoatModel.wrapDegrees(desiredYaw + cand.yawOffset)
        val relToBase = BoatModel.wrapDegrees(rawYaw - baseYaw).coerceIn(-36f, 36f)
        val targetYaw = BoatModel.wrapDegrees(baseYaw + relToBase)
        val base = BoatVelocitySimulator.followYawInput(state, targetYaw)
        if (tick >= 5) return base
        return when (cand.throttle) {
            ThrottleMode.AUTO -> base
            ThrottleMode.FULL -> base.copy(up = true, down = false)
            ThrottleMode.COAST -> base.copy(up = false, down = false)
            ThrottleMode.BRAKE -> base.copy(up = false, down = true)
        }
    }

    private fun neighborsClear(x: Double, z: Double, world: DriftWorld): Boolean {
        val margin = 0.65
        return world.passable(floor(x + margin).toInt(), floor(z).toInt()) &&
            world.passable(floor(x - margin).toInt(), floor(z).toInt()) &&
            world.passable(floor(x).toInt(), floor(z + margin).toInt()) &&
            world.passable(floor(x).toInt(), floor(z - margin).toInt())
    }

    private fun velocityAlignment(state: BoatPhysicsState, target: PathPoint): Double {
        val speed = hypot(state.vx, state.vz)
        if (speed < 0.05) return 0.0
        val dx = target.x + 0.5 - state.x
        val dz = target.z + 0.5 - state.z
        val dist = hypot(dx, dz)
        if (dist < 1e-3) return 1.0
        return (state.vx * dx + state.vz * dz) / (speed * dist)
    }
}

private fun nearestWaypointIndex(x: Double, z: Double, waypoints: List<PathPoint>): Int {
    var bestIdx = 0
    var bestDist = Double.MAX_VALUE
    for (i in waypoints.indices) {
        val pt = waypoints[i]
        val d = hypot(pt.x + 0.5 - x, pt.z + 0.5 - z)
        if (d < bestDist) {
            bestDist = d
            bestIdx = i
        }
    }
    return bestIdx
}

private fun pointAtArcLength(waypoints: List<PathPoint>, startIdx: Int, targetArc: Double): PathPoint {
    var accum = 0.0
    val clampedStart = startIdx.coerceIn(0, waypoints.lastIndex)
    for (i in (clampedStart + 1)..waypoints.lastIndex) {
        val prev = waypoints[i - 1]
        val curr = waypoints[i]
        accum += hypot((curr.x - prev.x).toDouble(), (curr.z - prev.z).toDouble())
        if (accum >= targetArc) {
            return curr
        }
    }
    return waypoints.last()
}

private fun yawTowards(fromX: Double, fromZ: Double, toX: Double, toZ: Double): Float {
    val dx = toX - fromX
    val dz = toZ - fromZ
    return Math.toDegrees(atan2(-dx, dz)).toFloat()
}
