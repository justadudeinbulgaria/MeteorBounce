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

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongOpenHashSet
import kotlin.math.abs
import kotlin.math.max

/**
 * Prices keep-away blocks quickly: points bucketed in 8-block cells. Immutable, so the danger field
 * can use it from Baritone's search threads. Distance is Chebyshev (blocks in any axis).
 */
class HazardIndex(points: List<HazardPoint>) : HazardLookup {

    // Primitive keys: this runs for every move Baritone's search prices
    private val cells = Long2ObjectOpenHashMap<List<HazardPoint>>().apply {
        points.groupBy { cellKey(it.x shr 3, it.y shr 3, it.z shr 3) }.forEach { (key, list) -> put(key, list) }
    }

    /** Cells with a hazard within [NEAR_REACH] cells: anywhere else, nothing is close (one probe) */
    private val nearCells = LongOpenHashSet().apply {
        // Once per occupied cell, not per point (a lava lake is hundreds of points in a few cells)
        for (p in cells.values.map { it.first() }) {
            val cx = p.x shr 3
            val cy = p.y shr 3
            val cz = p.z shr 3
            for (dx in -NEAR_REACH..NEAR_REACH) for (dy in -NEAR_REACH..NEAR_REACH) for (dz in -NEAR_REACH..NEAR_REACH) {
                add(cellKey(cx + dx, cy + dy, cz + dz))
            }
        }
    }

    override fun keepAwayCost(x: Int, y: Int, z: Int, rules: KeepAwayRules): Double {
        val maxRadius = rules.maxRadius
        if (cells.isEmpty() || maxRadius <= 0) return 1.0
        val reach = (maxRadius shr 3) + 1
        if (reach <= NEAR_REACH && !nearCells.contains(cellKey(x shr 3, y shr 3, z shr 3))) return 1.0
        var best = 1.0
        val cx = x shr 3
        val cy = y shr 3
        val cz = z shr 3
        for (dx in -reach..reach) for (dy in -reach..reach) for (dz in -reach..reach) {
            val bucket = cells[cellKey(cx + dx, cy + dy, cz + dz)] ?: continue
            best = maxOf(best, highestIn(bucket, x, y, z, maxRadius, rules))
            // Nothing can cost more than the dearest rule
            if (best >= rules.maxCost) return best
        }
        return best
    }

    /** The highest cost a point of [bucket] puts on (x, y, z) */
    private fun highestIn(bucket: List<HazardPoint>, x: Int, y: Int, z: Int, maxRadius: Int, rules: KeepAwayRules): Double {
        var best = 1.0
        for (p in bucket) {
            val d = max(abs(p.x - x), max(abs(p.y - y), abs(p.z - z)))
            if (d <= maxRadius) best = maxOf(best, rules.costAt(p.block, d))
        }
        return best
    }

    private companion object {
        /** Covers keep-away radii up to 15 blocks */
        const val NEAR_REACH = 2

        fun cellKey(x: Int, y: Int, z: Int): Long =
            (x.toLong() and 0x1FFFFF) or ((y.toLong() and 0xFFFFF) shl 21) or ((z.toLong() and 0x1FFFFF) shl 41)
    }
}
