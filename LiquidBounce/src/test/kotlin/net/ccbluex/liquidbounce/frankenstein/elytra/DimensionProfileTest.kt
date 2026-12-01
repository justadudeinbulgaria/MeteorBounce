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

import dev.babbaj.pathfinder.NetherPathfinder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DimensionProfileTest {

    @Test
    fun `Overworld Nether and End profiles configure cruise altitude void floor and native dimension`() {
        val ow = DimensionProfiles.forDimension("minecraft:overworld", minY = -64, maxY = 320, startY = 72)
        assertEquals(NetherPathfinder.DIMENSION_OVERWORLD, ow.nativeDimension)
        assertEquals(140, ow.cruiseY)
        assertEquals(-60, ow.minSafeY)

        val highOw = DimensionProfiles.forDimension("minecraft:overworld", minY = -64, maxY = 320, startY = 180)
        assertEquals(212, highOw.cruiseY)

        val nether = DimensionProfiles.forDimension("minecraft:the_nether", minY = 0, maxY = 128, startY = 64)
        assertEquals(NetherPathfinder.DIMENSION_NETHER, nether.nativeDimension)
        assertEquals(96, nether.cruiseY)
        assertEquals(36, nether.lowYWorld)
        assertEquals(4.0, nether.lowFactor)

        val end = DimensionProfiles.forDimension("minecraft:the_end", minY = 0, maxY = 256, startY = 60)
        assertEquals(NetherPathfinder.DIMENSION_END, end.nativeDimension)
        assertTrue(end.cruiseY >= 96)
        assertEquals(24, end.minSafeY)
        assertEquals(8.0, end.lowFactor)
    }

    @Test
    fun `unloaded chunk ahead suppresses firework boost and holds shallow glide pitch`() {
        val state = FlightState(V3(0.0, 120.0, 0.0), V3(1.2, -0.05, 0.0), -90f, 10f, boostTicks = 0, fireworks = 16)
        assertNull(DimensionProfiles.chunkPaceCommand(state, goalYaw = -90f, aheadChunkLoaded = true))
        val paced = assertNotNull(DimensionProfiles.chunkPaceCommand(state, goalYaw = -90f, aheadChunkLoaded = false))
        assertFalse(paced.useFirework)
        assertEquals(-2.5f, paced.pitch)
    }

    @Test
    fun `resolveGoalY approaches target or surface altitude directly instead of climbing 60 blocks over flat ground`() {
        val owHigh = DimensionProfiles.forDimension("minecraft:overworld", minY = -64, maxY = 320, startY = 200)
        assertEquals(208, DimensionProfiles.resolveGoalY(owHigh, targetY = 200, surfaceY = 69, startY = 200, maxY = 320))

        val owSurface = DimensionProfiles.forDimension("minecraft:overworld", minY = -64, maxY = 320, startY = 69)
        assertEquals(77, DimensionProfiles.resolveGoalY(owSurface, targetY = null, surfaceY = 69, startY = 69, maxY = 320))
        // Unloaded destination chunk stays near start altitude + modest margin rather than forcing y=140
        assertEquals(81, DimensionProfiles.resolveGoalY(owSurface, targetY = null, surfaceY = null, startY = 69, maxY = 320))

        val end = DimensionProfiles.forDimension("minecraft:the_end", minY = 0, maxY = 256, startY = 60)
        // Clamps above End void floor (minSafeY=24 -> at least 32) even if surfaceY is 0 (void)
        assertEquals(32, DimensionProfiles.resolveGoalY(end, targetY = null, surfaceY = 0, startY = 60, maxY = 256))
    }
}
