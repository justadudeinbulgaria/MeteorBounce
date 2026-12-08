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

import net.ccbluex.liquidbounce.frankenstein.anticheat.AdaptStrictness
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class BoatTrack1SafetyTest {

    @AfterEach
    fun tearDown() {
        BoatPilot.stop()
    }

    private fun testSpan(endX: Int = 160): BoatSpan = BoatSpan(
        startIndex = 0,
        endIndex = endX,
        waypoints = (0..endX).map { PathPoint(it, 63, 0) },
        primarySurface = BoatSurface.BLUE_ICE,
        endsAtUphillOrCurrent = false,
    )

    private fun inputs(
        posX: Double = 0.0,
        inBoat: Boolean = false,
        currentBoatId: Int? = null,
        activeSpan: BoatSpan? = testSpan(),
        nearbyBoats: List<BoatCandidate> = emptyList(),
        speedBpt: Double = 0.0,
        stoppingDist: Double = 0.0,
    ): BoatMachineInputs = BoatMachineInputs(
        posX = posX,
        posY = 63.0,
        posZ = 0.0,
        inBoat = inBoat,
        currentBoatId = currentBoatId,
        hasBoatInInventory = true,
        creativeMode = false,
        activeSpan = activeSpan,
        nearbyBoats = nearbyBoats,
        targetBoatAlive = true,
        targetBoatPos = PathPoint(posX.toInt(), 63, 0),
        droppedBoatPos = null,
        stopRequested = false,
        paused = false,
        config = BoatConfig(),
        inventoryBoatCount = 1,
        speedBlocksPerTick = speedBpt,
        stoppingDistanceBlocks = stoppingDist,
    )

    @Test
    fun `BoatItems never overwrites hotbar slot 0 and prefers existing boat then empty then utility slots`() {
        // 1. Existing boat in hotbar slot 4
        val withBoat = List(9) { if (it == 4) BoatHotbarSlotKind.BOAT else BoatHotbarSlotKind.PROTECTED }
        assertEquals(4, selectSafeBoatHotbarSlot(withBoat))

        // 2. Empty hotbar slots prefer 8..1 over slot 0
        val withEmpty = listOf(
            BoatHotbarSlotKind.PROTECTED,
            BoatHotbarSlotKind.PROTECTED,
            BoatHotbarSlotKind.EMPTY,
            BoatHotbarSlotKind.UTILITY,
            BoatHotbarSlotKind.PROTECTED,
            BoatHotbarSlotKind.PROTECTED,
            BoatHotbarSlotKind.EMPTY,
            BoatHotbarSlotKind.PROTECTED,
            BoatHotbarSlotKind.PROTECTED,
        )
        assertEquals(6, selectSafeBoatHotbarSlot(withEmpty))

        // 3. Utility slots scan 8 -> 7 -> 6 -> ... -> 1 avoiding slot 0
        val withUtility = listOf(
            BoatHotbarSlotKind.PROTECTED,
            BoatHotbarSlotKind.PROTECTED,
            BoatHotbarSlotKind.UTILITY,
            BoatHotbarSlotKind.PROTECTED,
            BoatHotbarSlotKind.PROTECTED,
            BoatHotbarSlotKind.PROTECTED,
            BoatHotbarSlotKind.UTILITY,
            BoatHotbarSlotKind.PROTECTED,
            BoatHotbarSlotKind.PROTECTED,
        )
        assertEquals(6, selectSafeBoatHotbarSlot(withUtility))

        // 4. All protected (sword in slot 0, totems/tools elsewhere) -> falls back to slot 8, never slot 0
        val allProtected = List(9) { BoatHotbarSlotKind.PROTECTED }
        assertEquals(8, selectSafeBoatHotbarSlot(allProtected))
    }

    @Test
    fun `BoatPilot yields during STEAL_WALK and actively collects nearby boat drops with hazard checks`() {
        assertFalse(shouldOwnBoatMovement(isActive = true, yieldToBaritoneWalk = true))
        assertTrue(shouldOwnBoatMovement(isActive = true, yieldToBaritoneWalk = false))
        assertFalse(shouldOwnBoatMovement(isActive = false, yieldToBaritoneWalk = false))

        // STEAL_WALK yields to Baritone walk and does not override desiredYaw
        val farBoat = BoatCandidate(id = 42, x = 24.0, y = 63.0, z = 0.0, occupied = false)
        BoatPilot.tickForTest(inputs(posX = 0.0, nearbyBoats = listOf(farBoat)), isGamePaused = false)
        assertEquals(BoatPhase.STEAL_WALK, BoatPilot.phase)
        assertNull(BoatPilot.desiredYaw)

        // COLLECT within reach owns input (yieldToBaritoneWalk = false) so Baritone doesn't walk away from drop
        val machine = BoatMachine().apply {
            phase = BoatPhase.BREAK
            targetBoatId = 42
            inventoryBoatsAtBreak = 1
        }
        val collectStep = machine.step(
            inputs(posX = 159.0, inBoat = false).copy(
                targetBoatAlive = false,
                droppedBoatPos = PathPoint(157, 63, 0),
            ),
        )
        assertEquals(BoatPhase.COLLECT, collectStep.phase)
        assertFalse(collectStep.yieldToBaritoneWalk)

        // COLLECT aborts cleanly to IDLE when the dropped boat is beyond safe reach
        val tooFarStep = machine.step(
            inputs(posX = 159.0, inBoat = false).copy(
                targetBoatAlive = false,
                droppedBoatPos = PathPoint(145, 63, 0),
            ),
        )
        assertEquals(BoatPhase.IDLE, tooFarStep.phase)
        assertTrue(tooFarStep.yieldToBaritoneWalk)

        // Direct walk hazard guard blocks lava/hazards, cliffs, and 2-high walls
        assertTrue(isSafeDirectWalkAhead(stepIsHazard = false, dropDepth = 1, landingIsWater = false, blockedWall = false))
        assertFalse(isSafeDirectWalkAhead(stepIsHazard = true, dropDepth = 0, landingIsWater = false, blockedWall = false))
        assertFalse(isSafeDirectWalkAhead(stepIsHazard = false, dropDepth = 3, landingIsWater = false, blockedWall = false))
        assertTrue(isSafeDirectWalkAhead(stepIsHazard = false, dropDepth = 3, landingIsWater = true, blockedWall = false))
        assertFalse(isSafeDirectWalkAhead(stepIsHazard = false, dropDepth = 0, landingIsWater = false, blockedWall = true))
    }

    @Test
    fun `bounded timeouts and stall recovery prevent infinite hangs in STEAL_WALK RIDE and DISMOUNT`() {
        // 1. STEAL_WALK stall timeout (boat stuck behind wall/moat)
        val stealMachine = BoatMachine()
        val blockedBoat = BoatCandidate(id = 11, x = 20.0, y = 63.0, z = 0.0, occupied = false)
        val stealInput = inputs(posX = 0.0, nearbyBoats = listOf(blockedBoat))
        assertEquals(BoatPhase.STEAL_WALK, stealMachine.step(stealInput).phase)
        var lastSteal = BoatMachineStep(BoatPhase.STEAL_WALK)
        repeat(BoatMachine.STEAL_WALK_STALL_TICKS + 1) {
            lastSteal = stealMachine.step(stealInput)
        }
        assertEquals(BoatPhase.IDLE, lastSteal.phase)
        assertTrue(lastSteal.timedOut)

        // 2. RIDE stall recovery -> transitions to DISMOUNT after wedged for RIDE_STALL_TICKS
        val rideMachine = BoatMachine().apply {
            phase = BoatPhase.RIDE
            targetBoatId = 22
        }
        val wedgedInput = inputs(posX = 40.0, inBoat = true, currentBoatId = 22)
        var lastRide = BoatMachineStep(BoatPhase.RIDE)
        repeat(BoatMachine.RIDE_STALL_TICKS + 1) {
            lastRide = rideMachine.step(wedgedInput)
        }
        assertEquals(BoatPhase.DISMOUNT, lastRide.phase)
        assertTrue(lastRide.dismount)

        // 3. DISMOUNT exit timeout when server refuses/delays dismount
        val dismountMachine = BoatMachine().apply {
            phase = BoatPhase.DISMOUNT
            targetBoatId = 33
        }
        val stuckInBoat = inputs(posX = 159.5, inBoat = true, currentBoatId = 33, speedBpt = 0.0)
        var lastDismount = BoatMachineStep(BoatPhase.DISMOUNT)
        repeat(BoatMachine.DISMOUNT_EXIT_TIMEOUT_TICKS) {
            lastDismount = dismountMachine.step(stuckInBoat)
        }
        assertEquals(BoatPhase.IDLE, lastDismount.phase)
        assertTrue(lastDismount.timedOut)
    }

    @Test
    fun `BoatSpanScanner dynamically extends activeSpan as newly loaded chunks stream in`() {
        val cfg = BoatConfig(waterTriggerBlocks = 150, iceTriggerBlocks = 75)
        val initial = BoatSpan(
            startIndex = 0,
            endIndex = 199,
            waypoints = (0..199).map { PathPoint(it, 63, 0) },
            primarySurface = BoatSurface.WATER_SOURCE,
            endsAtUphillOrCurrent = false,
        )
        // Boat reached x=120; newly loaded chunks extend water continuously to x=260 (land at 261)
        val upcoming = (120..300).map { PathPoint(it, 63, 0) }
        val world = SurfaceQuery { x, _, _ ->
            if (x <= 260) BoatSurface.WATER_SOURCE else BoatSurface.LAND
        }
        val extended = BoatSpanScanner.tryExtendSpan(
            current = initial,
            upcoming = upcoming,
            playerX = 120.5,
            playerZ = 0.5,
            goal = PathPoint(300, 63, 0),
            config = cfg,
            world = world,
        )
        assertEquals(PathPoint(260, 63, 0), extended.waypoints.last())
        assertTrue(extended !== initial)

        // Once already extended to shore (x=260), calling again does not churn the span
        val stable = BoatSpanScanner.tryExtendSpan(
            current = extended,
            upcoming = (200..300).map { PathPoint(it, 63, 0) },
            playerX = 200.5,
            playerZ = 0.5,
            goal = PathPoint(300, 63, 0),
            config = cfg,
            world = world,
        )
        assertTrue(stable === extended)
    }

    @Test
    fun `BoatSpanScanner tryExtendSpan never skips barriers and compares remaining distance from player`() {
        val cfg = BoatConfig(waterTriggerBlocks = 150, iceTriggerBlocks = 75)
        val initial = testSpan(endX = 199).copy(primarySurface = BoatSurface.WATER_SOURCE)
        val barrierWorld = SurfaceQuery { x, _, _ ->
            when (x) {
                120 -> BoatSurface.LAND
                121 -> BoatSurface.WATER_FLOWING
                else -> BoatSurface.WATER_SOURCE
            }
        }
        val waterWorld = SurfaceQuery { _, _, _ -> BoatSurface.WATER_SOURCE }

        // Barrier (LAND / WATER_FLOWING) at player's anchored node must abort instead of jumping over it
        val blockedByLand = BoatSpanScanner.tryExtendSpan(
            current = initial,
            upcoming = (120..280).map { PathPoint(it, 63, 0) },
            playerX = 120.2,
            playerZ = 0.5,
            goal = PathPoint(280, 63, 0),
            config = cfg,
            world = barrierWorld,
        )
        assertTrue(blockedByLand === initial)

        // Uphill step at anchor node must also abort extension
        val blockedByUphill = BoatSpanScanner.tryExtendSpan(
            current = initial,
            upcoming = (120..280).map { PathPoint(it, 64, 0) },
            playerX = 120.2,
            playerZ = 0.5,
            goal = PathPoint(280, 64, 0),
            config = cfg,
            world = waterWorld,
        )
        assertTrue(blockedByUphill === initial)

        // Path starting behind player but ending earlier (x=195 < 199) must NOT falsely win on total length
        val shorterAhead = BoatSpanScanner.tryExtendSpan(
            current = initial,
            upcoming = (112..195).map { PathPoint(it, 63, 0) },
            playerX = 120.5,
            playerZ = 0.5,
            goal = PathPoint(250, 63, 0),
            config = cfg,
            world = waterWorld,
        )
        assertTrue(shorterAhead === initial)
    }

    @Test
    fun `high-speed blue-ice boats initiate braking early beyond 14 blocks`() {
        val world = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface =
                if (passable(x, z)) BoatSurface.BLUE_ICE else BoatSurface.LAND

            override fun passable(x: Int, z: Int): Boolean = x in 0..200 && z in -2..2
        }
        val waypoints = (0..160).map { PathPoint(it, 64, 0) }
        val controller = BoatDriftController(aggressionPercent = 100, brakeAtSpanEnd = true)
        val fastState = BoatPhysicsState(
            x = 125.0,
            z = 0.5,
            vx = 2.2,
            vz = 0.0,
            yaw = -90f,
            deltaRotation = 0f,
            surface = BoatSurface.BLUE_ICE,
        )
        val brakeInput = controller.control(fastState, waypoints, world)
        assertFalse(brakeInput.up)
        assertTrue(brakeInput.down)

        val machine = BoatMachine().apply {
            phase = BoatPhase.RIDE
            targetBoatId = 7
        }
        val earlyBrakeStep = machine.step(
            inputs(posX = 130.0, inBoat = true, currentBoatId = 7, speedBpt = 2.0, stoppingDist = 35.0),
        )
        assertEquals(BoatPhase.RIDE, earlyBrakeStep.phase)
        assertTrue(earlyBrakeStep.brakeForDismount)
    }

    @Test
    fun `DISMOUNT gates exit on low horizontal speed and falls back cleanly on brake timeout`() {
        val machine = BoatMachine().apply {
            phase = BoatPhase.RIDE
            targetBoatId = 7
        }
        // Arriving at span end while still fast holds DISMOUNT with brakeForDismount=true, dismount=false
        val fastDismount = machine.step(
            inputs(posX = 159.5, inBoat = true, currentBoatId = 7, speedBpt = 1.6, stoppingDist = 20.0),
        )
        assertEquals(BoatPhase.DISMOUNT, fastDismount.phase)
        assertFalse(fastDismount.dismount)
        assertTrue(fastDismount.brakeForDismount)

        // Once speed drops to safe threshold, dismount=true fires cleanly
        val slowDismount = machine.step(
            inputs(posX = 160.0, inBoat = true, currentBoatId = 7, speedBpt = 0.25, stoppingDist = 0.0),
        )
        assertEquals(BoatPhase.DISMOUNT, slowDismount.phase)
        assertTrue(slowDismount.dismount)
        assertFalse(slowDismount.brakeForDismount)

        // If speed never drops, brake timeout still forces dismount so it never hangs
        val timeoutMachine = BoatMachine().apply {
            phase = BoatPhase.DISMOUNT
            targetBoatId = 8
        }
        val permanentlyFast = inputs(posX = 159.5, inBoat = true, currentBoatId = 8, speedBpt = 2.5)
        repeat(BoatMachine.DISMOUNT_BRAKE_TIMEOUT_TICKS) {
            val s = timeoutMachine.step(permanentlyFast)
            assertFalse(s.dismount)
            assertTrue(s.brakeForDismount)
        }
        val forced = timeoutMachine.step(permanentlyFast)
        assertEquals(BoatPhase.DISMOUNT, forced.phase)
        assertTrue(forced.dismount)
    }

    @Test
    fun `smoothBoatRotation clamps yaw and pitch deltas when AntiCheat Active Adapt is enabled`() {
        val raw = smoothBoatRotation(
            currentYaw = 0f,
            currentPitch = 0f,
            targetYaw = 150f,
            targetPitch = -40f,
            adaptEnabled = false,
        )
        assertEquals(150f, raw.yaw)
        assertEquals(-40f, raw.pitch)

        val (maxYaw, maxPitch) = adaptBoatRotationLimits(AdaptStrictness.CONSERVATIVE)
        val clamped = smoothBoatRotation(
            currentYaw = -170f,
            currentPitch = 10f,
            targetYaw = 165f,
            targetPitch = -35f,
            adaptEnabled = true,
            maxYawStep = maxYaw,
            maxPitchStep = maxPitch,
        )
        assertEquals(maxYaw, abs(BoatModel.wrapDegrees(clamped.yaw - (-170f))), 1e-3f)
        assertEquals(10f - maxPitch, clamped.pitch, 1e-3f)
    }
}
