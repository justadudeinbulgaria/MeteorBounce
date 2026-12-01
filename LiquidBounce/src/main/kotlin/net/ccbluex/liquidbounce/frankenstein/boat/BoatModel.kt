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

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

data class BoatPhysicsState(
    val x: Double,
    val z: Double,
    val vx: Double,
    val vz: Double,
    val yaw: Float,
    val deltaRotation: Float,
    val surface: BoatSurface
)

data class BoatInput(
    val up: Boolean,
    val down: Boolean,
    val left: Boolean,
    val right: Boolean,
    val targetYaw: Float
)

fun interface DriftWorld {
    fun surfaceAt(x: Int, z: Int): BoatSurface = if (passable(x, z)) BoatSurface.ICE else BoatSurface.LAND

    fun passable(x: Int, z: Int): Boolean
}

/**
 * Vanilla `AbstractBoat` horizontal physics (`floatBoat` + `controlBoat`):
 * momentum decays by surface slipperiness (`0.9` in water, `0.98` on ice, `0.989` on blue ice),
 * rotational velocity (`deltaRotation`) is damped by `invFriction` and incremented by `±1°` per
 * tick, and paddle acceleration (`+0.04` forward, `-0.005` backward, `+0.005` on single-paddle
 * turn without forward/back) is applied along the boat's nose direction `(-sin(yaw), cos(yaw))`.
 */
object BoatModel {

    private const val FORWARD_ACCEL = 0.04
    private const val BACKWARD_ACCEL = -0.005
    private const val TURN_ONLY_ACCEL = 0.005
    private const val MIN_SPEED_FOR_SLIP = 0.02

    fun friction(surface: BoatSurface): Double = when (surface) {
        BoatSurface.BLUE_ICE -> 0.989
        BoatSurface.ICE -> 0.98
        BoatSurface.WATER_SOURCE, BoatSurface.WATER_FLOWING -> 0.90
        BoatSurface.LAND -> 0.60
    }

    @Suppress("LongParameterList")
    fun step(
        state: BoatPhysicsState,
        up: Boolean,
        down: Boolean,
        left: Boolean,
        right: Boolean,
        nextSurface: BoatSurface = state.surface
    ): BoatPhysicsState {
        val momentum = friction(state.surface)
        val rotDecay = momentum.toFloat()
        var nextDeltaRot = state.deltaRotation * rotDecay
        if (left) nextDeltaRot -= 1.0f
        if (right) nextDeltaRot += 1.0f
        val nextYaw = wrapDegrees(state.yaw + nextDeltaRot)

        var accel = 0.0
        if (left != right && !up && !down) {
            accel += TURN_ONLY_ACCEL
        }
        if (up) accel += FORWARD_ACCEL
        if (down) accel += BACKWARD_ACCEL

        val rad = Math.toRadians(nextYaw.toDouble())
        val noseX = -sin(rad)
        val noseZ = cos(rad)

        val dampedVx = state.vx * momentum + noseX * accel
        val dampedVz = state.vz * momentum + noseZ * accel

        return BoatPhysicsState(
            x = state.x + dampedVx,
            z = state.z + dampedVz,
            vx = dampedVx,
            vz = dampedVz,
            yaw = nextYaw,
            deltaRotation = nextDeltaRot,
            surface = nextSurface
        )
    }

    fun slipAngleDegrees(state: BoatPhysicsState): Float {
        val speed = hypot(state.vx, state.vz)
        if (speed < MIN_SPEED_FOR_SLIP) return 0f
        val velYaw = Math.toDegrees(atan2(-state.vx, state.vz)).toFloat()
        return wrapDegrees(state.yaw - velYaw)
    }

    /**
     * Exact angular displacement (in degrees) required to brake [deltaRotation] to `0°/tick`
     * under continuous opposite-paddle counter-steering (`±1°/tick`) on [surface].
     */
    fun angularStoppingDegrees(deltaRotation: Float, surface: BoatSurface): Float {
        val decay = friction(surface).toFloat()
        var w = deltaRotation
        val dir = if (w >= 0f) 1f else -1f
        var totalAngle = 0f
        var steps = 0
        while (w * dir > 0.05f && steps < 64) {
            w = w * decay - dir * 1.0f
            if (w * dir <= 0f) break
            totalAngle += w
            steps++
        }
        return totalAngle
    }

    /**
     * Exact yaw at which the boat will come to rotational rest (`deltaRotation = 0`) if full
     * opposite-paddle counter-steering is applied starting on the next tick.
     */
    fun predictRestingYaw(state: BoatPhysicsState): Float =
        wrapDegrees(state.yaw + angularStoppingDegrees(state.deltaRotation, state.surface))

    /**
     * Exact counter-steer angle (in degrees) relative to [targetHeadingYaw] required by the discrete
     * linear recurrence `v_{t+1} = m * v_t + a * nose` to cancel lateral velocity perpendicular to
     * [targetHeadingYaw] over [horizonTicks] of forward paddling (`a = 0.04`).
     */
    fun exactCounterSteerDegrees(
        state: BoatPhysicsState,
        targetHeadingYaw: Float,
        horizonTicks: Int = 18,
        maxCounterSteerDeg: Float = 26f
    ): Float {
        val speed = hypot(state.vx, state.vz)
        if (speed < MIN_SPEED_FOR_SLIP) return 0f
        val m = friction(state.surface)
        val mH = m.pow(horizonTicks.coerceAtLeast(1))
        val rad = Math.toRadians(targetHeadingYaw.toDouble())
        val uX = -sin(rad)
        val uZ = cos(rad)
        // Lateral velocity perpendicular to targetHeadingYaw
        val vLat = state.vx * uZ - state.vz * uX
        val retainedLat = vLat * mH
        val deltaV = FORWARD_ACCEL * (1.0 - mH) / (1.0 - m).coerceAtLeast(1e-4)
        val maxSin = sin(Math.toRadians(maxCounterSteerDeg.coerceIn(1f, 75f).toDouble()))
        val sinTheta = (retainedLat / deltaV.coerceAtLeast(1e-4)).coerceIn(-maxSin, maxSin)
        return Math.toDegrees(asin(sinTheta)).toFloat()
    }

    fun wrapDegrees(angle: Float): Float {
        var d = angle % 360.0f
        if (d >= 180.0f) d -= 360.0f
        if (d < -180.0f) d += 360.0f
        return d
    }
}
