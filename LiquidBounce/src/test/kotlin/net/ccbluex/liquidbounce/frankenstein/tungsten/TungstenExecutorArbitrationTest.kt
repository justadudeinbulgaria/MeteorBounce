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

import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneEngineLinks
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneGoal
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleOverrides
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TungstenExecutorArbitrationTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @AfterEach
    fun cleanup() {
        RuleOverrides.setLayer("recovery", emptyMap())
        RuleOverrides.setLayer("awareness", emptyMap())
        TungstenEngine.resetForTest()
    }

    @Test
    fun `combat and aiming arbitration splits mobile strafe from full stationary pause`() {
        assertEquals(
            CombatArbitrationMode.NONE,
            classifyCombatArbitration(emptyList(), isEating = false),
        )
        assertEquals(
            CombatArbitrationMode.CAMERA_LOCK_STRAFE,
            classifyCombatArbitration(listOf("KillAura"), isEating = false),
        )
        assertEquals(
            CombatArbitrationMode.CAMERA_LOCK_STRAFE,
            classifyCombatArbitration(listOf("BowAimbot - Wurst"), isEating = false),
        )
        assertEquals(
            CombatArbitrationMode.FULL_PAUSE,
            classifyCombatArbitration(listOf("HoleSnap"), isEating = false),
        )
        assertEquals(
            CombatArbitrationMode.FULL_PAUSE,
            classifyCombatArbitration(listOf("Surround - Meteor"), isEating = false),
        )
        assertEquals(
            CombatArbitrationMode.FULL_PAUSE,
            classifyCombatArbitration(listOf("KillAura"), isEating = true),
            "Eating must always win FULL_PAUSE even while mobile combat is active",
        )
        assertEquals(
            CombatArbitrationMode.NONE,
            classifyCombatArbitration(listOf("SmartEat", "AutoEat - Meteor", "AutoGap"), isEating = false),
            "Standby eating modules must NOT trigger FULL_PAUSE when isEating == false",
        )
        assertEquals(
            CombatArbitrationMode.FULL_PAUSE,
            classifyCombatArbitration(listOf("SmartEat"), isEating = true),
            "Actively eating food must trigger FULL_PAUSE",
        )
    }

    @Test
    fun `strafe sign matches native PlayerPhysics and ModuleBaritone rotation never self-pauses`() {
        val leftInput = TungstenExecutor.toDirectionalInput(forward = 0, strafe = -1)
        assertTrue(leftInput.left, "Native ControlInput.strafe = -1 must map to left = true")
        assertFalse(leftInput.right)

        val rightInput = TungstenExecutor.toDirectionalInput(forward = 1, strafe = 1)
        assertTrue(rightInput.forwards)
        assertTrue(rightInput.right, "Native ControlInput.strafe = +1 must map to right = true")
        assertFalse(rightInput.left)

        assertFalse(
            BaritoneEngineLinks.shouldPauseForRotationProvider(ModuleBaritone, tungstenGround = true),
            "ModuleBaritone rotations (TungstenExecutor / BoatPilot / ElytraPilot) must NEVER self-pause Baritone",
        )
        assertFalse(
            BaritoneEngineLinks.shouldPauseForRotationProvider(ModuleBaritone, tungstenGround = false),
            "ModuleBaritone rotations must NEVER self-pause Baritone even when BoatPilot/ElytraPilot own movement",
        )
    }

    @Test
    fun `idle safety leaves inputs untouched by default and never triggers render throttling on optional dodge`() {
        val idleDefault = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = false,
            idleProjectileDodge = false,
            incomingProjectileThreat = true,
            hasBlockMovementStep = false,
            baritoneStationaryInteraction = false,
            combatMode = CombatArbitrationMode.NONE,
            arbiterPaused = false,
        )
        assertFalse(idleDefault.shouldOverrideInputs)
        assertFalse(idleDefault.triggersRenderThrottle)
        assertEquals(ActiveController.NONE, idleDefault.controller)

        val idleOptIn = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = false,
            idleProjectileDodge = true,
            incomingProjectileThreat = true,
            hasBlockMovementStep = false,
            baritoneStationaryInteraction = false,
            combatMode = CombatArbitrationMode.CAMERA_LOCK_STRAFE,
            arbiterPaused = false,
        )
        assertTrue(idleOptIn.shouldOverrideInputs)
        assertFalse(idleOptIn.triggersRenderThrottle, "Optional idle dodge must NEVER trigger render throttling")
        assertTrue(idleOptIn.lockYaw)
        assertEquals(ActiveController.MPPI_CONTROLLER, idleOptIn.controller)

        val stationaryBuild = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = true,
            idleProjectileDodge = false,
            incomingProjectileThreat = false,
            hasBlockMovementStep = false,
            baritoneStationaryInteraction = true,
            combatMode = CombatArbitrationMode.NONE,
            arbiterPaused = false,
        )
        assertFalse(stationaryBuild.shouldOverrideInputs)
        assertTrue(stationaryBuild.triggersRenderThrottle)
        assertEquals(ActiveController.YIELD_TO_BARITONE_INTERACTION, stationaryBuild.controller)
    }

    @Test
    fun `TungstenParkour defaults to true and suppresses immediately under SmartRecovery or Awareness overrides`() {
        assertTrue(TungstenEngine.effectiveAllowParkour(userTungstenParkour = true))

        RuleOverrides.setLayer("recovery", mapOf("allowParkour" to { "false" }))
        assertFalse(
            TungstenEngine.effectiveAllowParkour(userTungstenParkour = true),
            "SmartRecovery allowParkour=false override must suppress Tungsten parkour",
        )

        RuleOverrides.setLayer("recovery", emptyMap())
        assertTrue(TungstenEngine.effectiveAllowParkour(userTungstenParkour = true))

        RuleOverrides.setLayer("awareness", mapOf("allowParkour" to { "false" }))
        assertFalse(
            TungstenEngine.effectiveAllowParkour(userTungstenParkour = true),
            "Awareness allowParkour=false override must suppress Tungsten parkour",
        )
    }

    @Test
    fun `sliceGroundCorridor preserves takeoff waypoint segment across parkour gaps`() {
        val wps = listOf(
            PlannedMacroWaypoint(4, 70, 0, MacroMoveType.TRAVERSE, false, emptyList(), null, 0f),
            PlannedMacroWaypoint(5, 70, 0, MacroMoveType.TRAVERSE, false, emptyList(), null, 4f),
            PlannedMacroWaypoint(9, 70, 0, MacroMoveType.PARKOUR, true, emptyList(), null, 18f),
            PlannedMacroWaypoint(10, 70, 0, MacroMoveType.TRAVERSE, false, emptyList(), null, 22f),
        )
        // Once currentWaypointIndex advances to 2 (landing block x=9), the corridor MUST retain wp[1] (x=5.5)
        // so MPPI's arc-progress ribbon covers the active 4-block chasm span (5.5 -> 9.5)!
        val sliced = TungstenEngine.sliceGroundCorridor(wps, currentWaypointIndex = 2, limit = 8)
        assertEquals(9, sliced.size)
        assertEquals(5.5f, sliced[0], 1e-4f)
        assertEquals(70.0f, sliced[1], 1e-4f)
        assertEquals(9.5f, sliced[3], 1e-4f)
        assertEquals(10.5f, sliced[6], 1e-4f)
    }

    @Test
    fun `resolveSprintOverride enables vanilla-legal sprinting on both INPUT and MOVEMENT_TICK sources`() {
        assertEquals(
            true,
            TungstenExecutor.resolveSprintOverride(
                source = SprintEvent.Source.MOVEMENT_TICK,
                wantSprint = true,
                forwards = true,
                canSprintVanilla = true,
            ),
        )
        assertEquals(
            true,
            TungstenExecutor.resolveSprintOverride(
                source = SprintEvent.Source.INPUT,
                wantSprint = true,
                forwards = true,
                canSprintVanilla = true,
            ),
        )
        // Must NEVER force illegal sprint when colliding, sneaking, starving, or strafing without forward
        assertEquals(
            false,
            TungstenExecutor.resolveSprintOverride(
                source = SprintEvent.Source.MOVEMENT_TICK,
                wantSprint = true,
                forwards = false,
                canSprintVanilla = true,
            ),
        )
        assertEquals(
            false,
            TungstenExecutor.resolveSprintOverride(
                source = SprintEvent.Source.MOVEMENT_TICK,
                wantSprint = true,
                forwards = true,
                canSprintVanilla = false,
            ),
        )
        assertEquals(
            false,
            TungstenExecutor.resolveSprintOverride(
                source = SprintEvent.Source.MOVEMENT_TICK,
                wantSprint = false,
                forwards = true,
                canSprintVanilla = true,
            ),
        )
        assertEquals(
            null,
            TungstenExecutor.resolveSprintOverride(
                source = SprintEvent.Source.NETWORK,
                wantSprint = true,
                forwards = true,
                canSprintVanilla = true,
            ),
        )
    }

    @Test
    fun `isGoalSatisfiedAt waits until coasted stop position stays inside target block bullseye`() {
        val target = InterceptedBaritoneTarget(
            process = BaritoneProcess.GOTO,
            kind = MacroGoalKind.EXACT_BLOCK,
            x = 6488,
            y = 200,
            z = 2022,
        )
        // Entering 6488.20 at vx = -0.28 will coast out to 6487.85 (block 6487!) -> MUST NOT complete yet!
        assertFalse(
            TungstenEngine.isGoalSatisfiedAt(
                target = target,
                px = 6488.20,
                py = 200.0,
                pz = 2022.50,
                vx = -0.28,
                vz = 0.0,
            ),
        )
        // Settled near center (6488.45, vx = -0.05 -> stopX = 6488.39) -> completes cleanly inside block 6488!
        assertTrue(
            TungstenEngine.isGoalSatisfiedAt(
                target = target,
                px = 6488.45,
                py = 200.0,
                pz = 2022.50,
                vx = -0.05,
                vz = 0.0,
            ),
        )
    }

    @Test
    fun `resolveMppiCameraTarget keeps pitch untouched on dry ground and releases camera once aligned`() {
        // 1. Already aligned on straight corridor (yawDelta=0, pitchDelta=0) -> null (camera 100% untouched!)
        val aligned = TungstenExecutor.resolveMppiCameraTarget(
            lockYaw = false,
            yawDelta = 0.0f,
            pitchDelta = 0.0f,
            baseYaw = -90.0f,
            basePitch = 8.5f,
            rawPlayerYaw = -90.0f,
            rawPlayerPitch = 8.5f,
            latchedYaw = null,
            gcdStepDeg = 0.15f,
        )
        assertEquals(null, aligned)

        // 2. Turning onto corridor (+12 deg yaw, 0 deg pitch) -> turns yaw smoothly, leaves rawPlayerPitch untouched
        val turning = TungstenExecutor.resolveMppiCameraTarget(
            lockYaw = false,
            yawDelta = 12.0f,
            pitchDelta = 0.0f,
            baseYaw = -102.0f,
            basePitch = 14.0f,
            rawPlayerYaw = -102.0f,
            rawPlayerPitch = 6.25f,
            latchedYaw = null,
            gcdStepDeg = 0.15f,
        )
        kotlin.test.assertNotNull(turning)
        assertEquals(-90.0f, turning.first, 0.2f)
        assertEquals(6.25f, turning.second, 1e-4f)

        // 3. Partial-tick render lag: MPPI says yawDelta=0, but rawPlayerYaw is still 2.2 deg behind latchedYaw -> hold!
        val settling = TungstenExecutor.resolveMppiCameraTarget(
            lockYaw = false,
            yawDelta = 0.0f,
            pitchDelta = 0.0f,
            baseYaw = -90.0f,
            basePitch = 6.25f,
            rawPlayerYaw = -92.2f,
            rawPlayerPitch = 6.25f,
            latchedYaw = -90.0f,
            gcdStepDeg = 0.15f,
        )
        kotlin.test.assertNotNull(settling)
        assertEquals(-90.0f, settling.first, 1e-4f)

        // 4. Once rawPlayerYaw lands within <= 0.45 deg of latchedYaw -> cleanly releases null!
        val settled = TungstenExecutor.resolveMppiCameraTarget(
            lockYaw = false,
            yawDelta = 0.0f,
            pitchDelta = 0.0f,
            baseYaw = -90.0f,
            basePitch = 6.25f,
            rawPlayerYaw = -90.25f,
            rawPlayerPitch = 6.25f,
            latchedYaw = -90.0f,
            gcdStepDeg = 0.15f,
        )
        assertEquals(null, settled)
    }

    @Test
    fun `initial planner budget and blind-corridor guard prevent rough unsimulated starts`() {
        val (initPrimary, initFailure) = TungstenEngine.resolvePlannerTimeoutsMs(isInitialPlan = true, sliceMs = 2.0f)
        assertTrue(initPrimary >= 40.0f, "Initial plan must receive full pre-start budget even when sliceMs=2ms")
        assertTrue(initFailure >= 60.0f)

        val (maintPrimary, maintFailure) = TungstenEngine.resolvePlannerTimeoutsMs(isInitialPlan = false, sliceMs = 2.0f)
        assertEquals(2.0f, maintPrimary, 1e-4f)
        assertEquals(4.0f, maintFailure, 1e-4f)

        assertFalse(
            TungstenEngine.shouldAllowDirectUnplannedStep(horizDist = 12.0, vertDist = 0.0, segmentLethal = false),
            "Must NEVER lurch along a blind straight line when target is > 1.75m away without a MacroPlanner route",
        )
        assertFalse(
            TungstenEngine.shouldAllowDirectUnplannedStep(horizDist = 1.2, vertDist = 0.0, segmentLethal = true),
            "Must NEVER step across a lethal block without a planned route",
        )
        assertTrue(
            TungstenEngine.shouldAllowDirectUnplannedStep(horizDist = 1.2, vertDist = 0.0, segmentLethal = false),
        )
    }

    @Test
    fun `evaluateSegmentLethality allows sneak-backplace lava bridging and ceiling magma`() {
        val air = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.EMPTY, flags = VoxelFlags.REPLACEABLE)
        val stone = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.FULL_CUBE, flags = 0)
        val lava = VoxelArchetypeProfile(
            shapeKind = VoxelShapeKind.EMPTY,
            flags = VoxelFlags.LAVA or VoxelFlags.HAZARD_LETHAL,
        )
        val magma = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.FULL_CUBE, flags = VoxelFlags.HAZARD_LETHAL)

        val bridgeSrc = net.minecraft.core.BlockPos(0, 64, 0)
        val bridgeDest = net.minecraft.core.BlockPos(1, 64, 0)
        val bridgePlace = net.minecraft.core.BlockPos(1, 63, 0)
        assertFalse(
            TungstenEngine.evaluateSegmentLethality(
                src = bridgeSrc,
                dest = bridgeDest,
                minWorldY = -64,
                pendingPlaceSupport = bridgePlace,
                lookupProps = { pos ->
                    when {
                        pos.x == 0 && pos.y == 63 && pos.z == 0 -> stone
                        pos.y <= 63 -> lava
                        pos.y == 66 -> magma
                        else -> air
                    }
                },
            ),
            "Sneak-backplace bridge over surface lava + y+2 ceiling magma must not falsely abort",
        )
    }

    @Test
    fun `evaluateSegmentLethality catches deep open lava drops and powder snow unless shielded`() {
        val air = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.EMPTY, flags = VoxelFlags.REPLACEABLE)
        val stone = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.FULL_CUBE, flags = 0)
        val lava = VoxelArchetypeProfile(
            shapeKind = VoxelShapeKind.EMPTY,
            flags = VoxelFlags.LAVA or VoxelFlags.HAZARD_LETHAL,
        )
        val powderSnow = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.EMPTY, flags = VoxelFlags.POWDER_SNOW)
        val src = net.minecraft.core.BlockPos(0, 64, 0)
        val dest = net.minecraft.core.BlockPos(1, 64, 0)

        assertTrue(
            TungstenEngine.evaluateSegmentLethality(
                src = src,
                dest = dest,
                minWorldY = -64,
                pendingPlaceSupport = null,
                lookupProps = { pos ->
                    when {
                        pos.x == 0 && pos.y == 63 && pos.z == 0 -> stone
                        pos.y <= 58 -> lava
                        else -> air
                    }
                },
            ),
            "Unbridged drop into deep lava at y - 6 must be detected as lethal",
        )
        assertTrue(
            TungstenEngine.evaluateSegmentLethality(
                src = src,
                dest = dest,
                minWorldY = -64,
                pendingPlaceSupport = null,
                lookupProps = { pos ->
                    when {
                        pos.x == 0 && pos.y == 63 && pos.z == 0 -> stone
                        pos.x == 1 && pos.y == 62 && pos.z == 0 -> powderSnow
                        else -> air
                    }
                },
            ),
            "Open drop onto powder snow must be detected as lethal",
        )
        assertFalse(
            TungstenEngine.evaluateSegmentLethality(
                src = src,
                dest = dest,
                minWorldY = -64,
                pendingPlaceSupport = null,
                lookupProps = { pos ->
                    when {
                        pos.y == 63 -> stone
                        pos.y <= 58 -> lava
                        else -> air
                    }
                },
            ),
        )
    }

    @Test
    fun `resolveVehicleHandoffFallback preserves final-mile GOTO goal after BoatPilot collect unless stopped or satisfied`() {
        val gotoGoal = InterceptedBaritoneTarget(
            process = BaritoneProcess.GOTO,
            kind = MacroGoalKind.EXACT_BLOCK,
            x = 9208,
            y = 200,
            z = 2032,
        )
        // Baritone dropped path during boat collect 5.9m short of goal -> promote saved GOTO target!
        assertEquals(
            gotoGoal,
            TungstenEngine.resolveVehicleHandoffFallback(
                polled = null,
                handoffTarget = gotoGoal,
                ticksSinceExplicitStop = 100,
                goalSatisfied = false,
            ),
        )
        // Explicit `.b stop` within 5 ticks -> must NOT resurrect goal
        assertEquals(
            null,
            TungstenEngine.resolveVehicleHandoffFallback(
                polled = null,
                handoffTarget = gotoGoal,
                ticksSinceExplicitStop = 2,
                goalSatisfied = false,
            ),
        )
        // Already at goal -> must NOT resurrect goal
        assertEquals(
            null,
            TungstenEngine.resolveVehicleHandoffFallback(
                polled = null,
                handoffTarget = gotoGoal,
                ticksSinceExplicitStop = 100,
                goalSatisfied = true,
            ),
        )
    }

    @Test
    fun `a target polled from Baritone on the tick after a stop is the stopped task and is not taken`() {
        // The stop landed between two ticks: on the next one Baritone still shows the goal it was told to drop
        assertFalse(TungstenEngine.baritoneTargetIsFresh(ticksSinceExplicitStop = 1))
        // One tick on BaritoneService has read the process again: what it shows now is a new task
        assertTrue(TungstenEngine.baritoneTargetIsFresh(ticksSinceExplicitStop = 2))
        // Never stopped (explicitStopTick starts at -100)
        assertTrue(TungstenEngine.baritoneTargetIsFresh(ticksSinceExplicitStop = 101))
    }

    @Test
    fun `Baritone-absent contract remains intact when Tungsten classes are loaded`() {
        assertFalse(BaritoneService.available)
        assertFalse(BaritoneService.goto(BaritoneGoal.Block(0, 64, 0)))
        assertFalse(TungstenBaritoneInterceptor.isInterceptingInput())
    }
}
