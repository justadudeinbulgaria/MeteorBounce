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

import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Goal-less corridor scanner for **Racecar** mode on boat-racing minigame tracks.
 *
 * Iteratively steps forward along the contiguous ice/water track, fanning rays out across
 * `[-75°..+75°]` relative to the current segment heading to follow bends and S-curves without
 * requiring a Baritone coordinate goal.
 */
object TrackScanner {

    private val RAY_OFFSETS = floatArrayOf(0f, -15f, 15f, -30f, 30f, -45f, 45f, -65f, 65f, -80f, 80f, -90f, 90f)
    private val INITIAL_FALLBACK_OFFSETS = floatArrayOf(-110f, 110f, -145f, 145f, 180f)
    private const val STEP_LENGTH = 4.0
    private const val MAX_RAY_DIST = 24.0

    fun scanCorridor(
        x: Double,
        z: Double,
        headingYaw: Float,
        world: DriftWorld,
        maxRange: Int = 40,
        floorY: Int = 64
    ): List<PathPoint> {
        val points = ArrayList<PathPoint>()
        var curX = x
        var curZ = z
        var curYaw = headingYaw
        var forwardYaw = headingYaw
        val steps = (maxRange / STEP_LENGTH).toInt().coerceAtLeast(3)

        for (i in 0 until steps) {
            val next = bestRayStep(curX, curZ, curYaw, forwardYaw, world, allowFullTurn = i == 0) ?: break
            curX = next.first
            curZ = next.second
            curYaw = next.third
            if (i == 0) {
                forwardYaw = curYaw
            }
            points += PathPoint(floor(curX).toInt(), floorY, floor(curZ).toInt())
        }
        return points
    }

    private fun bestRayStep(
        fromX: Double,
        fromZ: Double,
        baseYaw: Float,
        forwardYaw: Float,
        world: DriftWorld,
        allowFullTurn: Boolean = false
    ): Triple<Double, Double, Float>? {
        var bestAngle = baseYaw
        var bestReach = 0.0
        for (offset in RAY_OFFSETS) {
            val candYaw = BoatModel.wrapDegrees(baseYaw + offset)
            if (!allowFullTurn && kotlin.math.abs(BoatModel.wrapDegrees(candYaw - forwardYaw)) > 105f) {
                continue
            }
            val reach = rayReach(fromX, fromZ, candYaw, world, maxDist = MAX_RAY_DIST)
            // Slight preference for continuing straight unless a turn opens up a significantly longer corridor
            val weighted = reach - kotlin.math.abs(offset) * 0.03
            if (reach >= STEP_LENGTH && weighted > bestReach) {
                bestReach = weighted
                bestAngle = candYaw
            }
        }
        if (bestReach <= 0.0 && allowFullTurn) {
            for (offset in INITIAL_FALLBACK_OFFSETS) {
                val candYaw = BoatModel.wrapDegrees(baseYaw + offset)
                val reach = rayReach(fromX, fromZ, candYaw, world, maxDist = MAX_RAY_DIST)
                val weighted = reach - kotlin.math.abs(offset) * 0.03
                if (reach >= STEP_LENGTH && weighted > bestReach) {
                    bestReach = weighted
                    bestAngle = candYaw
                }
            }
        }
        if (bestReach <= 0.0) return null
        val rad = Math.toRadians(bestAngle.toDouble())
        val nx = fromX - sin(rad) * STEP_LENGTH
        val nz = fromZ + cos(rad) * STEP_LENGTH
        return Triple(nx, nz, bestAngle)
    }

    private fun rayReach(
        fromX: Double,
        fromZ: Double,
        yaw: Float,
        world: DriftWorld,
        maxDist: Double
    ): Double {
        val rad = Math.toRadians(yaw.toDouble())
        val dx = -sin(rad)
        val dz = cos(rad)
        var d = 1.0
        while (d <= maxDist) {
            val tx = floor(fromX + dx * d).toInt()
            val tz = floor(fromZ + dz * d).toInt()
            if (!world.passable(tx, tz)) return d - 1.0
            d += 1.0
        }
        return maxDist
    }
}
