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

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LandingSearchTest {

    /** A floor of [ground] at y 64 everywhere, with exceptions */
    private class Terrain(private val floor: Ground = Ground.SAFE) : GroundView {
        val blocks = HashMap<Triple<Int, Int, Int>, Ground>()
        override fun at(x: Int, y: Int, z: Int): Ground = blocks[Triple(x, y, z)] ?: if (y == 64) floor else Ground.AIR
    }

    private val open = { _: Int, _: Int, _: Int -> false }

    @Test
    fun `a flat floor lands at the goal column`() {
        assertEquals(BlockPos(10, 65, 20), LandingSearch.find(10, 20, 100, 0, Terrain(), open))
    }

    @Test
    fun `lava at the goal lands on the nearest safe block`() {
        val t = Terrain()
        for (x in 8..12) for (z in 18..22) t.blocks[Triple(x, 64, z)] = Ground.HAZARD
        val spot = LandingSearch.find(10, 20, 100, 0, t, open)!!
        assertEquals(65, spot.y)
        // One block of safe ground between the spot and the lava: a landing slides a little
        assertEquals(4, maxOf(kotlin.math.abs(spot.x - 10), kotlin.math.abs(spot.z - 20)))
    }

    @Test
    fun `magma is never a landing`() {
        assertNull(LandingSearch.find(0, 0, 100, 0, Terrain(Ground.HAZARD), open))
    }

    @Test
    fun `a zone excludes a spot`() {
        val spot = LandingSearch.find(0, 0, 100, 0, Terrain(), blocked = { x, _, z -> x in -2..2 && z in -2..2 })!!
        assertEquals(3, maxOf(kotlin.math.abs(spot.x), kotlin.math.abs(spot.z)))
    }

    @Test
    fun `one block of air is not enough`() {
        val t = Terrain()
        t.blocks[Triple(0, 66, 0)] = Ground.SAFE
        val spot = LandingSearch.find(0, 0, 65, 0, t, open)!!
        assertEquals(false, spot.x == 0 && spot.z == 0)
    }

    @Test
    fun `a goal on a one-block rock column lands on the floor beside it, not on its top`() {
        // The column's top has a drop on every side (a landing that slides half a block falls 36 blocks), and right
        // beside it the column is a wall to come down on
        val t = Terrain()
        for (y in 65..100) t.blocks[Triple(0, y, 0)] = Ground.SAFE
        val spot = LandingSearch.find(0, 0, 100, 0, t, open)!!
        assertEquals(65, spot.y, "$spot")
        assertEquals(2, maxOf(kotlin.math.abs(spot.x), kotlin.math.abs(spot.z)), "$spot")
    }

    @Test
    fun `a spot at the foot of a wall is passed over for one with open ground all round`() {
        // A wall 6 high east of x 0: coming down beside it can end on its top instead of on the spot
        val t = Terrain()
        for (x in 1..20) for (y in 65..70) for (z in -20..20) t.blocks[Triple(x, y, z)] = Ground.SAFE
        val spot = LandingSearch.find(0, 0, 100, 0, t, open)!!
        assertEquals(true, spot.x <= -1 && spot.y == 65, "$spot")
    }

    @Test
    fun `searched from the wall's own height a spot at the foot of a wall is still passed over`() {
        // Looking again from low down (slid off a tree top, level with the canopy beside it): the wall's block at the
        // search height is not its top
        val t = Terrain()
        for (x in 1..20) for (y in 65..70) for (z in -20..20) t.blocks[Triple(x, y, z)] = Ground.SAFE
        for (fromY in 65..66) {
            val spot = LandingSearch.find(0, 0, fromY, 0, t, open)!!
            assertEquals(true, spot.x <= -1 && spot.y == 65, "from y $fromY: $spot")
        }
    }

    @Test
    fun `searched from low down ground a block higher beside the spot is still fine`() {
        val t = Terrain()
        for (z in -20..20) t.blocks[Triple(1, 65, z)] = Ground.SAFE
        assertEquals(BlockPos(0, 65, 0), LandingSearch.find(0, 0, 65, 0, t, open))
    }

    @Test
    fun `a spot at the edge of a drop is passed over for one with ground all round`() {
        // A cliff: no floor west of x 0, so the goal column's west side drops away
        val t = Terrain()
        for (x in -20..-1) for (z in -20..20) t.blocks[Triple(x, 64, z)] = Ground.AIR
        val spot = LandingSearch.find(0, 0, 100, 0, t, open)!!
        assertEquals(true, spot.x >= 1, "$spot")
    }

    @Test
    fun `a spot right next to lava is passed over for one with safe ground around`() {
        val t = Terrain()
        // A safe block at the goal, ringed by lava; safe ground resumes 3 blocks out
        for (x in -2..2) for (z in -2..2) if (x != 0 || z != 0) t.blocks[Triple(x, 64, z)] = Ground.HAZARD
        val spot = LandingSearch.find(0, 0, 100, 0, t, open)!!
        assertEquals(true, maxOf(kotlin.math.abs(spot.x), kotlin.math.abs(spot.z)) >= 4, "$spot")
    }

    @Test
    fun `nothing safe within the radius gives null`() {
        assertNull(LandingSearch.find(0, 0, 100, 0, Terrain(Ground.AIR), open))
    }
}
