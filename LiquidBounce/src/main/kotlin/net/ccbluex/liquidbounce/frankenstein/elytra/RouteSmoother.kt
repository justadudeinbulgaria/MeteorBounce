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
package net.ccbluex.liquidbounce.frankenstein.elytra

/** Pulls a route tight: the fewest points such that each straight leg between them is clear */
object RouteSmoother {
    /** Legs are at most [maxLeg] long */
    fun smooth(points: List<V3>, maxLeg: Double = Double.MAX_VALUE, clear: (V3, V3) -> Boolean): List<V3> {
        if (points.size <= 2) return points
        val kept = arrayListOf(points.first())
        var from = 0
        while (from < points.lastIndex) {
            // Only points within one leg's length are candidates: scanning the whole rest of a long route from every
            // kept point would cost a check per pair of points
            var reach = from + 1
            while (reach < points.lastIndex && (points[reach + 1] - points[from]).length() <= maxLeg) reach++
            var next = from + 1
            for (j in reach downTo from + 2) {
                if (clear(points[from], points[j])) {
                    next = j
                    break
                }
            }
            kept += points[next]
            from = next
        }
        return kept
    }
}
