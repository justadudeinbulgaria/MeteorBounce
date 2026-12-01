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

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ScanRings
import net.minecraft.core.BlockPos

/** What a block means for landing on it */
enum class Ground { AIR, SAFE, HAZARD }

fun interface GroundView {
    fun at(x: Int, y: Int, z: Int): Ground
}

/**
 * Where to land near a goal: the first block from the sky down in a column must be safe ground
 * (not lava, magma, fire or another hazard) with two blocks of air above it and open, safe ground all
 * round it, outside zones; columns are tried ring by ring around the goal, the nearest first.
 */
object LandingSearch {

    /** The air block to land in, or null when no column within [radius] works */
    @Suppress("LongParameterList")
    fun find(goalX: Int, goalZ: Int, fromY: Int, minY: Int, view: GroundView, blocked: (Int, Int, Int) -> Boolean,
             radius: Int = 16): BlockPos? {
        for (ring in 0..radius) {
            val spots = ArrayList<BlockPos>()
            ScanRings.ring(ring, radius) { dx, dz ->
                landingIn(goalX + dx, goalZ + dz, fromY, minY, view, blocked)?.let(spots::add)
            }
            spots.minByOrNull { (it.x - goalX) * (it.x - goalX) + (it.z - goalZ) * (it.z - goalZ) }?.let { return it }
        }
        return null
    }

    @Suppress("LongParameterList")
    private fun landingIn(x: Int, z: Int, fromY: Int, minY: Int, view: GroundView, blocked: (Int, Int, Int) -> Boolean): BlockPos? {
        var y = fromY
        while (y >= minY && view.at(x, y, z) == Ground.AIR) y--
        if (y < minY || view.at(x, y, z) != Ground.SAFE) return null
        if (view.at(x, y + 1, z) != Ground.AIR || view.at(x, y + 2, z) != Ground.AIR || blocked(x, y + 1, z)) return null
        if (!openAround(x, y, z, fromY, view)) return null
        return BlockPos(x, y + 1, z)
    }

    /**
     * A landing comes down within a block of the spot and slides a little: every column beside it, looked down from
     * [fromY], first meets safe ground at most a block above the spot's ground and [NEIGHBOUR_DEPTH] below it — no
     * wall, rim or overhang to come down on, no drop (the top of a one-block column is not a landing), no lava or fire
     */
    @Suppress("LongParameterList")
    private fun openAround(x: Int, y: Int, z: Int, fromY: Int, view: GroundView): Boolean = NEIGHBOURS.all { (dx, dz) ->
        // From at least two blocks above the spot's ground: searched from low down (level with the spot), a wall's
        // block at the search height would pass for its top
        var top = maxOf(fromY, y + NEIGHBOUR_RISE + 1)
        while (top >= y - NEIGHBOUR_DEPTH && view.at(x + dx, top, z + dz) == Ground.AIR) top--
        top in y - NEIGHBOUR_DEPTH..y + NEIGHBOUR_RISE && view.at(x + dx, top, z + dz) == Ground.SAFE
    }

    private val NEIGHBOURS = listOf(-1 to -1, -1 to 0, -1 to 1, 0 to -1, 0 to 1, 1 to -1, 1 to 0, 1 to 1)

    private const val NEIGHBOUR_DEPTH = 2
    private const val NEIGHBOUR_RISE = 1
}
