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

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.FORBID
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Shape
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Zone

/** Zones as the native elytra search reads them: 9 doubles each, y counted from the dimension's lowest block */
object ZoneRecords {
    const val FIELDS = 9

    fun of(zones: List<Zone>, dimension: String, minY: Int): DoubleArray {
        val used = zones.filter { it.enabled && it.dimension == dimension }
        val out = DoubleArray(used.size * FIELDS)
        used.forEachIndexed { i, z ->
            val o = i * FIELDS
            out[o] = if (z.shape == Shape.SPHERE) 1.0 else 0.0
            out[o + 1] = z.minX.toDouble()
            out[o + 2] = (z.minY - minY).toDouble()
            out[o + 3] = z.minZ.toDouble()
            out[o + 4] = z.maxX.toDouble()
            out[o + 5] = (z.maxY - minY).toDouble()
            out[o + 6] = z.maxZ.toDouble()
            out[o + 7] = z.radius.toDouble()
            out[o + 8] = minOf(z.factor, FORBID)
        }
        return out
    }
}
