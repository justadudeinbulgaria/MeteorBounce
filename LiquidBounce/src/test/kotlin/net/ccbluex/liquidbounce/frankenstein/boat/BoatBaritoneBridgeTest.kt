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

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BoatBaritoneBridgeTest {

    @AfterEach
    fun tearDown() {
        BoatBaritoneBridge.clearOverrideState()
    }

    @Test
    fun `when boat pilot is inactive overridePathExecutorTick returns -1`() {
        BoatBaritoneBridge.setTestPilotState(active = false, playerX = 10.5, playerZ = 0.5)
        val path = (0..30).map { BlockPos(it, 62, 0) }
        val next = BoatBaritoneBridge.overridePathExecutorTick(path, currentPathPosition = 2)
        assertEquals(-1, next)
    }

    @Test
    fun `while boat pilot is riding along the path overridePathExecutorTick advances pathPosition to the closest forward path node`() {
        BoatBaritoneBridge.setTestPilotState(active = true, playerX = 18.4, playerZ = 0.2)
        val path = (0..30).map { BlockPos(it, 62, 0) }
        val next = BoatBaritoneBridge.overridePathExecutorTick(path, currentPathPosition = 3)
        assertEquals(18, next)
    }

    @Test
    fun `overridePathExecutorTick never regresses behind currentPathPosition`() {
        BoatBaritoneBridge.setTestPilotState(active = true, playerX = 4.2, playerZ = 0.5)
        val path = (0..30).map { BlockPos(it, 62, 0) }
        val next = BoatBaritoneBridge.overridePathExecutorTick(path, currentPathPosition = 12)
        assertEquals(12, next)
    }

    @Test
    fun `adjustStepCost applies BoatPathCost when cost context is active`() {
        val world = object : SurfaceQuery {
            override fun surfaceAt(x: Int, y: Int, z: Int): BoatSurface = BoatSurface.BLUE_ICE
            override fun lowerWaterRun(
                startX: Int,
                startY: Int,
                startZ: Int,
                goalX: Int,
                goalZ: Int,
                maxBlocks: Int
            ): Int = 0
        }
        BoatBaritoneBridge.setCostContext(
            BoatBaritoneBridge.CostContext(
                goalX = 200,
                goalZ = 0,
                config = BoatConfig(enabled = true, detourPercent = 25),
                boatAvailable = true,
                world = world
            )
        )
        val straight = BoatBaritoneBridge.adjustStepCost(
            prevX = 0, prevZ = 0, hasPrev = true,
            srcX = 1, srcY = 64, srcZ = 0,
            destX = 2, destY = 64, destZ = 0,
            baseCost = 1.0
        )
        val turn = BoatBaritoneBridge.adjustStepCost(
            prevX = 0, prevZ = 0, hasPrev = true,
            srcX = 1, srcY = 64, srcZ = 0,
            destX = 1, destY = 64, destZ = 1,
            baseCost = 1.0
        )
        assertTrue(turn > straight, "Expected ice turn cost ($turn) > straight cost ($straight)")
    }

    @Test
    fun `adjustStepCost catches world query exceptions and returns baseCost safely`() {
        val throwingWorld = SurfaceQuery { _, _, _ ->
            throw IllegalStateException("chunk unloaded concurrently")
        }
        BoatBaritoneBridge.setCostContext(
            BoatBaritoneBridge.CostContext(
                goalX = 200,
                goalZ = 0,
                config = BoatConfig(enabled = true),
                boatAvailable = true,
                world = throwingWorld
            )
        )
        val cost = BoatBaritoneBridge.adjustStepCost(0, 0, true, 1, 64, 0, 2, 64, 0, baseCost = 4.5)
        assertEquals(4.5, cost, 1e-6)
    }

    @Test
    fun `isPilotControllingInput reflects active runtime state`() {
        assertFalse(BoatBaritoneBridge.isPilotControllingInput())
        BoatBaritoneBridge.setTestPilotState(active = true, playerX = 0.0, playerZ = 0.0)
        assertTrue(BoatBaritoneBridge.isPilotControllingInput())
        BoatBaritoneBridge.setTestPilotState(active = false, playerX = 0.0, playerZ = 0.0)
        assertFalse(BoatBaritoneBridge.isPilotControllingInput())
    }
}
