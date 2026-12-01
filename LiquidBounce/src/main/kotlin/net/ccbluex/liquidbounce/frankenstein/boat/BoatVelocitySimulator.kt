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

data class CornerBrakingAdvice(
    val turnAngleDeg: Float,
    val distanceToApex: Double,
    val recommendedSpeedBps: Double,
    val shouldBrake: Boolean
)

data class BoatSimFrame(
    val tick: Int,
    val state: BoatPhysicsState,
    val speedBlocksPerTick: Double,
    val speedBps: Double,
    val slipAngleDeg: Float,
    val distanceFromStart: Double,
    val collided: Boolean
)

data class BoatSimResult(
    val frames: List<BoatSimFrame>,
    val finalState: BoatPhysicsState,
    val peakSpeedBps: Double,
    val totalDistance: Double,
    val firstCollisionTick: Int,
    val stoppingDistanceBlocks: Double,
    val stoppingTicks: Int
)

/**
 * Multi-tick predictive velocity and trajectory simulator for vanilla `AbstractBoat` physics.
 *
 * Predicts forward speed profiles (`v_{t+1} = v_t * m + a`), slip angles, wall collisions,
 * and surface-aware braking distances across water, ice, packed ice, and blue ice.
 */
object BoatVelocitySimulator {

    const val TICKS_PER_SECOND = 20.0
    private const val FORWARD_ACCEL = 0.04
    private const val DEFAULT_SAFE_STOP_SPEED = 0.22

    /**
     * Exact steady-state asymptotic speed (`blocks/tick`) under continuous forward paddling (`+0.04/tick`):
     * `v_inf = 0.04 / (1.0 - friction(surface))`.
     */
    fun terminalSpeedBlocksPerTick(surface: BoatSurface): Double {
        val m = BoatModel.friction(surface)
        return FORWARD_ACCEL / (1.0 - m).coerceAtLeast(1e-4)
    }

    /**
     * Exact steady-state asymptotic speed in blocks/second (`m/s`).
     */
    fun terminalSpeedBps(surface: BoatSurface): Double =
        terminalSpeedBlocksPerTick(surface) * TICKS_PER_SECOND

    /**
     * Recommended maximum entry speed (`m/s`) for an upcoming corner of [turnAngleDeg] degrees on [surface].
     */
    fun recommendedCornerEntrySpeedBps(turnAngleDeg: Float, surface: BoatSurface): Double {
        val clampedTurn = abs(turnAngleDeg).coerceIn(0f, 180f)
        val term = terminalSpeedBps(surface)
        if (clampedTurn < 12f) return term
        val sharpness = (clampedTurn / 90f).coerceIn(0.1f, 2.0f)
        val gripFactor = if (surface == BoatSurface.BLUE_ICE) 0.42 else if (surface.isIce) 0.52 else 0.85
        return (term * gripFactor / sharpness).coerceIn(4.5, term)
    }

    fun evaluateCornerBraking(
        state: BoatPhysicsState,
        waypoints: List<PathPoint>,
        world: DriftWorld
    ): CornerBrakingAdvice {
        if (waypoints.size < 3) {
            return CornerBrakingAdvice(0f, Double.POSITIVE_INFINITY, terminalSpeedBps(state.surface), false)
        }
        val curSpeedBps = hypot(state.vx, state.vz) * TICKS_PER_SECOND
        val velYaw = if (curSpeedBps > 1.0) {
            Math.toDegrees(atan2(-state.vx, state.vz)).toFloat()
        } else {
            state.yaw
        }
        var maxTurn = 0f
        var apexDist = Double.POSITIVE_INFINITY
        for (i in 1 until waypoints.lastIndex) {
            val prev = waypoints[i - 1]
            val apex = waypoints[i]
            val next = waypoints[i + 1]
            val dist = hypot(apex.x + 0.5 - state.x, apex.z + 0.5 - state.z)
            if (dist !in 2.0..36.0) continue
            val inYaw = Math.toDegrees(atan2(-(apex.x - prev.x).toDouble(), (apex.z - prev.z).toDouble())).toFloat()
            val outYaw = Math.toDegrees(atan2(-(next.x - apex.x).toDouble(), (next.z - apex.z).toDouble())).toFloat()
            val legTurn = abs(BoatModel.wrapDegrees(outYaw - inYaw))
            val relTurn = abs(BoatModel.wrapDegrees(outYaw - velYaw))
            val turn = maxOf(legTurn, relTurn)
            if (turn > maxTurn) {
                maxTurn = turn
                apexDist = dist
            }
        }
        val recBps = recommendedCornerEntrySpeedBps(maxTurn, state.surface)
        val (_, brakeDist) = simulateBraking(state, world, safeSpeedBlocksPerTick = recBps / TICKS_PER_SECOND)
        val shouldBrake = maxTurn >= 45f && curSpeedBps > recBps && apexDist <= maxOf(brakeDist + 4.0, 14.0)
        return CornerBrakingAdvice(
            turnAngleDeg = maxTurn,
            distanceToApex = apexDist,
            recommendedSpeedBps = recBps,
            shouldBrake = shouldBrake
        )
    }

    @Suppress("LongParameterList")
    fun simulateConstantInput(
        initial: BoatPhysicsState,
        up: Boolean,
        down: Boolean,
        left: Boolean,
        right: Boolean,
        ticks: Int,
        world: DriftWorld
    ): BoatSimResult = simulateWithPolicy(initial, ticks, world) { _ ->
        BoatInput(up = up, down = down, left = left, right = right, targetYaw = initial.yaw)
    }

