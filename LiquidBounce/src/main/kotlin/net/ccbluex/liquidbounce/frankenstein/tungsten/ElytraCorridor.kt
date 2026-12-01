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

import net.ccbluex.liquidbounce.frankenstein.elytra.V3

/** Corridor slicing for elytra MPPI */
internal object ElytraCorridor {

    /**
     * Up to [limit] route points starting at the first point of the leg nearest [pos], so a long route of short legs
     * does not pull MPPI back along the part already flown.
     */
    fun slice(points: List<V3>, pos: V3, limit: Int): FloatArray {
        val start = nearestLegStart(points, pos)
        val count = minOf(points.size - start, limit)
        val corridor = FloatArray(count * 3)
        for (i in 0 until count) {
            val pt = points[start + i]
            corridor[i * 3] = pt.x.toFloat()
            corridor[i * 3 + 1] = pt.y.toFloat()
            corridor[i * 3 + 2] = pt.z.toFloat()
        }
        return corridor
    }

    /** Same leg projection as `RouteAhead.nearestOnRoute`; the first of equally near legs wins */
    private fun nearestLegStart(points: List<V3>, pos: V3): Int {
        var best = 0
        var bestDistance = Double.MAX_VALUE
        for (i in 0 until points.lastIndex) {
            val a = points[i]
            val d = points[i + 1] - a
            val lengthSqr = d.lengthSqr()
            val rel = pos - a
            val t = if (lengthSqr == 0.0) 0.0 else ((rel.x * d.x + rel.y * d.y + rel.z * d.z) / lengthSqr).coerceIn(0.0, 1.0)
            val distance = (a + d * t - pos).lengthSqr()
            if (distance < bestDistance) {
                bestDistance = distance
                best = i
            }
        }
        return best
    }
}
