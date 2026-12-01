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

import kotlin.math.sqrt

/** Weighted alternative futures of one entity (native hypotheses, spec N4); weights sum to 1. */
internal class Ensemble(
    val trajectories: List<Trajectory>,
    val weights: FloatArray,
    /** `HypothesisKind` per trajectory (0 KEEP, 1 STOP, 2 STRAFE_REVERSE, 3 JUMP, 4 SPRINT_JUMP, 5 BACK). */
    val kinds: ByteArray,
) {
    init {
        require(trajectories.isNotEmpty() && trajectories.size == weights.size && weights.size == kinds.size)
    }

    val mostLikely: Trajectory
        get() = trajectories[weights.indices.maxBy { weights[it] }]

    /** Weighted RMS distance of the members' positions from their weighted mean at [t]. */
    fun spreadAt(t: Double): Double {
        val ps = trajectories.map { it.posAt(t) }
        var mx = 0.0; var my = 0.0; var mz = 0.0; var wSum = 0.0
        ps.forEachIndexed { i, p -> val w = weights[i].toDouble(); mx += p.x * w; my += p.y * w; mz += p.z * w; wSum += w }
        if (wSum <= 0.0) return 0.0
        mx /= wSum; my /= wSum; mz /= wSum
        var acc = 0.0
        ps.forEachIndexed { i, p ->
            val dx = p.x - mx; val dy = p.y - my; val dz = p.z - mz
            acc += weights[i] * (dx * dx + dy * dy + dz * dz)
        }
        return sqrt(acc / wSum)
    }

    companion object {
        /** Single-member ensemble for fallbacks (no hypotheses available). */
        fun single(t: Trajectory) = Ensemble(listOf(t), floatArrayOf(1f), byteArrayOf(0))
    }
}