    fun simulateForward(
        initial: BoatPhysicsState,
        targetYaw: Float,
        ticks: Int,
        world: DriftWorld
    ): BoatSimResult = simulateWithPolicy(initial, ticks, world) { cur ->
        followYawInput(cur, targetYaw)
    }

    fun followYawInput(state: BoatPhysicsState, desiredYaw: Float): BoatInput {
        val steer = chooseRotationSteer(state, desiredYaw)
        val left = steer < 0
        val right = steer > 0
        val noseMisaligned = abs(BoatModel.wrapDegrees(desiredYaw - state.yaw)) > 45f
        val speed = hypot(state.vx, state.vz)
        val up = !noseMisaligned || speed < 0.35
        val down = noseMisaligned && speed > 0.65
        return BoatInput(up = up, down = down, left = left, right = right, targetYaw = desiredYaw)
    }

    /**
     * Phase-plane rotational controller (`-1` = left, `0` = coast, `+1` = right) that caps angular
     * velocity and counter-paddles at the exact angular stopping distance (`angularStoppingDegrees`)
     * so the boat reaches [desiredYaw] with zero overspin.
     */
    fun chooseRotationSteer(state: BoatPhysicsState, desiredYaw: Float): Int {
        val yawError = BoatModel.wrapDegrees(desiredYaw - state.yaw)
        val maxRate = if (state.surface.isIce) 6.8f else 8.5f
        val w = state.deltaRotation
        if (w > maxRate) return -1
        if (w < -maxRate) return 1
        if (abs(yawError) <= 1.2f) {
            return when {
                w > 0.65f -> -1
                w < -0.65f -> 1
                else -> 0
            }
        }
        val dir = if (yawError >= 0f) 1 else -1
        if (w * dir < -0.2f) {
            return dir
        }
        val decay = BoatModel.friction(state.surface).toFloat()
        val dist = abs(yawError)
        val wAcc = w * decay + dir * 1.0f
        val stopAcc = (wAcc + BoatModel.angularStoppingDegrees(wAcc, state.surface)) * dir
        val wCoast = w * decay
        val stopCoast = (wCoast + BoatModel.angularStoppingDegrees(wCoast, state.surface)) * dir
        return when {
            abs(wAcc) <= maxRate && stopAcc <= dist + 0.4f -> dir
            stopCoast <= dist + 0.4f && abs(wCoast) > 0.5f -> 0
            else -> -dir
        }
    }

    fun simulateBraking(
        initial: BoatPhysicsState,
        world: DriftWorld,
        safeSpeedBlocksPerTick: Double = DEFAULT_SAFE_STOP_SPEED,
        maxTicks: Int = 80
    ): Pair<Int, Double> {
        var cur = initial
        var distance = 0.0
        var ticks = 0
        for (t in 0 until maxTicks) {
            if (hypot(cur.vx, cur.vz) <= safeSpeedBlocksPerTick) break
            val prevX = cur.x
            val prevZ = cur.z
            val nextSurf = world.surfaceAt(floor(cur.x).toInt(), floor(cur.z).toInt())
            cur = BoatModel.step(cur, up = false, down = true, left = false, right = false, nextSurface = nextSurf)
            distance += hypot(cur.x - prevX, cur.z - prevZ)
            ticks = t + 1
            if (!world.passable(floor(cur.x).toInt(), floor(cur.z).toInt())) break
        }
        return ticks to distance
    }

    private inline fun simulateWithPolicy(
        initial: BoatPhysicsState,
        ticks: Int,
        world: DriftWorld,
        policy: (BoatPhysicsState) -> BoatInput
    ): BoatSimResult {
        val frames = ArrayList<BoatSimFrame>(ticks.coerceAtLeast(0))
        var cur = initial
        var totalDist = 0.0
        var peakBps = hypot(initial.vx, initial.vz) * TICKS_PER_SECOND
        var firstCollision = -1

        for (t in 0 until ticks) {
            val prevX = cur.x
            val prevZ = cur.z
            val act = policy(cur)
            val nextSurf = world.surfaceAt(floor(cur.x).toInt(), floor(cur.z).toInt())
            cur = BoatModel.step(cur, act.up, act.down, act.left, act.right, nextSurf)
            totalDist += hypot(cur.x - prevX, cur.z - prevZ)
            val speed = hypot(cur.vx, cur.vz)
            val bps = speed * TICKS_PER_SECOND
            if (bps > peakBps) peakBps = bps
            val bx = floor(cur.x).toInt()
            val bz = floor(cur.z).toInt()
            val collided = !world.passable(bx, bz)
            if (collided && firstCollision == -1) {
                firstCollision = t
            }
            frames += BoatSimFrame(
                tick = t + 1,
                state = cur,
                speedBlocksPerTick = speed,
                speedBps = bps,
                slipAngleDeg = BoatModel.slipAngleDegrees(cur),
                distanceFromStart = totalDist,
                collided = collided
            )
            if (collided) break
        }

        val (stopTicks, stopDist) = simulateBraking(initial, world)
        return BoatSimResult(
            frames = frames,
            finalState = cur,
            peakSpeedBps = peakBps,
            totalDistance = totalDist,
            firstCollisionTick = firstCollision,
            stoppingDistanceBlocks = stopDist,
            stoppingTicks = stopTicks
        )
    }
}
