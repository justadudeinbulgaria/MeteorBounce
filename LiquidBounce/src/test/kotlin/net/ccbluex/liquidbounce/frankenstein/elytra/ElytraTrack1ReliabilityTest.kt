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
import net.ccbluex.liquidbounce.frankenstein.anticheat.AdaptStrictness
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ElytraTrack1ReliabilityTest {

    private fun baseInputs(
        onGround: Boolean = false,
        flying: Boolean = false,
        headroom: Int = 8,
        stopRequested: Boolean = false,
        inLiquid: Boolean = false,
        fallDistance: Double = 0.0,
    ): PilotInputs = PilotInputs(
        onGround = onGround,
        flying = flying,
        headroom = headroom,
        bumped = false,
        distanceToGoal = 200.0,
        fireworks = 32,
        durabilityPercent = 100,
        spareElytra = false,
        stopRequested = stopRequested,
        paused = false,
        landingFound = true,
        landed = false,
        takeoffTries = 0,
        elytraWorn = true,
        fallDistance = fallDistance,
        heightToGoal = 0.0,
        inLiquid = inLiquid,
        groundContacts = 0,
    )

    @Test
    fun `settle suppresses Elytra fireworks and redeploy and Active Adapt clamps rotation deltas`() {
        assertFalse(canDispatchFirework(wantFirework = true, stopOrPause = false, isSettling = true))
        assertTrue(canDispatchFirework(wantFirework = true, stopOrPause = false, isSettling = false))
        assertFalse(canDispatchFirework(wantFirework = true, stopOrPause = true, isSettling = false))
        assertFalse(canDispatchRedeploy(wantRedeploy = true, isSettling = true))
        assertTrue(canDispatchRedeploy(wantRedeploy = true, isSettling = false))

        // Active Adapt OFF snaps directly
        val raw = smoothPilotRotation(
            currentYaw = 10f,
            currentPitch = 0f,
            targetYaw = 160f,
            targetPitch = -45f,
            adaptEnabled = false,
        )
        assertEquals(160f, raw.yaw)
        assertEquals(-45f, raw.pitch)

        // Active Adapt ON clamps per-tick yaw & pitch deltas along shortest arc across +/-180 wrap
        val (consYaw, consPitch) = adaptPilotRotationLimits(AdaptStrictness.CONSERVATIVE)
        val wrapped = smoothPilotRotation(
            currentYaw = 170f,
            currentPitch = 20f,
            targetYaw = -160f,
            targetPitch = -40f,
            adaptEnabled = true,
            maxYawStep = consYaw,
            maxPitchStep = consPitch,
        )
        assertEquals(consYaw, abs(FlightModel.wrapDegrees(wrapped.yaw - 170f)), 1e-3f)
        assertEquals(20f - consPitch, wrapped.pitch, 1e-3f)
    }

    @Test
    fun `firework restock triggers when hotbar drops to 8 or below and avoids protected slot 0`() {
        assertTrue(shouldRestockFireworks(hotbarFireworks = 8, mainInventoryFireworks = 64))
        assertTrue(shouldRestockFireworks(hotbarFireworks = 0, mainInventoryFireworks = 1))
        assertFalse(shouldRestockFireworks(hotbarFireworks = 9, mainInventoryFireworks = 64))
        assertFalse(shouldRestockFireworks(hotbarFireworks = 4, mainInventoryFireworks = 0))

        // Prefers empty non-zero slot first
        val withEmpty = List(9) { idx ->
            when (idx) {
                2, 5 -> HotbarSlotKind.EMPTY
                3, 4 -> HotbarSlotKind.UTILITY
                else -> HotbarSlotKind.PROTECTED
            }
        }
        assertEquals(5, pickFireworkRestockHotbarSlot(withEmpty))

        // Replaces low firework stack when full hotbar has a strictly larger incoming stack
        val lowStackHotbar = List(9) { idx ->
            when (idx) {
                2 -> HotbarSlotKind.SAFE_FIREWORK
                3 -> HotbarSlotKind.UTILITY
                else -> HotbarSlotKind.PROTECTED
            }
        }
        val counts = listOf(1, 1, 5, 16, 1, 1, 1, 1, 1)
        assertEquals(2, pickFireworkRestockHotbarSlot(lowStackHotbar, counts, incomingCount = 64))

        // Equal or smaller incoming stack must NOT oscillate or displace protected items while hotbar has rockets
        val protectedWithRockets = List(9) { idx ->
            if (idx == 2) HotbarSlotKind.SAFE_FIREWORK else HotbarSlotKind.PROTECTED
        }
        val sixRocketCounts = listOf(1, 1, 6, 1, 1, 1, 1, 1, 1)
        assertNull(pickFireworkRestockHotbarSlot(protectedWithRockets, sixRocketCounts, incomingCount = 6))
        assertNull(pickFireworkRestockHotbarSlot(protectedWithRockets, sixRocketCounts, incomingCount = 4))
        assertEquals(2, pickFireworkRestockHotbarSlot(protectedWithRockets, sixRocketCounts, incomingCount = 16))

        // Only when hotbar holds 0 rockets and every slot is protected does emergency fallback use slot 8 (never slot 0)
        assertEquals(8, pickFireworkRestockHotbarSlot(List(9) { HotbarSlotKind.PROTECTED }))
    }

    @Test
    fun `chestplate backup survives mid-flight swaps restores in water and clears pending backup on death`() {
        val tracker = ChestplateBackupTracker()
        tracker.recordBeforeEquip(
            wornIsElytra = false,
            wornItemKey = "minecraft:netherite_chestplate",
            targetMenuSlot = 14,
        )
        assertTrue(tracker.hasBackup)
        assertEquals(14, tracker.savedMenuSlot)

        // Mid-flight spare elytra swap must NOT clobber the saved chestplate backup
        tracker.recordBeforeEquip(
            wornIsElytra = true,
            wornItemKey = "minecraft:elytra",
            targetMenuSlot = 20,
        )
        assertEquals("minecraft:netherite_chestplate", tracker.savedItemKey)
        assertEquals(14, tracker.savedMenuSlot)

        // Finds chestplate at original slot, or relocated slot if moved
        assertEquals(14, tracker.resolveRestoreMenuSlot(mapOf(14 to "minecraft:netherite_chestplate", 20 to "minecraft:dirt")))
        assertEquals(27, tracker.resolveRestoreMenuSlot(mapOf(14 to "minecraft:dirt", 27 to "minecraft:netherite_chestplate")))

        // Allows restore in water even while vanilla still sets isFallFlying=true; blocks mid-air non-water strip
        assertTrue(isSafeToRestoreChestplate(onGround = false, inWater = true, isFallFlying = true, fallDistance = 0.0))
        assertFalse(isSafeToRestoreChestplate(onGround = false, inWater = false, isFallFlying = true, fallDistance = 0.0))
        assertFalse(isSafeToRestoreChestplate(onGround = false, inWater = false, isFallFlying = false, fallDistance = 5.0))
        assertTrue(isSafeToRestoreChestplate(onGround = true, inWater = false, isFallFlying = false, fallDistance = 0.0))

        // Deferred pendingRestore lifecycle and stale-backup cleanup on world change / null player
        try {
            PilotItems.chestplateBackup.recordBeforeEquip(
                wornIsElytra = false,
                wornItemKey = "minecraft:diamond_chestplate",
                targetMenuSlot = 12,
            )
            PilotRuntimeHelpers.finalizeChestplateOnEnd(reason = "stopped", player = null)
            assertTrue(PilotItems.hasPendingChestplateRestore)
            PilotRuntimeHelpers.syncInactiveChestplateBackup(player = null)
            assertFalse(PilotItems.hasChestplateBackup)
            assertFalse(PilotItems.hasPendingChestplateRestore)
        } finally {
            PilotItems.clearChestplateBackup()
        }
    }

    @Test
    fun `water takeoff transitions to dry shore instead of deadlocking and off-ground stop terminates cleanly`() {
        val waterInputs = baseInputs(onGround = false, flying = false, headroom = 8, inLiquid = true)

        // PREPARE in water -> WALK_TO_TAKEOFF (never loops in TAKEOFF)
        val prepareMachine = PilotMachine()
        assertEquals(Phase.WALK_TO_TAKEOFF, prepareMachine.next(waterInputs).phase)
        assertEquals(Phase.WALK_TO_TAKEOFF, prepareMachine.next(waterInputs).phase)

        // TAKEOFF in water -> WALK_TO_TAKEOFF (never spins trying to fall-fly in liquid)
        val takeoffWater = PilotMachine().apply { phase = Phase.TAKEOFF }
        assertEquals(Phase.WALK_TO_TAKEOFF, takeoffWater.next(waterInputs).phase)

        // CRUISE splashing into water -> WALK_TO_TAKEOFF with redeploy=false
        val splashMachine = PilotMachine().apply { phase = Phase.CRUISE }
        val splashStep = splashMachine.next(waterInputs.copy(fallDistance = 3.0))
        assertEquals(Phase.WALK_TO_TAKEOFF, splashStep.phase)
        assertFalse(splashStep.redeploy)

        // stopRequested while floating in water terminates immediately
        val stopWater = PilotMachine().apply { phase = Phase.TAKEOFF }
        assertEquals(PilotStep(Phase.DONE, reason = "stopped"), stopWater.next(waterInputs.copy(stopRequested = true)))

        // stopRequested while stuck off-ground in TAKEOFF allows initial deploy then terminates at timeout
        val stuckStop = PilotMachine().apply { phase = Phase.TAKEOFF }
        val stuckStopInput = baseInputs(onGround = false, flying = false, stopRequested = true, inLiquid = false)
        assertEquals(Phase.TAKEOFF, stuckStop.next(stuckStopInput).phase)
        var lastStopStep = PilotStep(Phase.TAKEOFF)
        repeat(PilotMachine.TAKEOFF_STOP_TIMEOUT_TICKS - 1) {
            lastStopStep = stuckStop.next(stuckStopInput)
        }
        assertEquals(PilotStep(Phase.DONE, reason = "stopped"), lastStopStep)

        // Stuck off-ground in TAKEOFF without stop fails cleanly at MAX_AIRBORNE_TAKEOFF_TICKS
        val stuckTakeoff = PilotMachine().apply { phase = Phase.TAKEOFF }
        val stuckInput = baseInputs(onGround = false, flying = false, stopRequested = false, inLiquid = false)
        var lastTakeoffStep = PilotStep(Phase.TAKEOFF)
        repeat(PilotMachine.MAX_AIRBORNE_TAKEOFF_TICKS) {
            lastTakeoffStep = stuckTakeoff.next(stuckInput)
        }
        assertEquals(Phase.FAILED, lastTakeoffStep.phase)
    }

    @Test
    fun `ChunkRetryQueue requeues concurrent read failures drains per tick and caps retries`() {
        val queue = ChunkRetryQueue(maxRetries = 3, maxPending = 16)
        assertTrue(queue.enqueue(4, -7))
        assertEquals(1, queue.pendingCount)

        // Next tick drains the failed chunk coordinate for retry
        assertEquals(listOf(4 to -7), queue.drainForTick(maxItems = 8))
        assertEquals(0, queue.pendingCount)

        // Subsequent failures retry up to maxRetries then drop cleanly
        assertTrue(queue.enqueue(4, -7)) // attempt 2
        assertEquals(listOf(4 to -7), queue.drainForTick())
        assertTrue(queue.enqueue(4, -7)) // attempt 3
        assertEquals(listOf(4 to -7), queue.drainForTick())
        assertFalse(queue.enqueue(4, -7)) // attempt 4 > maxRetries(3)

        // Success resets retry history so future transient errors can retry again
        assertTrue(queue.enqueue(9, 2))
        queue.onSucceeded(9, 2)
        assertEquals(0, queue.pendingCount)
        assertTrue(queue.enqueue(9, 2))
    }

    @Test
    fun `Nether roof at Y 128 or above uses open-sky profile with safe roof cruise altitude`() {
        val roof = DimensionProfiles.forDimension("minecraft:the_nether", minY = 0, maxY = 256, startY = 128)
        assertTrue(roof.openSky)
        assertTrue(TakeoffClimb.climbs(roof))
        assertEquals(NetherPathfinder.DIMENSION_OVERWORLD, roof.nativeDimension)
        assertEquals(128, roof.minSafeY)
        assertTrue(roof.cruiseY in 136..160, "Expected Nether roof cruiseY in 136..160, got ${roof.cruiseY}")
        val resolvedGoalY = DimensionProfiles.resolveGoalY(
            profile = roof,
            targetY = null,
            surfaceY = null,
            startY = 128,
            maxY = 256,
        )
        assertTrue(resolvedGoalY in 136..160, "Expected Nether roof goalY in 136..160, got $resolvedGoalY")

        // Below-bedrock Nether retains cave profile (climbs = false, cruiseY = 96)
        val cave = DimensionProfiles.forDimension("minecraft:the_nether", minY = 0, maxY = 256, startY = 64)
        assertFalse(cave.openSky)
        assertFalse(TakeoffClimb.climbs(cave))
        assertEquals(NetherPathfinder.DIMENSION_NETHER, cave.nativeDimension)
        assertEquals(96, cave.cruiseY)
    }

    @Test
    fun `unloaded chunk lookahead scales with horizontal speed and holds loaded-chunk altitude orbit`() {
        assertEquals(24.0, DimensionProfiles.chunkPaceLookaheadBlocks(0.5))
        assertEquals(48.0, DimensionProfiles.chunkPaceLookaheadBlocks(1.6), 1e-6)
        assertEquals(75.0, DimensionProfiles.chunkPaceLookaheadBlocks(2.5), 1e-6)

        // Flying east (+X) at 2.0 bpt -> lookahead is 60 blocks (chunks 1, 2, 3); chunk 3 unloaded must return false
        val fastState = FlightState(
            pos = V3(8.0, 90.0, 8.0),
            motion = V3(2.0, 0.0, 0.0),
            yaw = -90f,
            pitch = 0f,
            boostTicks = 0,
            fireworks = 16,
        )
        assertFalse(DimensionProfiles.areAheadChunksLoaded(fastState, goalYaw = -90f) { cx, _ -> cx <= 2 })
        assertTrue(DimensionProfiles.areAheadChunksLoaded(fastState, goalYaw = -90f) { cx, _ -> cx <= 4 })

        // High altitude unloaded chunk -> orbits away from unloaded boundary without firework
        val overworld = DimensionProfiles.forDimension("minecraft:overworld", minY = -64, maxY = 320, startY = 72)
        assertNull(
            DimensionProfiles.chunkPaceOrbitCommand(
                state = fastState,
                goalYaw = -90f,
                aheadChunkLoaded = true,
                profile = overworld,
            ),
        )
        val highOrbit = assertNotNull(
            DimensionProfiles.chunkPaceOrbitCommand(
                state = fastState,
                goalYaw = -90f,
                aheadChunkLoaded = false,
                profile = overworld,
            ),
        )
        assertFalse(highOrbit.useFirework)
        assertTrue(abs(FlightModel.wrapDegrees(highOrbit.yaw - (-90f))) >= 45f)

        // Low altitude (at minSafeY + 12) STILL holds orbit and climbs safely instead of boosting blind forward
        val lowState = fastState.copy(pos = V3(8.0, overworld.minSafeY + 12.0, 8.0))
        val lowOrbit = assertNotNull(
            DimensionProfiles.chunkPaceOrbitCommand(
                state = lowState,
                goalYaw = -90f,
                aheadChunkLoaded = false,
                profile = overworld,
            ),
        )
        assertTrue(lowOrbit.useFirework)
        assertTrue(lowOrbit.pitch <= -15f, "Expected climb pitch while orbiting low, got ${lowOrbit.pitch}")
        assertTrue(abs(FlightModel.wrapDegrees(lowOrbit.yaw - (-90f))) >= 45f)
    }

    @Test
    fun `buildChunkPaceOrbit verifies CW and CCW terrain clearance at all altitudes and yields null when boxed in`() {
        val overworld = DimensionProfiles.forDimension("minecraft:overworld", minY = -64, maxY = 320, startY = 72)
        val controller = FlightController(FlightParams(minSafeY = overworld.minSafeY.toDouble()))
        // Flying east (+X, yaw = -90°); CW (+55°) banks toward +Z (south), CCW (-55°) banks toward -Z (north)
        val highEast = FlightState(
            pos = V3(0.5, 110.0, 0.5),
            motion = V3(1.5, 0.0, 0.0),
            yaw = -90f,
            pitch = 0f,
            boostTicks = 0,
            fireworks = 16,
        )

        // Wall on south side (+Z, z=3..12) blocks CW bank even at high altitude -> selects CCW bank (-Z, yaw < -90°)
        val rightWall = SimWorld().also { it.fill(x0 = -5, y0 = 90, z0 = 3, x1 = 40, y1 = 130, z1 = 12) }
        val avoidedRight = assertNotNull(
            PilotRuntimeHelpers.buildChunkPaceOrbit(
                controller = controller,
                st = highEast,
                goalYaw = -90f,
                aheadLoaded = false,
                profile = overworld,
                flightWorld = rightWall,
            ),
        )
        assertTrue(FlightModel.wrapDegrees(avoidedRight.yaw - (-90f)) < 0f, "Expected CCW bank away from +Z wall, got ${avoidedRight.yaw}")

        // Narrow tunnel with walls on BOTH +Z and -Z -> both CW and CCW collide -> returns null for FlightController escape
        val tunnel = SimWorld().also {
            it.fill(x0 = -5, y0 = 90, z0 = 3, x1 = 40, y1 = 130, z1 = 12)
            it.fill(x0 = -5, y0 = 90, z0 = -12, x1 = 40, y1 = 130, z1 = -3)
        }
        assertNull(
            PilotRuntimeHelpers.buildChunkPaceOrbit(
                controller = controller,
                st = highEast,
                goalYaw = -90f,
                aheadLoaded = false,
                profile = overworld,
                flightWorld = tunnel,
            ),
        )
    }
}
