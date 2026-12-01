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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BoatSpanScannerTest {

    @Test
    fun `water span of 150 blocks triggers a boat span while 149 blocks does not`() {
        val cfg = BoatConfig(waterTriggerBlocks = 150, iceTriggerBlocks = 75)
        val path149 = (0 until 149).map { PathPoint(it, 63, 0) } + PathPoint(149, 64, 0)
        val world149 = SurfaceQuery { x, _, _ ->
            if (x in 0 until 149) BoatSurface.WATER_SOURCE else BoatSurface.LAND
        }
        assertNull(BoatSpanScanner.findNextSpan(path149, 0, PathPoint(149, 64, 0), cfg, world149))

        val path150 = (0 until 150).map { PathPoint(it, 63, 0) } + PathPoint(150, 64, 0)
        val world150 = SurfaceQuery { x, _, _ ->
            if (x in 0 until 150) BoatSurface.WATER_SOURCE else BoatSurface.LAND
        }
        val span = BoatSpanScanner.findNextSpan(path150, 0, PathPoint(150, 64, 0), cfg, world150)
        assertNotNull(span)
        assertEquals(0, span!!.startIndex)
        assertEquals(149, span.endIndex)
        assertEquals(BoatSurface.WATER_SOURCE, span.primarySurface)
        assertFalse(span.endsAtUphillOrCurrent)
    }

    @Test
    fun `ice span of 75 blocks triggers a boat span while 74 blocks does not`() {
        val cfg = BoatConfig(waterTriggerBlocks = 150, iceTriggerBlocks = 75)
        val path74 = (0 until 74).map { PathPoint(it, 64, 0) } + PathPoint(74, 64, 0)
        val world74 = SurfaceQuery { x, _, _ ->
            if (x in 0 until 74) BoatSurface.ICE else BoatSurface.LAND
        }
        assertNull(BoatSpanScanner.findNextSpan(path74, 0, PathPoint(74, 64, 0), cfg, world74))

        val path75 = (0 until 75).map { PathPoint(it, 64, 0) } + PathPoint(75, 64, 0)
        val world75 = SurfaceQuery { x, _, _ ->
            if (x in 0 until 75) BoatSurface.BLUE_ICE else BoatSurface.LAND
        }
        val span = BoatSpanScanner.findNextSpan(path75, 0, PathPoint(75, 64, 0), cfg, world75)
        assertNotNull(span)
        assertEquals(0, span!!.startIndex)
        assertEquals(74, span.endIndex)
        assertEquals(BoatSurface.BLUE_ICE, span.primarySurface)
    }

    @Test
    fun `higher water or ice dropping to lower water or ice stays one unbroken span`() {
        val cfg = BoatConfig(waterTriggerBlocks = 150, iceTriggerBlocks = 75)
        // 80 blocks of water at y=70 dropping down to 80 blocks of water at y=63 (160 total)
        val path = (0 until 160).map { x ->
            PathPoint(x, if (x < 80) 70 else 63, 0)
        }
        val world = SurfaceQuery { x, _, _ ->
            if (x in 0 until 160) BoatSurface.WATER_SOURCE else BoatSurface.LAND
        }
        val span = BoatSpanScanner.findNextSpan(path, 0, PathPoint(160, 63, 0), cfg, world)
        assertNotNull(span)
        assertEquals(0, span!!.startIndex)
        assertEquals(159, span.endIndex)
        assertFalse(span.endsAtUphillOrCurrent)
    }

    @Test
    fun `going to higher water or ice or hitting a flowing current splits the span so the pilot walks past the current first`() {
        val cfg = BoatConfig(waterTriggerBlocks = 150, iceTriggerBlocks = 75)
        // 155 blocks of source water at y=63, then 5 blocks of flowing current climbing to y=65, then 160 blocks at y=65
        val path = (0 until 320).map { x ->
            val y = when {
                x < 155 -> 63
                x < 160 -> 64
                else -> 65
            }
            PathPoint(x, y, 0)
        }
        val world = SurfaceQuery { x, _, _ ->
            when {
                x in 0 until 155 -> BoatSurface.WATER_SOURCE
                x in 155 until 160 -> BoatSurface.WATER_FLOWING
                x in 160 until 320 -> BoatSurface.WATER_SOURCE
                else -> BoatSurface.LAND
            }
        }
        val first = BoatSpanScanner.findNextSpan(path, 0, PathPoint(320, 65, 0), cfg, world)
        assertNotNull(first)
        assertEquals(0, first!!.startIndex)
        assertEquals(154, first.endIndex)
        assertTrue(first.endsAtUphillOrCurrent)

        // After walking on foot past the flowing current to index 160, the upper source water forms the second span
        val second = BoatSpanScanner.findNextSpan(path, 160, PathPoint(320, 65, 0), cfg, world)
        assertNotNull(second)
        assertEquals(160, second!!.startIndex)
        assertEquals(319, second.endIndex)
        assertFalse(second.endsAtUphillOrCurrent)
    }

    @Test
    fun `when both ice and water are available the scanner sticks to ice unless water is lower and continues for at least 75 blocks toward the goal`() {
        val cfg = BoatConfig(waterTriggerBlocks = 150, iceTriggerBlocks = 75, lowerWaterSwitchBlocks = 75)
        val path = (0 until 100).map { PathPoint(it, 64, 0) }
        val goal = PathPoint(200, 64, 0)

        // Case 1: ice at z=0 (y=64) and water at z=1 at the SAME height (y=64) -> sticks to ice (z=0)
        // Note: in BoatWorldView, a water block at y-1 returns WATER_SOURCE for both surfaceAt(x, y, z) and surfaceAt(x, y-1, z)
        val sameHeightWorld = object : SurfaceQuery {
            override fun surfaceAt(x: Int, y: Int, z: Int): BoatSurface = when (z) {
                0 -> BoatSurface.ICE
                1 -> if (y == 64 || y == 63) BoatSurface.WATER_SOURCE else BoatSurface.LAND
                else -> BoatSurface.LAND
            }
            override fun lowerWaterRun(x: Int, y: Int, z: Int, goalX: Int, goalZ: Int, maxCheck: Int): Int = 80
        }
        val iceSpan = BoatSpanScanner.findNextSpan(path, 0, goal, cfg, sameHeightWorld)
        assertNotNull(iceSpan)
        assertTrue(iceSpan!!.waypoints.all { it.z == 0 })
        assertEquals(BoatSurface.ICE, iceSpan.primarySurface)

        // Case 2: water at z=1 is lower (y=63 < 64) and continues for 80 >= 75 blocks toward the goal -> switches to lower water
        val lowerWaterLongWorld = object : SurfaceQuery {
            override fun surfaceAt(x: Int, y: Int, z: Int): BoatSurface = when {
                z == 0 && y == 64 -> BoatSurface.ICE
                z == 1 && y == 63 -> BoatSurface.WATER_SOURCE
                else -> BoatSurface.LAND
            }
            override fun lowerWaterRun(x: Int, y: Int, z: Int, goalX: Int, goalZ: Int, maxCheck: Int): Int = 80
        }
        val switchedSpan = BoatSpanScanner.findNextSpan(path, 0, goal, cfg, lowerWaterLongWorld)
        assertNotNull(switchedSpan)
        assertTrue(switchedSpan!!.waypoints.any { it.z == 1 && it.y == 63 })
        assertEquals(BoatSurface.WATER_SOURCE, switchedSpan.primarySurface)

        // Case 3: realistic 84-block parallel lower-water channel (x in 0..83 at z=1, y=63) where remaining run drops below 75 after x=9
        val realisticLowerWaterWorld = object : SurfaceQuery {
            override fun surfaceAt(x: Int, y: Int, z: Int): BoatSurface = when {
                x in 0 until 84 && z == 0 && y == 64 -> BoatSurface.BLUE_ICE
                x in 0 until 84 && z == 1 && y == 63 -> BoatSurface.WATER_SOURCE
                else -> BoatSurface.LAND
            }
            override fun lowerWaterRun(x: Int, y: Int, z: Int, goalX: Int, goalZ: Int, maxCheck: Int): Int {
                val dx = (goalX - x).toDouble()
                val dz = (goalZ - z).toDouble()
                val dist = kotlin.math.hypot(dx, dz)
                val ux = if (dist > 1e-4) dx / dist else 1.0
                val uz = if (dist > 1e-4) dz / dist else 0.0
                var run = 0
                for (step in 0 until maxCheck) {
                    val bx = x + kotlin.math.round(ux * step).toInt()
                    val bz = z + kotlin.math.round(uz * step).toInt()
                    if (surfaceAt(bx, y, bz) == BoatSurface.WATER_SOURCE) run++ else break
                }
                return run
            }
        }
        val path84 = (0 until 84).map { PathPoint(it, 64, 0) }
        val realisticSpan = BoatSpanScanner.findNextSpan(path84, 0, PathPoint(88, 64, 0), cfg, realisticLowerWaterWorld)
        assertNotNull(realisticSpan)
        assertEquals(BoatSurface.WATER_SOURCE, realisticSpan!!.primarySurface)
        assertTrue(realisticSpan.waypoints.all { it.z == 1 && it.y == 63 })
    }

    @Test
    fun `canEngageSpanAtPlayer waits until player climbs uphill and exits flowing water current`() {
        // Still below the higher span (player at y=63, span starts at y=64) -> must keep walking on foot
        assertFalse(BoatSpanScanner.canEngageSpanAtPlayer(playerY = 63.0, playerSurface = BoatSurface.LAND, spanStartY = 64))
        // Reached y=64 but still standing in flowing water current -> must keep walking on foot until source water
        assertFalse(BoatSpanScanner.canEngageSpanAtPlayer(playerY = 64.0, playerSurface = BoatSurface.WATER_FLOWING, spanStartY = 64))
        // Reached y=64 on source water or ice -> ready to place/engage boat
        assertTrue(BoatSpanScanner.canEngageSpanAtPlayer(playerY = 64.0, playerSurface = BoatSurface.WATER_SOURCE, spanStartY = 64))
        assertTrue(BoatSpanScanner.canEngageSpanAtPlayer(playerY = 64.0, playerSurface = BoatSurface.BLUE_ICE, spanStartY = 64))
    }
}
