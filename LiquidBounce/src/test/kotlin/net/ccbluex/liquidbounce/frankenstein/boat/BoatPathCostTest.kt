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

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BoatPathCostTest {

    @Test
    fun `detourPercent weights water so an on-foot detour within X percent is cheaper than entering water`() {
        val cfg = BoatConfig(detourPercent = 25)
        val world = SurfaceQuery { x, _, _ ->
            if (x == 1) BoatSurface.WATER_SOURCE else BoatSurface.LAND
        }
        val landStep = BoatPathCost.stepMultiplier(
            prevX = -1, prevZ = 0, hasPrev = true,
            srcX = 0, srcY = 64, srcZ = 0,
            destX = 0, destY = 64, destZ = 1,
            goalX = 100, goalZ = 0,
            config = cfg, boatAvailable = true, world = world
        )
        val waterEntryStep = BoatPathCost.stepMultiplier(
            prevX = -1, prevZ = 0, hasPrev = true,
            srcX = 0, srcY = 64, srcZ = 0,
            destX = 1, destY = 64, destZ = 0,
            goalX = 100, goalZ = 0,
            config = cfg, boatAvailable = true, world = world
        )
        // A 20% longer land route (1.20 * landStep) must be cheaper than waterEntryStep when detourPercent = 25%
        assertTrue(1.20 * landStep < waterEntryStep, "expected 1.20 * $landStep < $waterEntryStep")
        // A 40% longer land route (1.40 * landStep) is more expensive than waterEntryStep
        assertTrue(1.40 * landStep > waterEntryStep, "expected 1.40 * $landStep > $waterEntryStep")
    }

    @Test
    fun `ice turn penalty makes a straight ice path cheaper than a zig-zag ice path of equal length`() {
        val cfg = BoatConfig()
        val world = SurfaceQuery { _, _, _ -> BoatSurface.ICE }
        val straightCost = BoatPathCost.stepMultiplier(
            prevX = 0, prevZ = 0, hasPrev = true,
            srcX = 1, srcY = 64, srcZ = 0,
            destX = 2, destY = 64, destZ = 0,
            goalX = 100, goalZ = 0,
            config = cfg, boatAvailable = true, world = world
        )
        val turnCost = BoatPathCost.stepMultiplier(
            prevX = 0, prevZ = 0, hasPrev = true,
            srcX = 1, srcY = 64, srcZ = 0,
            destX = 1, destY = 64, destZ = 1,
            goalX = 100, goalZ = 0,
            config = cfg, boatAvailable = true, world = world
        )
        assertTrue(straightCost < turnCost, "expected straight ($straightCost) < turn ($turnCost)")
    }

    @Test
    fun `uphill or flowing water step costs more than flat or downhill water step`() {
        val cfg = BoatConfig()
        val world = SurfaceQuery { x, _, _ ->
            if (x == 3) BoatSurface.WATER_FLOWING else BoatSurface.WATER_SOURCE
        }
        val downhill = BoatPathCost.stepMultiplier(
            0, 0, true, 1, 65, 0, 2, 64, 0, 100, 0, cfg, true, world
        )
        val uphill = BoatPathCost.stepMultiplier(
            0, 0, true, 1, 64, 0, 2, 65, 0, 100, 0, cfg, true, world
        )
        val flowing = BoatPathCost.stepMultiplier(
            1, 0, true, 2, 64, 0, 3, 64, 0, 100, 0, cfg, true, world
        )
        assertTrue(downhill < uphill, "downhill ($downhill) should be cheaper than uphill ($uphill)")
        assertTrue(downhill < flowing, "downhill ($downhill) should be cheaper than flowing ($flowing)")
    }

    @Test
    fun `straight ice step is cheaper than walking on land even when detourPercent is 50`() {
        val cfg = BoatConfig(detourPercent = 50)
        val world = SurfaceQuery { x, _, _ ->
            if (x >= 1) BoatSurface.BLUE_ICE else BoatSurface.LAND
        }
        val landStep = BoatPathCost.stepMultiplier(
            0, 0, true, 0, 64, 0, 0, 64, 1, 100, 0, cfg, true, world
        )
        val iceStep = BoatPathCost.stepMultiplier(
            0, 0, true, 1, 64, 0, 2, 64, 0, 100, 0, cfg, true, world
        )
        assertTrue(iceStep < landStep, "expected straight ice ($iceStep) < land ($landStep)")
    }
}
