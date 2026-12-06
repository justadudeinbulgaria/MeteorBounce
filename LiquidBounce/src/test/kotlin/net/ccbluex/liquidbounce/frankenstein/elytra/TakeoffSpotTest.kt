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
import kotlin.test.assertTrue

class TakeoffSpotTest {

    @Test
    fun `a roof over the start is not a take-off spot, the spot is on the floor beside it`() {
        val world = SimWorld()
        world.fill(-10, 96, -10, 10, 96, 10)
        world.fill(-2, 99, -2, 2, 99, 2)
        val spot = TakeoffSpot.find(world, BlockPos(0, 97, 0), 32)!!
        assertEquals(97, spot.y)
        assertTrue(maxOf(kotlin.math.abs(spot.x), kotlin.math.abs(spot.z)) >= 3, "$spot")
    }

    @Test
    fun `headroom counts every block column the hitbox overlaps, so the edge of a roof is still under it`() {
        val world = SimWorld()
        world.fill(-2, 100, -2, 2, 100, 2)
        // Feet in column -3, but the hitbox (x -2.4 .. -1.8) reaches under the roof
        assertEquals(0, TakeoffSpot.headroom(world, -2.1, 98, 0.5))
        assertEquals(8, TakeoffSpot.headroom(world, -2.5, 98, 0.5))
    }

    @Test
    fun `TakeoffSpot rejects lava hazards and water and chooses dry safe ground`() {
        val world = SimWorld()
        // Ring 1..2 is lava/fire hazard, ring 3..4 is water, ring 5 is safe solid ground
        world.fill(x0 = -6, y0 = 63, z0 = -6, x1 = 6, y1 = 63, z1 = 6)
        world.fillWater(x0 = -4, y0 = 63, z0 = -4, x1 = 4, y1 = 63, z1 = 4)
        world.fillHazard(x0 = -2, y0 = 63, z0 = -2, x1 = 2, y1 = 63, z1 = 2)

        val spot = TakeoffSpot.find(world, BlockPos(0, 64, 0), 16)!!
        assertEquals(64, spot.y)
        assertTrue(maxOf(kotlin.math.abs(spot.x), kotlin.math.abs(spot.z)) >= 5, "Expected safe ground outside lava & water, got $spot")
    }
}
