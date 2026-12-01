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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.floor

/**
 * Immutable per-tick rollout (struct of arrays). Index 0 is the start state; its position is kept in double
 * ([startX]/[startY]/[startZ]) while ticks 1..[ticks] are the simulator's float output.
 */
@Suppress("LongParameterList")
internal class Trajectory private constructor(
    val source: TrajectorySource,
    val fallbackReason: String?,
    val startX: Double,
    val startY: Double,
    val startZ: Double,
    private val xs: FloatArray,
    private val ys: FloatArray,
    private val zs: FloatArray,
    private val vxs: FloatArray,
    private val vys: FloatArray,
    private val vzs: FloatArray,
    private val falls: FloatArray,
    private val eyes: FloatArray,
    private val flagArr: IntArray,
    private val hazards: IntArray,
) {
    /** Simulated ticks after the start (array length - 1). */
    val ticks: Int get() = xs.size - 1

    /** Position at integer tick [i]. */
    fun pos(i: Int): Vec3 = posAt(i.toDouble())
    fun velocity(i: Int): Vec3 = Vec3(vxs[i].toDouble(), vys[i].toDouble(), vzs[i].toDouble())
    fun fallDistance(i: Int): Float = falls[i]
    fun eyeHeight(i: Int): Float = eyes[i]
    fun flags(i: Int): Int = flagArr[i]
    fun hazardBits(i: Int): Int = hazards[i]

    /** Position at fractional tick [t] (clamped to 0..[ticks], linear between ticks). */
    fun posAt(t: Double): Vec3 {
        val (i, f) = split(t, ticks)
        val x = coord(xs, startX, i)
        val y = coord(ys, startY, i)
        val z = coord(zs, startZ, i)
        if (f == 0.0) return Vec3(x, y, z)
        return Vec3(lerp(x, coord(xs, startX, i + 1), f), lerp(y, coord(ys, startY, i + 1), f),
            lerp(z, coord(zs, startZ, i + 1), f))
    }

    fun eyeAt(t: Double): Vec3 {
        val (i, f) = split(t, ticks)
        val eye = if (f == 0.0) eyes[i].toDouble() else lerp(eyes[i].toDouble(), eyes[i + 1].toDouble(), f)
        return posAt(t).add(0.0, eye, 0.0)
    }

    /** Player hitbox at [t], height from the eye height (standing / crouching / swimming-gliding / sleeping). */
    fun boxAt(t: Double, inflate: Double = 0.0): AABB {
        val p = posAt(t)
        val (i, _) = split(t, ticks)
        val h = boxHeightForEye(eyes[i])
        return AABB(p.x - HALF_WIDTH, p.y, p.z - HALF_WIDTH, p.x + HALF_WIDTH, p.y + h, p.z + HALF_WIDTH).inflate(inflate)
    }

    /** First tick at or after [from] whose flags intersect [mask]; -1 when none. */
    fun firstTick(mask: Int, from: Int = 1): Int {
        for (i in from.coerceAtLeast(0)..ticks) if (flagArr[i] and mask != 0) return i
        return -1
    }

    /** This trajectory one epoch later: index 1 becomes the start. */
    fun shifted(): Trajectory {
        if (ticks < 1) return this
        fun FloatArray.tail() = copyOfRange(1, size)
        fun IntArray.tail() = copyOfRange(1, size)
        return Trajectory(
            TrajectorySource.STALE_SHIFTED, fallbackReason ?: "stale-shifted",
            xs[1].toDouble(), ys[1].toDouble(), zs[1].toDouble(),
            xs.tail(), ys.tail(), zs.tail(), vxs.tail(), vys.tail(), vzs.tail(), falls.tail(), eyes.tail(),
            flagArr.tail(), hazards.tail(),
        )
    }

    companion object {
        /** Index 0 is the double start; later ticks are the simulator's float output. */
        private fun coord(arr: FloatArray, start: Double, i: Int): Double = if (i == 0) start else arr[i].toDouble()

        private fun split(t: Double, ticks: Int): Pair<Int, Double> {
            val c = t.coerceIn(0.0, ticks.toDouble())
            val i = floor(c).toInt().coerceAtMost(ticks)
            return if (i >= ticks) ticks to 0.0 else i to (c - i)
        }

        const val HALF_WIDTH = 0.3
        private const val STANDING_EYE = 1.5f
        private const val CROUCH_EYE = 1.2f
        private const val LOW_EYE = 0.35f

        private fun lerp(a: Double, b: Double, f: Double) = a + (b - a) * f

        fun boxHeightForEye(eye: Float): Double = when {
            eye >= STANDING_EYE -> 1.8
            eye >= CROUCH_EYE -> 1.5
            eye >= LOW_EYE -> 0.6
            else -> 0.2
        }

        /** Arrays include index 0 (start); missing optional arrays are zero (eye height defaults to standing). */
        @Suppress("LongParameterList")
        fun of(
            source: TrajectorySource,
            startX: Double, startY: Double, startZ: Double,
            xs: FloatArray, ys: FloatArray, zs: FloatArray,
            vxs: FloatArray = FloatArray(xs.size), vys: FloatArray = FloatArray(xs.size),
            vzs: FloatArray = FloatArray(xs.size), falls: FloatArray = FloatArray(xs.size),
            eyeHeights: FloatArray = FloatArray(xs.size) { STANDING_EYE_HEIGHT },
            flags: IntArray = IntArray(xs.size), hazards: IntArray = IntArray(xs.size),
            fallbackReason: String? = null,
        ): Trajectory {
            val n = xs.size
            require(n >= 1 && listOf(ys.size, zs.size, vxs.size, vys.size, vzs.size, falls.size, eyeHeights.size,
                flags.size, hazards.size).all { it == n }) { "trajectory arrays must share one length >= 1" }
            return Trajectory(source, fallbackReason, startX, startY, startZ, xs, ys, zs, vxs, vys, vzs, falls,
                eyeHeights, flags, hazards)
        }

        const val STANDING_EYE_HEIGHT = 1.62f

        /** Fallback: the live position held for [ticks] ticks. */
        fun constant(x: Double, y: Double, z: Double, ticks: Int, reason: String): Trajectory {
            val n = ticks.coerceAtLeast(0) + 1
            return of(
                TrajectorySource.CONSTANT, x, y, z,
                FloatArray(n) { x.toFloat() }, FloatArray(n) { y.toFloat() }, FloatArray(n) { z.toFloat() },
                fallbackReason = reason,
            )
        }
    }
}
