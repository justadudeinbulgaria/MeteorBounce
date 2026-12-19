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
package net.ccbluex.liquidbounce.frankenstein.tungsten

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.LeasePriority
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.DoorBlock
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TungstenMovementPolishTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() = MinecraftBootstrap.ensureInitialized()
    }

    private fun wp(x: Int, y: Int = 64, z: Int = 0) =
        PlannedMacroWaypoint(x, y, z, MacroMoveType.TRAVERSE, false, emptyList(), null, x.toFloat())

    private fun plan(xs: IntRange, y: Int = 64) =
        MacroPlanData(xs.map { wp(it, y) }, 10, 1f, 1f, reachedGoal = true, isPartial = false)

    @Test
    fun `plan progress reset and pause ticks prevent false stall expiration`() {
        val progress = PlanProgress()
        val oldPlan = plan(0..10)
        progress.observe(oldPlan, 0, tick = 100)
        // Old goal ended at tick 100; brand-new goal starts at tick 450 while eating/paused
        progress.reset(tick = 450)
        assertEquals(0, progress.stalledTicks(450))
        assertEquals(0, progress.effectiveStalledTicks(450))

        // While paused for 60 ticks, pauseTick keeps stall counters from inflating
        for (t in 451..510) {
            progress.pauseTick(t)
        }
        assertEquals(0, progress.stalledTicks(510))
        assertEquals(0, progress.effectiveStalledTicks(510))
    }

    @Test
    fun `plan progress detects spatial oscillation across repeated replans while resetting on real travel`() {
        val progress = PlanProgress()
        progress.reset(tick = 0)
        progress.observePosition(10.5, 64.0, 10.5, tick = 0)

        // Simulate replan ping-pong every 30 ticks while oscillating within +-0.4 blocks
        for (t in 1..210) {
            if (t % 30 == 0) {
                progress.observe(plan(10..20), index = 0, tick = t)
            }
            val jitter = if (t % 2 == 0) 0.35 else -0.35
            progress.observePosition(10.5 + jitter, 64.0, 10.5, tick = t)
        }

        // Waypoint-based stalledTicks reset on tick 210 replan, but spatial oscillation caught all 210 ticks
        assertEquals(0, progress.stalledTicks(210))
        assertEquals(210, progress.spatialStalledTicks(210))
        assertEquals(210, progress.effectiveStalledTicks(210))

        // Genuine displacement (>= 1.25 blocks) resets the spatial anchor immediately
        progress.observePosition(12.2, 64.0, 10.5, tick = 211)
        assertEquals(0, progress.spatialStalledTicks(211))

        // Resetting anchor during an active mining step prevents false spatial stall
        progress.observePosition(12.2, 64.0, 10.5, tick = 280)
        assertEquals(69, progress.spatialStalledTicks(280))
        progress.resetPositionAnchor(12.2, 64.0, 10.5, tick = 281)
        assertEquals(0, progress.spatialStalledTicks(281))
    }

    @Test
    fun `client pause clears synthetic outputs and leases while preserving active plan for unpause`() {
        TungstenEngine.resetForTest()
        try {
            val activePlan = plan(0..12)
            TungstenEngine.startStandaloneGoal(MacroGoalKind.EXACT_BLOCK, 12, 64, 0)
            TungstenEngine.setPlanForTest(activePlan, waypointIndex = 3)
            val decision = TickExecutionDecision(
                shouldOverrideInputs = true,
                controller = ActiveController.MPPI_CONTROLLER,
                lockYaw = false,
                triggersRenderThrottle = true,
            )
            TungstenExecutor.publishMppiStep(
                decision = decision,
                control = NativeControlInput(
                    forward = 1,
                    strafe = 0,
                    jump = false,
                    sneak = false,
                    sprint = true,
                    paddleLeft = false,
                    paddleRight = false,
                    boost = false,
                    yawDelta = 0f,
                    pitchDelta = 0f,
                ),
                baseYaw = 0f,
                basePitch = 0f,
            )
            ConflictMonitor.leases.acquireAll(
                resources = listOf(ConflictMonitor.Resource.MOVEMENT, ConflictMonitor.Resource.ROTATION),
                owner = TungstenEngine.AUTONOMY_LEASE_OWNER,
                priority = LeasePriority.AUTONOMOUS_ACTION,
                reason = "test",
                ttlTicks = 10,
            )
            assertTrue(TungstenExecutor.hasActiveSyntheticOutputs)

            TungstenEngine.onClientPaused()

            assertFalse(TungstenExecutor.hasActiveSyntheticOutputs)
            assertEquals(ActiveController.NONE, TungstenExecutor.lastDecision.controller)
            assertTrue(ConflictMonitor.leases.activeLeases().none { it.owner == TungstenEngine.AUTONOMY_LEASE_OWNER })
            // Active goal & plan survive singleplayer pause for seamless resume on unpause
            assertNotNull(TungstenEngine.standaloneTarget)
            assertNotNull(TungstenEngine.currentPlan)
        } finally {
            TungstenEngine.resetForTest()
        }
    }

    @Test
    fun `horizontal break-place step activation enforces vertical envelope`() {
        val waypoint = wp(x = 10, y = 64, z = 10)
        // Same floor and within 2.2 blocks horizontally -> activate
        assertTrue(TungstenEngine.shouldActivateHorizontalStep(9.0, 64.0, 10.5, waypoint))
        // One block step up/down -> activate
        assertTrue(TungstenEngine.shouldActivateHorizontalStep(9.5, 65.0, 10.5, waypoint))
        assertTrue(TungstenEngine.shouldActivateHorizontalStep(9.5, 63.0, 10.5, waypoint))
        // Horizontally right above/below on another ledge (3 blocks away in Y) -> must NOT activate
        assertFalse(TungstenEngine.shouldActivateHorizontalStep(10.5, 67.2, 10.5, waypoint))
        assertFalse(TungstenEngine.shouldActivateHorizontalStep(10.5, 61.0, 10.5, waypoint))
        // Too far horizontally -> must NOT activate
        assertFalse(TungstenEngine.shouldActivateHorizontalStep(7.0, 64.0, 10.5, waypoint))
    }

    @Test
    fun `door raycast match accepts either lower or upper half of the same door`() {
        val lowerPos = BlockPos(5, 64, 5)
        val upperPos = lowerPos.above()
        val lowerState = Blocks.OAK_DOOR.defaultBlockState()
            .setValue(DoorBlock.HALF, DoubleBlockHalf.LOWER)
            .setValue(DoorBlock.OPEN, false)
        val upperState = Blocks.OAK_DOOR.defaultBlockState()
            .setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER)
            .setValue(DoorBlock.OPEN, false)
        val adjacentDoorLower = BlockPos(6, 64, 5)
        val stoneState = Blocks.STONE.defaultBlockState()

        // Targeting lower half, ray hits upper half of SAME door -> match!
        assertTrue(TungstenEngine.doesHitMatchOpenable(upperPos, upperState, lowerPos, lowerPos))
        // Targeting upper half, ray hits lower half of SAME door -> match!
        assertTrue(TungstenEngine.doesHitMatchOpenable(lowerPos, lowerState, upperPos, lowerPos))
        // Ray hits an adjacent door -> must NOT match
        assertFalse(TungstenEngine.doesHitMatchOpenable(adjacentDoorLower, lowerState, lowerPos, lowerPos))
        // Ray hits unrelated wall block -> must NOT match
        assertFalse(TungstenEngine.doesHitMatchOpenable(BlockPos(5, 64, 4), stoneState, lowerPos, lowerPos))
    }

    @Test
    fun `BaritoneService normalizes near goal radius cleanly`() {
        assertEquals(1, BaritoneService.normalizeNearRadius(0))
        assertEquals(1, BaritoneService.normalizeNearRadius(-3))
        assertEquals(3, BaritoneService.normalizeNearRadius(3))
        assertEquals(64, BaritoneService.normalizeNearRadius(500))
    }
}
