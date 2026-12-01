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

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BoatPilotTest {

    @AfterEach
    fun tearDown() {
        BoatPilot.stop()
    }

    @Test
    fun `a paused game holds the boat machine`() {
        val span = BoatSpan(
            startIndex = 0,
            endIndex = 150,
            primarySurface = BoatSurface.WATER_SOURCE,
            waypoints = (0..150).map { PathPoint(it, 62, 0) },
            endsAtUphillOrCurrent = false
        )
        val inputs = BoatMachineInputs(
            posX = 0.5,
            posY = 62.0,
            posZ = 0.5,
            inBoat = true,
            currentBoatId = 7,
            hasBoatInInventory = false,
            creativeMode = false,
            activeSpan = span,
            nearbyBoats = emptyList(),
            targetBoatAlive = true,
            targetBoatPos = PathPoint(0, 62, 0),
            droppedBoatPos = null,
            stopRequested = false,
            paused = false,
            config = BoatConfig(enabled = true)
        )
        BoatPilot.tickForTest(inputs, isGamePaused = false)
        assertEquals(BoatPhase.RIDE, BoatPilot.phase)
        assertTrue(BoatPilot.active)

        val endInputs = inputs.copy(posX = 150.5)
        BoatPilot.tickForTest(endInputs, isGamePaused = true)
        assertEquals(BoatPhase.RIDE, BoatPilot.phase)
    }

    @Test
    fun `stop or world change clears boat pilot state and inputs`() {
        val span = BoatSpan(
            startIndex = 0,
            endIndex = 150,
            primarySurface = BoatSurface.WATER_SOURCE,
            waypoints = (0..150).map { PathPoint(it, 62, 0) },
            endsAtUphillOrCurrent = false
        )
        val inputs = BoatMachineInputs(
            posX = 10.5,
            posY = 62.0,
            posZ = 0.5,
            inBoat = true,
            currentBoatId = 7,
            hasBoatInInventory = false,
            creativeMode = false,
            activeSpan = span,
            nearbyBoats = emptyList(),
            targetBoatAlive = true,
            targetBoatPos = PathPoint(10, 62, 0),
            droppedBoatPos = null,
            stopRequested = false,
            paused = false,
            config = BoatConfig(enabled = true)
        )
        BoatPilot.tickForTest(inputs, isGamePaused = false)
        assertTrue(BoatPilot.active)
        assertEquals(BoatPhase.RIDE, BoatPilot.phase)

        BoatPilot.stop()
        assertFalse(BoatPilot.active)
        assertEquals(BoatPhase.IDLE, BoatPilot.phase)
        assertNull(BoatPilot.currentDriveInput)
    }

    @Test
    fun `solid ice block at boat hull level is treated as a wall obstacle rather than passable floor`() {
        assertTrue(
            BoatWorldView.isHullObstacle(hasHullCollision = true, isHullWater = false, hasHeadCollision = false),
            "Solid block (including ice) at hull height must be treated as a wall obstacle"
        )
        assertFalse(
            BoatWorldView.isHullObstacle(hasHullCollision = false, isHullWater = false, hasHeadCollision = false),
            "Air above ice floor is not a wall obstacle"
        )
    }

    @Test
    fun `exiting DISMOUNT clears forceDismount and updates desiredRotation for BREAK`() {
        val span = BoatSpan(
            startIndex = 0,
            endIndex = 150,
            primarySurface = BoatSurface.WATER_SOURCE,
            waypoints = (0..150).map { PathPoint(it, 62, 0) },
            endsAtUphillOrCurrent = false
        )
        val base = BoatMachineInputs(
            posX = 150.5,
            posY = 62.0,
            posZ = 0.5,
            inBoat = true,
            currentBoatId = 7,
            hasBoatInInventory = false,
            inventoryBoatCount = 0,
            creativeMode = false,
            activeSpan = span,
            nearbyBoats = emptyList(),
            targetBoatAlive = true,
            targetBoatPos = PathPoint(150, 62, 0),
            droppedBoatPos = null,
            stopRequested = false,
            paused = false,
            config = BoatConfig(enabled = true)
        )
        // Enter RIDE then reach span end -> DISMOUNT
        BoatPilot.tickForTest(base.copy(posX = 10.5), isGamePaused = false)
        BoatPilot.tickForTest(base, isGamePaused = false)
        assertEquals(BoatPhase.DISMOUNT, BoatPilot.phase)
        assertTrue(BoatPilot.isForceDismounting)

        // Dismounted -> enters BREAK, clears forceDismount, and sets a target rotation toward the boat
        BoatPilot.tickForTest(base.copy(inBoat = false), isGamePaused = false)
        assertEquals(BoatPhase.BREAK, BoatPilot.phase)
        assertFalse(BoatPilot.isForceDismounting)
        assertTrue(BoatPilot.desiredYaw != null)
    }
}
