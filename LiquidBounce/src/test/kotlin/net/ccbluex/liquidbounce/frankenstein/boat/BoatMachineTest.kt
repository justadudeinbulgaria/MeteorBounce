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
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BoatMachineTest {

    private fun testSpan(endX: Int = 160, endsAtUphill: Boolean = false): BoatSpan = BoatSpan(
        startIndex = 0,
        endIndex = endX,
        waypoints = (0..endX).map { PathPoint(it, 63, 0) },
        primarySurface = BoatSurface.WATER_SOURCE,
        endsAtUphillOrCurrent = endsAtUphill
    )

    private fun baseInputs(
        posX: Double = 0.0,
        posZ: Double = 0.0,
        inBoat: Boolean = false,
        currentBoatId: Int? = null,
        hasBoatInInventory: Boolean = true,
        inventoryBoatCount: Int = if (hasBoatInInventory) 1 else 0,
        creativeMode: Boolean = false,
        activeSpan: BoatSpan? = testSpan(),
        nearbyBoats: List<BoatCandidate> = emptyList(),
        targetBoatAlive: Boolean = false,
        targetBoatPos: PathPoint? = null,
        droppedBoatPos: PathPoint? = null,
        stopRequested: Boolean = false,
        paused: Boolean = false,
        config: BoatConfig = BoatConfig()
    ): BoatMachineInputs = BoatMachineInputs(
        posX = posX,
        posY = 63.0,
        posZ = posZ,
        inBoat = inBoat,
        currentBoatId = currentBoatId,
        hasBoatInInventory = hasBoatInInventory,
        inventoryBoatCount = inventoryBoatCount,
        creativeMode = creativeMode,
        activeSpan = activeSpan,
        nearbyBoats = nearbyBoats,
        targetBoatAlive = targetBoatAlive,
        targetBoatPos = targetBoatPos,
        droppedBoatPos = droppedBoatPos,
        stopRequested = stopRequested,
        paused = paused,
        config = config
    )

    @Test
    fun `an unoccupied boat within 50 blocks is stolen instead of placing from inventory`() {
        val machine = BoatMachine()
        val stolenBoat = BoatCandidate(id = 42, x = 25.0, y = 63.0, z = 0.0, occupied = false)
        // Step 1: starts STEAL_WALK toward boat 42
        val s1 = machine.step(baseInputs(posX = 0.0, nearbyBoats = listOf(stolenBoat)))
        assertEquals(BoatPhase.STEAL_WALK, s1.phase)
        assertEquals(42, s1.targetBoatId)
        assertEquals(PathPoint(25, 63, 0), s1.walkTarget)

        // Step 2: once within 3 blocks of boat 42, transitions to MOUNT
        val s2 = machine.step(baseInputs(posX = 23.5, nearbyBoats = listOf(stolenBoat), targetBoatAlive = true))
        assertEquals(BoatPhase.MOUNT, s2.phase)
        assertEquals(42, s2.targetBoatId)

        // Step 3: once mounted (inBoat = true), transitions to RIDE
        val s3 = machine.step(baseInputs(posX = 25.0, inBoat = true, currentBoatId = 42, targetBoatAlive = true))
        assertEquals(BoatPhase.RIDE, s3.phase)
        assertFalse(s3.yieldToBaritoneWalk)
    }

    @Test
    fun `an occupied boat within 50 blocks is passed over for an empty one or inventory boat`() {
        val machine = BoatMachine()
        val occupiedBoat = BoatCandidate(id = 10, x = 8.0, y = 63.0, z = 0.0, occupied = true)
        val s1 = machine.step(baseInputs(posX = 0.0, nearbyBoats = listOf(occupiedBoat), hasBoatInInventory = true))
        assertEquals(BoatPhase.PLACE, s1.phase)
        assertNull(s1.targetBoatId)
    }

    @Test
    fun `without a nearby boat the machine places from inventory and mounts`() {
        val machine = BoatMachine()
        val s1 = machine.step(baseInputs(posX = 0.0, nearbyBoats = emptyList(), hasBoatInInventory = true))
        assertEquals(BoatPhase.PLACE, s1.phase)

        // Newly placed boat appears within reach
        val placed = BoatCandidate(id = 77, x = 1.5, y = 63.0, z = 0.0, occupied = false)
        val s2 = machine.step(baseInputs(posX = 0.0, nearbyBoats = listOf(placed), hasBoatInInventory = false))
        assertEquals(BoatPhase.MOUNT, s2.phase)
        assertEquals(77, s2.targetBoatId)

        val s3 = machine.step(baseInputs(posX = 1.5, inBoat = true, currentBoatId = 77, targetBoatAlive = true))
        assertEquals(BoatPhase.RIDE, s3.phase)
    }

    @Test
    fun `at the end of a span the machine dismounts breaks the boat collects the drop and returns to IDLE`() {
        val machine = BoatMachine()
        val boat = BoatCandidate(id = 99, x = 1.0, y = 63.0, z = 0.0, occupied = false)
        machine.step(baseInputs(posX = 1.0, nearbyBoats = listOf(boat)))
        machine.step(baseInputs(posX = 1.0, inBoat = true, currentBoatId = 99, targetBoatAlive = true))
        assertEquals(BoatPhase.RIDE, machine.phase)

        // Arrive at end of span (x = 159.5 near 160)
        val dismountStep = machine.step(
            baseInputs(
                posX = 159.5,
                inBoat = true,
                currentBoatId = 99,
                targetBoatAlive = true,
                targetBoatPos = PathPoint(159, 63, 0)
            )
        )
        assertEquals(BoatPhase.DISMOUNT, dismountStep.phase)
        assertTrue(dismountStep.dismount)

        // Now out of boat, boat entity still alive -> BREAK
        val breakStep = machine.step(
            baseInputs(
                posX = 159.5,
                inBoat = false,
                hasBoatInInventory = false,
                targetBoatAlive = true,
                targetBoatPos = PathPoint(159, 63, 0)
            )
        )
        assertEquals(BoatPhase.BREAK, breakStep.phase)
        assertEquals(99, breakStep.attackBoatId)

        // Boat entity broken (targetBoatAlive = false), item drop at (159, 63, 0) -> COLLECT
        val collectStep = machine.step(
            baseInputs(
                posX = 157.0,
                inBoat = false,
                hasBoatInInventory = false,
                targetBoatAlive = false,
                droppedBoatPos = PathPoint(159, 63, 0)
            )
        )
        assertEquals(BoatPhase.COLLECT, collectStep.phase)
        assertEquals(PathPoint(159, 63, 0), collectStep.walkTarget)

        // Boat picked up into inventory (hasBoatInInventory = true, droppedBoatPos = null) -> IDLE
        val idleStep = machine.step(
            baseInputs(
                posX = 159.0,
                inBoat = false,
                hasBoatInInventory = true,
                activeSpan = null,
                targetBoatAlive = false,
                droppedBoatPos = null
            )
        )
        assertEquals(BoatPhase.IDLE, idleStep.phase)
        assertTrue(idleStep.yieldToBaritoneWalk)
    }

    @Test
    fun `at an uphill current boundary the machine breaks and collects the boat then yields to Baritone foot walk`() {
        val machine = BoatMachine()
        val span = testSpan(endX = 154, endsAtUphill = true)
        val boat = BoatCandidate(id = 55, x = 1.0, y = 63.0, z = 0.0, occupied = false)
        machine.step(baseInputs(posX = 1.0, nearbyBoats = listOf(boat), activeSpan = span))
        machine.step(baseInputs(posX = 1.0, inBoat = true, currentBoatId = 55, targetBoatAlive = true, activeSpan = span))
        assertEquals(BoatPhase.RIDE, machine.phase)

        // Reach the uphill/current boundary at x = 153.5
        val s1 = machine.step(
            baseInputs(
                posX = 153.5,
                inBoat = true,
                currentBoatId = 55,
                targetBoatAlive = true,
                targetBoatPos = PathPoint(153, 63, 0),
                activeSpan = span
            )
        )
        assertEquals(BoatPhase.DISMOUNT, s1.phase)
    }

    @Test
    fun `in creative mode breaking a boat skips waiting for a drop`() {
        val machine = BoatMachine()
        val boat = BoatCandidate(id = 7, x = 1.0, y = 63.0, z = 0.0, occupied = false)
        machine.step(baseInputs(posX = 1.0, nearbyBoats = listOf(boat), creativeMode = true))
        machine.step(baseInputs(posX = 1.0, inBoat = true, currentBoatId = 7, targetBoatAlive = true, creativeMode = true))
        machine.step(baseInputs(posX = 159.5, inBoat = true, currentBoatId = 7, targetBoatAlive = true, creativeMode = true))
        val b1 = machine.step(baseInputs(posX = 159.5, inBoat = false, targetBoatAlive = true, creativeMode = true))
        assertEquals(BoatPhase.BREAK, b1.phase)

        // Once broken in creative mode, goes straight to IDLE without COLLECT
        val afterBreak = machine.step(
            baseInputs(posX = 159.5, inBoat = false, targetBoatAlive = false, activeSpan = null, creativeMode = true)
        )
        assertEquals(BoatPhase.IDLE, afterBreak.phase)
    }

    @Test
    fun `racecar mode remounts when dismounted and never breaks the boat`() {
        val machine = BoatMachine()
        val raceCfg = BoatConfig(racecarMode = true)
        val boat = BoatCandidate(id = 88, x = 1.5, y = 63.0, z = 0.0, occupied = false)

        // Even with activeSpan = null (goal-less minigame), Racecar mode mounts nearby boat and rides
        val s1 = machine.step(baseInputs(posX = 0.0, nearbyBoats = listOf(boat), activeSpan = null, config = raceCfg))
        assertEquals(BoatPhase.MOUNT, s1.phase)
        assertEquals(88, s1.targetBoatId)

        val s2 = machine.step(
            baseInputs(posX = 1.5, inBoat = true, currentBoatId = 88, activeSpan = null, config = raceCfg)
        )
        assertEquals(BoatPhase.RIDE, s2.phase)
        assertFalse(s2.dismount)
        assertNull(s2.attackBoatId)

        // Knocked out of boat during race -> immediately MOUNT again, never BREAK
        val s3 = machine.step(
            baseInputs(posX = 1.5, inBoat = false, nearbyBoats = listOf(boat), activeSpan = null, config = raceCfg)
        )
        assertEquals(BoatPhase.MOUNT, s3.phase)
        assertNull(s3.attackBoatId)
    }

    @Test
    fun `carrying a backup boat in survival still collects the broken boat drop before returning to IDLE`() {
        val machine = BoatMachine()
        val boat = BoatCandidate(id = 42, x = 1.0, y = 63.0, z = 0.0, occupied = false)
        machine.step(baseInputs(posX = 1.0, nearbyBoats = listOf(boat), inventoryBoatCount = 1))
        machine.step(baseInputs(posX = 1.0, inBoat = true, currentBoatId = 42, targetBoatAlive = true, inventoryBoatCount = 1))
        machine.step(
            baseInputs(
                posX = 159.0,
                inBoat = true,
                currentBoatId = 42,
                targetBoatAlive = true,
                targetBoatPos = PathPoint(159, 63, 0),
                inventoryBoatCount = 1
            )
        )
        machine.step(
            baseInputs(
                posX = 158.0,
                inBoat = false,
                targetBoatAlive = true,
                targetBoatPos = PathPoint(159, 63, 0),
                inventoryBoatCount = 1
            )
        )
        // Boat breaks while player already has 1 backup boat in inventory -> must still enter COLLECT!
        val collectStep = machine.step(
            baseInputs(
                posX = 158.0,
                inBoat = false,
                hasBoatInInventory = true,
                inventoryBoatCount = 1,
                targetBoatAlive = false,
                droppedBoatPos = PathPoint(159, 63, 0)
            )
        )
        assertEquals(BoatPhase.COLLECT, collectStep.phase)
        assertEquals(PathPoint(159, 63, 0), collectStep.walkTarget)

        // Once inventoryBoatCount increases to 2 (or drop disappears), returns to IDLE
        val idleStep = machine.step(
            baseInputs(
                posX = 159.0,
                inBoat = false,
                hasBoatInInventory = true,
                inventoryBoatCount = 2,
                activeSpan = null,
                targetBoatAlive = false,
                droppedBoatPos = null
            )
        )
        assertEquals(BoatPhase.IDLE, idleStep.phase)
    }

    @Test
    fun `when span start is out of placement reach the machine yields to Baritone walk until within reach`() {
        val machine = BoatMachine()
        // Span starts at x = 0, player is at x = -4.5 (distance 5.0 to block center 0.5)
        val farStep = machine.step(baseInputs(posX = -4.5, hasBoatInInventory = true, nearbyBoats = emptyList()))
        assertEquals(BoatPhase.IDLE, farStep.phase)
        assertTrue(farStep.yieldToBaritoneWalk)

        // Once player walks within reach (x = -2.0 -> distance 2.5 <= 3.2), transitions to PLACE
        val placeStep = machine.step(baseInputs(posX = -2.0, hasBoatInInventory = true, nearbyBoats = emptyList()))
        assertEquals(BoatPhase.PLACE, placeStep.phase)
        assertFalse(placeStep.yieldToBaritoneWalk)
    }

    @Test
    fun `boats more than 2_5 blocks vertically away are ignored for stealing and mounting`() {
        val machine = BoatMachine()
        // Horizontally right next to player (x = 1.0), but 4 blocks above (y = 67.0 vs posY = 63.0)
        val highBoat = BoatCandidate(id = 301, x = 1.0, y = 67.0, z = 0.0, occupied = false)
        val lowBoat = BoatCandidate(id = 302, x = 1.0, y = 59.0, z = 0.0, occupied = false)

        val step = machine.step(
            baseInputs(
                posX = 0.0,
                nearbyBoats = listOf(highBoat, lowBoat),
                hasBoatInInventory = false,
            ),
        )
        assertEquals(BoatPhase.IDLE, step.phase)
        assertNull(step.targetBoatId)

        // A boat within 2.5 blocks vertically IS accepted
        val reachableBoat = BoatCandidate(id = 303, x = 1.0, y = 65.0, z = 0.0, occupied = false)
        val mountStep = machine.step(
            baseInputs(
                posX = 0.0,
                nearbyBoats = listOf(highBoat, reachableBoat),
                hasBoatInInventory = false,
            ),
        )
        assertEquals(BoatPhase.MOUNT, mountStep.phase)
        assertEquals(303, mountStep.targetBoatId)
    }

    @Test
    fun `obstructed PLACE MOUNT and BREAK phases time out cleanly to IDLE yielding to Baritone walk`() {
        // 1. PLACE timeout (40 ticks)
        val placeMachine = BoatMachine()
        val placeInputs = baseInputs(posX = 0.0, nearbyBoats = emptyList(), hasBoatInInventory = true)
        assertEquals(BoatPhase.PLACE, placeMachine.step(placeInputs).phase)
        var lastPlace = BoatMachineStep(BoatPhase.PLACE)
        repeat(BoatMachine.PLACE_TIMEOUT_TICKS) {
            lastPlace = placeMachine.step(placeInputs)
        }
        assertEquals(BoatPhase.IDLE, lastPlace.phase)
        assertTrue(lastPlace.yieldToBaritoneWalk)
        assertTrue(lastPlace.timedOut)

        // 2. MOUNT timeout (40 ticks)
        val mountMachine = BoatMachine()
        val stubbornBoat = BoatCandidate(id = 50, x = 1.0, y = 63.0, z = 0.0, occupied = false)
        val mountInputs = baseInputs(posX = 0.0, nearbyBoats = listOf(stubbornBoat), hasBoatInInventory = false)
        assertEquals(BoatPhase.MOUNT, mountMachine.step(mountInputs).phase)
        var lastMount = BoatMachineStep(BoatPhase.MOUNT)
        repeat(BoatMachine.MOUNT_TIMEOUT_TICKS) {
            lastMount = mountMachine.step(mountInputs)
        }
        assertEquals(BoatPhase.IDLE, lastMount.phase)
        assertTrue(lastMount.yieldToBaritoneWalk)
        assertTrue(lastMount.timedOut)

        // 3. BREAK timeout (60 ticks)
        val breakMachine = BoatMachine()
        breakMachine.step(baseInputs(posX = 1.0, nearbyBoats = listOf(stubbornBoat)))
        breakMachine.step(baseInputs(posX = 1.0, inBoat = true, currentBoatId = 50, targetBoatAlive = true))
        breakMachine.step(
            baseInputs(
                posX = 159.5,
                inBoat = true,
                currentBoatId = 50,
                targetBoatAlive = true,
                targetBoatPos = PathPoint(159, 63, 0),
            ),
        )
        val breakInputs = baseInputs(
            posX = 159.5,
            inBoat = false,
            hasBoatInInventory = false,
            targetBoatAlive = true,
            targetBoatPos = PathPoint(159, 63, 0),
        )
        // First step after dismount transitions into BREAK (increments phaseTicks to 1)
        var lastBreak = breakMachine.step(breakInputs)
        assertEquals(BoatPhase.BREAK, lastBreak.phase)
        repeat(BoatMachine.BREAK_TIMEOUT_TICKS - 1) {
            lastBreak = breakMachine.step(breakInputs)
        }
        assertEquals(BoatPhase.IDLE, lastBreak.phase)
        assertTrue(lastBreak.yieldToBaritoneWalk)
        assertTrue(lastBreak.timedOut)
    }
}
