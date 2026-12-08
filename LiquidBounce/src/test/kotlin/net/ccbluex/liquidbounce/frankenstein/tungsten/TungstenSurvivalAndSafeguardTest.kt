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

import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.LeasePriority
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalSupervisor
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Suppress("LongMethod", "TooManyFunctions")
class TungstenSurvivalAndSafeguardTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @AfterEach
    fun cleanup() {
        TungstenEngine.resetForTest()
        ConflictMonitor.leases.clearAll()
    }

    private val air = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.EMPTY, flags = VoxelFlags.REPLACEABLE)
    private val stone = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.FULL_CUBE, flags = VoxelFlags.CAN_PLACE_AGAINST)
    private val water = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.EMPTY, flags = VoxelFlags.WATER)
    private val lava = VoxelArchetypeProfile(
        shapeKind = VoxelShapeKind.EMPTY,
        flags = VoxelFlags.LAVA or VoxelFlags.HAZARD_LETHAL,
    )
    private val magma = VoxelArchetypeProfile(
        shapeKind = VoxelShapeKind.FULL_CUBE,
        flags = VoxelFlags.MAGMA or VoxelFlags.HAZARD_LETHAL,
    )

    @Test
    fun `SURVIVAL_CONTROLLER preempts pathing, runs in manual play, honors survival-only pause, and yields when tripped or eating`() {
        val manualSurvival = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = false,
            idleProjectileDodge = false,
            incomingProjectileThreat = false,
            hasBlockMovementStep = false,
            baritoneStationaryInteraction = false,
            combatMode = CombatArbitrationMode.FULL_PAUSE,
            arbiterPaused = false,
            survivalDirectiveActive = true,
            pauseOwnedOnlyBySurvival = false,
            safeguardTripped = false,
            isEating = false,
        )
        assertTrue(manualSurvival.shouldOverrideInputs)
        assertEquals(ActiveController.SURVIVAL_CONTROLLER, manualSurvival.controller)
        assertFalse(manualSurvival.lockYaw)
        assertFalse(manualSurvival.triggersRenderThrottle)

        assertTrue(SurvivalSupervisor.isPauseOwnedOnlyBySurvival(listOf("survival")))
        assertFalse(SurvivalSupervisor.isPauseOwnedOnlyBySurvival(listOf("survival", "user")))
        assertFalse(SurvivalSupervisor.isPauseOwnedOnlyBySurvival(emptyList()))

        val survivalOnlyPause = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = true,
            idleProjectileDodge = false,
            incomingProjectileThreat = false,
            hasBlockMovementStep = true,
            baritoneStationaryInteraction = false,
            combatMode = CombatArbitrationMode.NONE,
            arbiterPaused = true,
            survivalDirectiveActive = true,
            pauseOwnedOnlyBySurvival = SurvivalSupervisor.isPauseOwnedOnlyBySurvival(listOf("survival")),
            safeguardTripped = false,
            isEating = false,
        )
        assertTrue(survivalOnlyPause.shouldOverrideInputs)
        assertEquals(ActiveController.SURVIVAL_CONTROLLER, survivalOnlyPause.controller)

        val externalPause = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = true,
            idleProjectileDodge = false,
            incomingProjectileThreat = false,
            hasBlockMovementStep = false,
            baritoneStationaryInteraction = false,
            combatMode = CombatArbitrationMode.NONE,
            arbiterPaused = true,
            survivalDirectiveActive = true,
            pauseOwnedOnlyBySurvival = SurvivalSupervisor.isPauseOwnedOnlyBySurvival(listOf("survival", "user")),
            safeguardTripped = false,
            isEating = false,
        )
        assertFalse(externalPause.shouldOverrideInputs)
        assertEquals(ActiveController.NONE, externalPause.controller)

        val eating = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = false,
            idleProjectileDodge = false,
            incomingProjectileThreat = false,
            hasBlockMovementStep = false,
            baritoneStationaryInteraction = false,
            combatMode = CombatArbitrationMode.NONE,
            arbiterPaused = false,
            survivalDirectiveActive = true,
            pauseOwnedOnlyBySurvival = false,
            safeguardTripped = false,
            isEating = true,
        )
        assertFalse(eating.shouldOverrideInputs)
        assertEquals(ActiveController.NONE, eating.controller)

        val tripped = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = true,
            idleProjectileDodge = true,
            incomingProjectileThreat = true,
            hasBlockMovementStep = false,
            baritoneStationaryInteraction = false,
            combatMode = CombatArbitrationMode.NONE,
            arbiterPaused = false,
            survivalDirectiveActive = true,
            pauseOwnedOnlyBySurvival = true,
            safeguardTripped = true,
            isEating = false,
        )
        assertFalse(tripped.shouldOverrideInputs)
        assertEquals(ActiveController.NONE, tripped.controller)
    }

    @Test
    fun `vehicle pilot yield bypasses BoatPilot and grounded ElytraPilot during survival while keeping airborne Elytra glide`() {
        assertTrue(
            TungstenEngine.shouldYieldToVehiclePilot(
                boatPilotControlling = true,
                elytraPilotActive = false,
                playerIsFallFlying = false,
                hasSurvivalDirective = false,
            ),
        )
        assertTrue(
            TungstenEngine.shouldYieldToVehiclePilot(
                boatPilotControlling = false,
                elytraPilotActive = true,
                playerIsFallFlying = false,
                hasSurvivalDirective = false,
            ),
        )
        assertFalse(
            TungstenEngine.shouldYieldToVehiclePilot(
                boatPilotControlling = true,
                elytraPilotActive = false,
                playerIsFallFlying = false,
                hasSurvivalDirective = true,
            ),
        )
        assertFalse(
            TungstenEngine.shouldYieldToVehiclePilot(
                boatPilotControlling = false,
                elytraPilotActive = true,
                playerIsFallFlying = false,
                hasSurvivalDirective = true,
            ),
        )
        assertTrue(
            TungstenEngine.shouldYieldToVehiclePilot(
                boatPilotControlling = false,
                elytraPilotActive = true,
                playerIsFallFlying = true,
                hasSurvivalDirective = true,
            ),
        )
    }

    @Test
    fun `lava escape shore scan finds nearest dry standable shore, never crouches, and gates sprint on allowSprint`() {
        val dryShore = BlockPos(3, 64, 0)
        val magmaBank = BlockPos(1, 64, 0)
        val blockedShore = BlockPos(2, 64, 0)

        val picked = TungstenEngine.findNearestDryShore(
            playerX = 0.5,
            playerY = 64.0,
            playerZ = 0.5,
            lookupProps = { pos ->
                when {
                    pos == magmaBank.below() -> magma
                    pos == blockedShore.below() -> stone
                    pos == blockedShore.above() -> stone
                    pos == dryShore.below() -> stone
                    pos == dryShore || pos == dryShore.above() -> air
                    pos.y <= 64 -> lava
                    else -> air
                }
            },
        )
        assertEquals(dryShore, picked)

        val (inLavaCtrl, inLavaAim) = TungstenEngine.buildLavaEscapeControl(
            playerX = 0.5,
            playerZ = 0.5,
            currentYaw = 0.0f,
            shore = picked,
            inLava = true,
        )
        assertEquals(1, inLavaCtrl.forward)
        assertTrue(inLavaCtrl.jump, "Lava escape must jump-swim / ledge-climb toward shore")
        assertFalse(inLavaCtrl.sneak, "Lava escape must NEVER crouch in place (CI_SNEAK)")
        assertEquals(-90.0f, inLavaAim.first, 0.5f, "Must steer east (+X) toward dry shore at x=3")
        assertTrue(inLavaAim.second < 0.0f, "Pitch should bias upward while swimming out of lava")

        val (drySprintBlocked, _) = TungstenEngine.buildLavaEscapeControl(
            playerX = 0.5,
            playerZ = 0.5,
            currentYaw = 0.0f,
            shore = picked,
            inLava = false,
            allowSprint = false,
        )
        assertFalse(drySprintBlocked.sprint, "Shore escape must honor allowSprint = false when starving/settling")

        val (noShoreCtrl, _) = TungstenEngine.buildLavaEscapeControl(
            playerX = 0.5,
            playerZ = 0.5,
            currentYaw = 45.0f,
            shore = null,
            inLava = true,
        )
        assertEquals(1, noShoreCtrl.forward)
        assertTrue(noShoreCtrl.jump)
        assertFalse(noShoreCtrl.sneak)
    }

    @Test
    fun `blast retreat picks highest-clearance escape direction and surface water finds unobstructed air`() {
        val waypoint = TungstenEngine.selectRetreatWaypoint(
            playerX = 0.5,
            playerY = 64.0,
            playerZ = 0.5,
            threatX = -2.0,
            threatZ = 0.5,
            safeDist = 8.5,
            lookupProps = { pos ->
                when {
                    pos.y == 63 -> stone
                    pos.x == 2 && pos.z in -1..1 && pos.y in 64..65 -> stone
                    else -> air
                }
            },
        )
        val distFromPlayer = hypot(waypoint.x - 0.5, waypoint.z - 0.5)
        assertTrue(distFromPlayer in 9.0..12.5, "Retreat waypoint must be 9..12m away, got $distFromPlayer")
        assertTrue(abs(waypoint.z - 0.5) > 2.0, "Retreat must angle around blocking wall at +X, got z=${waypoint.z}")

        val (retreatCtrl, _) = TungstenEngine.buildDirectRetreatControl(
            playerX = 0.5,
            playerZ = 0.5,
            goalX = waypoint.x,
            goalZ = waypoint.z,
            currentYaw = 0.0f,
            inWater = false,
            horizontalCollision = false,
            allowSprint = true,
        )
        assertEquals(1, retreatCtrl.forward)
        assertTrue(retreatCtrl.sprint)
        assertFalse(retreatCtrl.sneak)

        val surface = TungstenEngine.findNearestAirSurface(
            playerX = 0.5,
            playerY = 64.0,
            playerZ = 0.5,
            lookupProps = { pos ->
                when {
                    pos.y == 67 && pos.x <= 1 -> stone
                    pos.y >= 67 && pos.x >= 2 -> air
                    else -> water
                }
            },
        )
        assertEquals(BlockPos(2, 67, 0), surface)

        val (surfaceCtrl, surfaceAim) = TungstenEngine.buildSurfaceWaterFallbackControl(
            playerX = 0.5,
            playerZ = 0.5,
            currentYaw = 0.0f,
            surfaceTarget = surface,
        )
        assertEquals(1, surfaceCtrl.forward)
        assertTrue(surfaceCtrl.jump)
        assertFalse(surfaceCtrl.sneak)
        assertTrue(surfaceAim.second < -20.0f, "Drown surface fallback must bias pitch upward")
    }

    @Test
    fun `TungstenLoopSafeguard enforces finite kinematics, 2-tick staleness, 3-failure breaker, and respawn clock regression safety`() {
        val guard = TungstenLoopSafeguard()

        assertTrue(
            guard.isFiniteKinematics(
                x = 1.0,
                y = 64.0,
                z = 2.0,
                vx = 0.1,
                vy = -0.08,
                vz = 0.0,
                yaw = 90.0f,
                pitch = -15.0f,
            ),
        )
        assertFalse(
            guard.isFiniteKinematics(
                x = Double.NaN,
                y = 64.0,
                z = 2.0,
                vx = 0.0,
                vy = 0.0,
                vz = 0.0,
                yaw = 0.0f,
                pitch = 0.0f,
            ),
        )
        assertFalse(
            guard.isFiniteKinematics(
                x = 1.0,
                y = Double.POSITIVE_INFINITY,
                z = 2.0,
                vx = 0.0,
                vy = 0.0,
                vz = 0.0,
                yaw = 0.0f,
                pitch = 0.0f,
            ),
        )
        assertFalse(
            guard.isFiniteKinematics(
                x = 1.0,
                y = 64.0,
                z = 2.0,
                vx = 0.0,
                vy = 0.0,
                vz = 0.0,
                yaw = Float.NaN,
                pitch = 0.0f,
            ),
        )
        assertFalse(TungstenLoopSafeguard.isFiniteControl(Float.NaN, 0.0f))

        // 2-tick stale-input watchdog
        guard.recordHealthyTick(10L)
        assertFalse(guard.isStale(currentTick = 12L, hasActiveOverride = true))
        assertTrue(guard.isStale(currentTick = 13L, hasActiveOverride = true))
        assertFalse(guard.isStale(currentTick = 100L, hasActiveOverride = false))

        // 3 consecutive failures open circuit breaker for 100 ticks with single notification
        assertFalse(guard.onLoopFailure(reason = "err1", currentTick = 20L, nowMs = 1000L))
        assertFalse(guard.onLoopFailure(reason = "err2", currentTick = 21L, nowMs = 1050L))
        assertTrue(guard.onLoopFailure(reason = "err3", currentTick = 22L, nowMs = 1100L))
        assertFalse(guard.canAttemptTick(22L))
        assertFalse(guard.canAttemptTick(121L))
        assertTrue(guard.canAttemptTick(122L), "Circuit must half-open at tick + 100")
        assertFalse(guard.onLoopFailure(reason = "err4", currentTick = 72L, nowMs = 3600L))

        guard.recordHealthyTick(172L)
        assertFalse(guard.snapshot(172L).tripped)
        assertEquals(0, guard.snapshot(172L).consecutiveFailures)

        // Same-dimension respawn resets player.tickCount from 5000 back to 0:
        // neither circuit cooldown nor staleness may get stuck in the past/future!
        guard.recordHealthyTick(4999L)
        assertTrue(guard.onLoopFailure(reason = "fatal", currentTick = 5000L, nowMs = 5000L, fatal = true))
        assertFalse(guard.canAttemptTick(0L))
        assertEquals(
            TungstenLoopSafeguard.CIRCUIT_OPEN_TICKS,
            guard.snapshot(0L).circuitRemainingTicks,
            "Respawn clock regression must clamp remaining cooldown to <= 100 ticks",
        )
        assertTrue(guard.canAttemptTick(100L), "Must half-open after 100 respawn ticks, not 5100!")
        assertFalse(guard.isStale(currentTick = 2L, hasActiveOverride = true))
        assertTrue(guard.isStale(currentTick = 3L, hasActiveOverride = true))
    }

    @Test
    fun `NaN control output accumulates to 3-failure breaker, clears activeDirective, and denied survival lease yields cleanly`() {
        val survivalDecision = TickExecutionDecision(
            shouldOverrideInputs = true,
            controller = ActiveController.SURVIVAL_CONTROLLER,
            lockYaw = false,
            triggersRenderThrottle = false,
        )
        val goodCtrl = NativeControlInput(
            forward = 1,
            strafe = 0,
            jump = true,
            sneak = false,
            sprint = false,
            paddleLeft = false,
            paddleRight = false,
            boost = false,
            yawDelta = 0.0f,
            pitchDelta = 0.0f,
        )

        // 1. Valid shore escape sets activeModeLabel = SURVIVAL_SHORE_ESCAPE
        TungstenSurvivalBridge.publishDirective(SurvivalDirective.EscapeLava(issuedTick = 1L))
        TungstenEngine.publishValidatedSurvivalStep(
            decision = survivalDecision,
            control = goodCtrl,
            baseYaw = 0.0f,
            basePitch = 0.0f,
            inWater = false,
            overrideAim = -90.0f to -12.0f,
            clientTick = 1L,
            modeLabel = "SURVIVAL_SHORE_ESCAPE",
        )
        assertTrue(TungstenSurvivalBridge.isSurvivalSteeringActive)
        assertEquals("SURVIVAL_SHORE_ESCAPE", TungstenEngine.activeModeLabel())

        // 2. Denied EMERGENCY_SURVIVAL lease (held by "survival" fallback/dismount) forces clean yield!
        ConflictMonitor.leases.acquireAll(
            resources = listOf(ConflictMonitor.Resource.MOVEMENT, ConflictMonitor.Resource.ROTATION),
            owner = SurvivalSupervisor.LEASE_OWNER,
            priority = LeasePriority.EMERGENCY_SURVIVAL,
            reason = "dismount",
            ttlTicks = 5,
            nowTick = 2L,
        )
        assertFalse(TungstenEngine.tryAcquireSurvivalSteeringLease(reason = "EscapeLava", nowTick = 2L))
        assertFalse(TungstenSurvivalBridge.isSurvivalSteeringActive)
        assertEquals(ActiveController.NONE, TungstenExecutor.lastDecision.controller)
        assertFalse(TungstenExecutor.hasActiveSyntheticOutputs)
        ConflictMonitor.leases.releaseOwner(SurvivalSupervisor.LEASE_OWNER)

        // 3. Repeated NaN control outputs MUST NOT be wiped by finishTickIfHealthy -> trips circuit on 3rd failure!
        //    AND emergencyFailSafeReset MUST directly clear TungstenSurvivalBridge.activeDirective!
        val badCtrl = goodCtrl.copy(yawDelta = Float.NaN)
        for (tick in 10L..12L) {
            TungstenSurvivalBridge.publishDirective(SurvivalDirective.EscapeLava(issuedTick = tick))
            val tripsBefore = TungstenEngine.safeguardSnapshot().totalTrips
            TungstenEngine.publishValidatedSurvivalStep(
                decision = survivalDecision,
                control = badCtrl,
                baseYaw = 0.0f,
                basePitch = 0.0f,
                inWater = false,
                overrideAim = null,
                clientTick = tick,
            )
            TungstenEngine.finishTickIfHealthy(clientTick = tick, tripsBefore = tripsBefore)
            assertNull(
                TungstenSurvivalBridge.activeDirective,
                "emergencyFailSafeReset must directly clear broken activeDirective on tick $tick",
            )
            assertFalse(TungstenSurvivalBridge.isSurvivalSteeringActive)
        }
        assertTrue(TungstenEngine.safeguardSnapshot().tripped, "3 consecutive NaN outputs must open circuit breaker")
        assertEquals(3, TungstenEngine.safeguardSnapshot().consecutiveFailures)
        assertTrue(TungstenSurvivalBridge.isSafeguardTripped)
    }

    @Test
    fun `executor stale-input watchdog zeroes outputs, releases leases, and clears directive`() {
        TungstenEngine.resetForTest()
        TungstenSurvivalBridge.publishDirective(SurvivalDirective.SurfaceWater(issuedTick = 10L))
        assertTrue(TungstenEngine.tryAcquireSurvivalSteeringLease(reason = "SurfaceWater", nowTick = 10L))

        val decision = TickExecutionDecision(
            shouldOverrideInputs = true,
            controller = ActiveController.SURVIVAL_CONTROLLER,
            lockYaw = false,
            triggersRenderThrottle = false,
        )
        val ctrl = NativeControlInput(
            forward = 1,
            strafe = 0,
            jump = true,
            sneak = false,
            sprint = false,
            paddleLeft = false,
            paddleRight = false,
            boost = false,
            yawDelta = 0.0f,
            pitchDelta = 0.0f,
        )
        TungstenEngine.recordHealthyTickForTest(10L)
        TungstenExecutor.publishMppiStep(
            decision = decision,
            control = ctrl,
            baseYaw = 0.0f,
            basePitch = 0.0f,
            overrideAim = 0.0f to -45.0f,
        )
        assertTrue(TungstenExecutor.hasActiveSyntheticOutputs)
        assertFalse(TungstenEngine.checkExecutorWatchdog(currentTick = 12L, nowMs = 1000L))
        assertTrue(TungstenEngine.checkExecutorWatchdog(currentTick = 13L, nowMs = 1150L))
        assertFalse(TungstenExecutor.hasActiveSyntheticOutputs)
        assertEquals(ActiveController.NONE, TungstenExecutor.lastDecision.controller)
        assertNull(TungstenSurvivalBridge.activeDirective)
        assertNull(ConflictMonitor.leases.holderOf(ConflictMonitor.Resource.MOVEMENT, nowTick = 13L))
        assertNull(ConflictMonitor.leases.holderOf(ConflictMonitor.Resource.ROTATION, nowTick = 13L))
        assertEquals("stale input watchdog", TungstenEngine.safeguardSnapshot().lastFailureReason)
    }
}
