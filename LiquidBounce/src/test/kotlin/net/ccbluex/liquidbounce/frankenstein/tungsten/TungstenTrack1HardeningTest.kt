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
import net.ccbluex.liquidbounce.frankenstein.anticheat.AdaptStrictness
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.boat.BoatBaritoneBridge
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.minecraft.core.BlockPos
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.DoorBlock
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Suppress("LongMethod", "TooManyFunctions", "LargeClass")
class TungstenTrack1HardeningTest {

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
    }

    private val air = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.EMPTY, flags = VoxelFlags.REPLACEABLE)
    private val stone = VoxelArchetypeProfile(
        shapeKind = VoxelShapeKind.FULL_CUBE,
        flags = VoxelFlags.CAN_PLACE_AGAINST,
        breakTicks = 8.0f,
    )

    // ---------------------------------------------------------------- Fix 1: Anti-Cheat-Safe Execution

    @Test
    fun `Fix 1 settling suppresses sprint and door auto-open gates on lockYaw and settling`() {
        assertEquals(
            false,
            TungstenExecutor.resolveSprintOverride(
                source = SprintEvent.Source.MOVEMENT_TICK,
                wantSprint = true,
                forwards = true,
                canSprintVanilla = true,
                isSettling = true,
            ),
        )
        assertEquals(
            false,
            TungstenExecutor.resolveSprintOverride(
                source = SprintEvent.Source.INPUT,
                wantSprint = true,
                forwards = true,
                canSprintVanilla = true,
                isSettling = true,
            ),
        )
        assertEquals(
            null,
            TungstenExecutor.resolveSprintOverride(
                source = SprintEvent.Source.NETWORK,
                wantSprint = true,
                forwards = true,
                canSprintVanilla = true,
                isSettling = true,
            ),
        )
        assertEquals(
            true,
            TungstenExecutor.resolveSprintOverride(
                source = SprintEvent.Source.MOVEMENT_TICK,
                wantSprint = true,
                forwards = true,
                canSprintVanilla = true,
                isSettling = false,
            ),
        )

        assertTrue(TungstenEngine.shouldAttemptDoorAutoOpen(lockYaw = false, isSettling = false, isShiftKeyDown = false))
        assertFalse(TungstenEngine.shouldAttemptDoorAutoOpen(lockYaw = true, isSettling = false, isShiftKeyDown = false))
        assertFalse(TungstenEngine.shouldAttemptDoorAutoOpen(lockYaw = false, isSettling = true, isShiftKeyDown = false))
        assertFalse(TungstenEngine.shouldAttemptDoorAutoOpen(lockYaw = false, isSettling = false, isShiftKeyDown = true))
    }

    @Test
    fun `Fix 1 Active Adapt attaches linear smoother to RotationTarget and steps smoothly without NaN`() {
        val snapTarget = TungstenExecutor.buildRotationTarget(
            yaw = 120.0f,
            pitch = 40.0f,
            smoothRotations = false,
        )
        assertTrue(snapTarget.processors.isEmpty())
        val snapped = snapTarget.towards(Rotation(0.0f, 0.0f), isResetting = false)
        assertEquals(120.0f, snapped.yaw, 1e-4f)
        assertEquals(40.0f, snapped.pitch, 1e-4f)

        val smoothBalanced = TungstenExecutor.buildRotationTarget(
            yaw = 120.0f,
            pitch = 40.0f,
            smoothRotations = true,
            strictness = AdaptStrictness.BALANCED,
        )
        assertEquals(1, smoothBalanced.processors.size)
        val step1 = smoothBalanced.towards(Rotation(0.0f, 0.0f), isResetting = false)
        assertTrue(step1.yaw in 1.0f..42.1f, "Smooth step must turn incrementally, got yaw=${step1.yaw}")
        assertTrue(step1.pitch in 1.0f..34.1f, "Smooth step must turn incrementally, got pitch=${step1.pitch}")

        val smoothConservative = TungstenExecutor.buildRotationTarget(
            yaw = 120.0f,
            pitch = 40.0f,
            smoothRotations = true,
            strictness = AdaptStrictness.CONSERVATIVE,
        )
        val conservativeStep = smoothConservative.towards(Rotation(0.0f, 0.0f), isResetting = false)
        assertTrue(conservativeStep.yaw <= 28.1f, "Conservative strictness must cap turn tighter")
        assertTrue(conservativeStep.yaw < step1.yaw)

        // Zero-delta must never produce NaN or throw
        val alreadyThere = smoothBalanced.towards(Rotation(120.0f, 40.0f), isResetting = false)
        assertTrue(alreadyThere.yaw.isFinite() && alreadyThere.pitch.isFinite())
        assertEquals(120.0f, alreadyThere.yaw, 1e-3f)
        assertEquals(40.0f, alreadyThere.pitch, 1e-3f)
    }

    @Test
    fun `Fix 1 click rotation alignment verifies both current and server rotations`() {
        assertTrue(
            TungstenEngine.isClickRotationAligned(
                curYaw = -90.0f,
                curPitch = 45.0f,
                serverYaw = -88.0f,
                serverPitch = 44.0f,
                targetYaw = -90.0f,
                targetPitch = 45.0f,
                checkServerRotation = true,
            ),
        )
        // Client rotated this tick, server still 30 degrees behind -> must defer click!
        assertFalse(
            TungstenEngine.isClickRotationAligned(
                curYaw = -90.0f,
                curPitch = 45.0f,
                serverYaw = -120.0f,
                serverPitch = 45.0f,
                targetYaw = -90.0f,
                targetPitch = 45.0f,
                checkServerRotation = true,
            ),
        )
    }

    // ---------------------------------------------------------------- Fix 2: Sneak-Bridge & Cooldown

    @Test
    fun `Fix 2 selectSupportFace rejects back-faces, coplanar faces, and occluded LOS`() {
        val target = BlockPos(3, 63, 0)
        val srcBelow = BlockPos(2, 63, 0)

        // Coplanar eye on x = 3.0 plane (visDot == 0.0) must be rejected
        assertNull(
            selectSupportFace(
                target = target,
                eye = Vec3(3.0, 65.27, 0.5),
                preferredSupportPos = srcBelow,
                preferTopFace = false,
                canPlaceAgainst = { it == srcBelow },
            ),
        )
        // Back-face eye at x = 2.92 (visDot == -0.08) must be rejected
        assertNull(
            selectSupportFace(
                target = target,
                eye = Vec3(2.92, 65.27, 0.5),
                preferredSupportPos = srcBelow,
                preferTopFace = false,
                canPlaceAgainst = { it == srcBelow },
            ),
        )
        // Front-facing sneak rim overhang at x = 3.15 (visDot == +0.15) accepted when LOS clear
        val visible = selectSupportFace(
            target = target,
            eye = Vec3(3.15, 65.27, 0.5),
            preferredSupportPos = srcBelow,
            preferTopFace = false,
            canPlaceAgainst = { it == srcBelow },
            hasLineOfSight = { _, _, _ -> true },
        )
        assertNotNull(visible)
        assertEquals(srcBelow, visible.supportPos)

        // Same front-facing candidate rejected when LOS is blocked
        assertNull(
            selectSupportFace(
                target = target,
                eye = Vec3(3.15, 65.27, 0.5),
                preferredSupportPos = srcBelow,
                preferTopFace = false,
                canPlaceAgainst = { it == srcBelow },
                hasLineOfSight = { _, _, _ -> false },
            ),
        )
    }

    @Test
    fun `Fix 2 PlaceCooldownTracker enforces 3-tick RTT cooldown and missing support defers without refusal`() {
        val cooldown = PlaceCooldownTracker(cooldownTicks = 3)
        assertFalse(cooldown.isCoolingDown(currentTick = 10))
        cooldown.recordPlacement(currentTick = 10)
        assertTrue(cooldown.isCoolingDown(currentTick = 10))
        assertTrue(cooldown.isCoolingDown(currentTick = 11))
        assertTrue(cooldown.isCoolingDown(currentTick = 12))
        assertFalse(cooldown.isCoolingDown(currentTick = 13))

        var refused = false
        val step = BlockMovementStep.TraverseBreakPlace(
            src = BlockPos(2, 64, 0),
            dest = BlockPos(3, 64, 0),
            toBreak = emptyList(),
            placeTarget = BlockPos(3, 63, 0),
            maxPlaceTicks = 2,
            onRefusePlace = { _, _ -> refused = true },
        )
        // Still before 0.52 overhang (feetX = 2.95 -> alongStep = 0.45): keeps creeping without emitting placeTarget
        val creeping = step.tick(
            MovementSensor(
                feetX = 2.95,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = true,
                segmentLethal = false,
                lookupProps = { air },
            ),
        )
        assertNull(creeping.placeTarget)
        assertEquals(3.15, creeping.moveToX!!, 1e-4)

        // Past rim (feetX = 3.12): deferring when findSupportFace==null or cooling down must NOT poison refusals
        repeat(5) {
            val cmd = step.tick(
                MovementSensor(
                    feetX = 3.12,
                    feetY = 64.0,
                    feetZ = 0.5,
                    onGround = true,
                    crouchingPose = true,
                    segmentLethal = false,
                    lookupProps = { air },
                ),
            )
            assertEquals(BlockPos(3, 63, 0), cmd.placeTarget)
            step.onPlaceDeferred()
        }
        assertFalse(refused)
    }

    // ---------------------------------------------------------------- Fix 3: Tool-Aware Mining & Water/Climbable

    @Test
    fun `Fix 3 tool-aware break ticks reflect tools, Efficiency, Haste, Mining Fatigue, and scale step timeout`() {
        val obsidianBare = estimateVanillaBreakTicks(
            hardness = 50.0f,
            requiresCorrectTool = true,
            toolSpeed = 1.0f,
            isCorrectTool = false,
        )
        val obsidianDiamond = estimateVanillaBreakTicks(
            hardness = 50.0f,
            requiresCorrectTool = true,
            toolSpeed = 8.0f,
            isCorrectTool = true,
        )
        val obsidianEff5 = estimateVanillaBreakTicks(
            hardness = 50.0f,
            requiresCorrectTool = true,
            toolSpeed = 8.0f,
            isCorrectTool = true,
            efficiencyLevel = 5,
        )
        val stonePlain = estimateVanillaBreakTicks(
            hardness = 1.5f,
            requiresCorrectTool = true,
            toolSpeed = 8.0f,
            isCorrectTool = true,
        )
        val stoneHaste2 = estimateVanillaBreakTicks(
            hardness = 1.5f,
            requiresCorrectTool = true,
            toolSpeed = 8.0f,
            isCorrectTool = true,
            hasteAmp = 1,
        )
        val stoneFatigue3 = estimateVanillaBreakTicks(
            hardness = 1.5f,
            requiresCorrectTool = true,
            toolSpeed = 8.0f,
            isCorrectTool = true,
            miningFatigueAmp = 2,
        )

        assertEquals(5000.0f, obsidianBare, 1e-2f)
        assertEquals(188.0f, obsidianDiamond, 1e-2f)
        assertTrue(obsidianEff5 < 50.0f, "Eff V diamond pickaxe breaks obsidian in ~45 ticks, got $obsidianEff5")
        assertTrue(stoneHaste2 < stonePlain)
        assertTrue(stoneFatigue3 > stonePlain * 100.0f)
        assertFalse(
            estimateVanillaBreakTicks(
                hardness = -1.0f,
                requiresCorrectTool = true,
                toolSpeed = 8.0f,
                isCorrectTool = true,
            ).isFinite(),
        )

        // Step timeout scales well past 160 ticks for obsidian with plain diamond pickaxe!
        assertTrue(computeStepTimeoutTicks(obsidianDiamond) > 300)
        assertEquals(BlockMovementStep.DEFAULT_STEP_TIMEOUT_TICKS, computeStepTimeoutTicks(stonePlain))

        // Registry updates obsidian breakTicks when hotbar tools change while staying < 512 archetypes
        val registry = VoxelArchetypeRegistry()
        registry.ensureAllRegistered()
        val bareObsidianTicks = registry.propsOf(Blocks.OBSIDIAN.defaultBlockState()).breakTicks
        assertTrue(bareObsidianTicks > 250.0f, "Bare-hand obsidian must NOT be capped at 60f, got $bareObsidianTicks")

        val genBefore = registry.rebuildGeneration
        assertTrue(
            registry.syncMiningProfile(
                MiningToolProfile(tools = setOf(MiningToolEntry(Items.DIAMOND_PICKAXE, efficiencyLevel = 5))),
            ),
        )
        assertTrue(registry.rebuildGeneration > genBefore)
        val eff5ObsidianTicks = registry.propsOf(Blocks.OBSIDIAN.defaultBlockState()).breakTicks
        assertTrue(eff5ObsidianTicks < bareObsidianTicks)
        assertTrue(registry.archetypeCount in 16..511, "Expected < 512 archetypes, got ${registry.archetypeCount}")
    }

    @Test
    fun `Fix 3 BreakRefusalTable blacklists protected blocks and steps complete in water or on climbables`() {
        val refusals = BreakRefusalTable()
        val protectedPos = BlockPos(5, 64, 5)
        assertFalse(refusals.isRefused(protectedPos, nowMs = 1000L))
        refusals.refuseForMs(protectedPos, durationMs = 60_000L, nowMs = 1000L)
        assertTrue(refusals.isRefused(protectedPos, nowMs = 30_000L))
        assertEquals(setOf(protectedPos), refusals.activePositions(nowMs = 30_000L))
        val expired = refusals.drainExpired(nowMs = 62_000L)
        assertEquals(listOf(protectedPos), expired)
        assertFalse(refusals.isRefused(protectedPos, nowMs = 62_000L))

        var refusedBreakPos: BlockPos? = null
        val breakStep = BlockMovementStep.TraverseBreakPlace(
            src = BlockPos(0, 64, 0),
            dest = BlockPos(1, 64, 0),
            toBreak = listOf(BlockPos(1, 64, 0)),
            placeTarget = null,
            maxBreakTicksPerBlock = 2,
            onRefuseBreak = { pos, _ -> refusedBreakPos = pos },
        )
        // Deferred ticks (aiming / settling) must not trigger break refusal
        repeat(3) {
            val cmd = breakStep.tick(
                MovementSensor(
                    feetX = 0.5,
                    feetY = 64.0,
                    feetZ = 0.5,
                    onGround = true,
                    crouchingPose = false,
                    segmentLethal = false,
                    lookupProps = { pos -> if (pos == BlockPos(1, 64, 0)) stone else air },
                ),
            )
            assertEquals(BlockPos(1, 64, 0), cmd.breakTarget)
            breakStep.onBreakDeferred()
        }
        assertNull(refusedBreakPos)
        // Real un-deferred break ticks exceeding limit blacklist the block and abort
        var lastStatus = MovementStepStatus.RUNNING
        repeat(3) {
            lastStatus = breakStep.tick(
                MovementSensor(
                    feetX = 0.5,
                    feetY = 64.0,
                    feetZ = 0.5,
                    onGround = true,
                    crouchingPose = false,
                    segmentLethal = false,
                    lookupProps = { pos -> if (pos == BlockPos(1, 64, 0)) stone else air },
                ),
            ).status
        }
        assertEquals(MovementStepStatus.ABORTED_REPLAN, lastStatus)
        assertEquals(BlockPos(1, 64, 0), refusedBreakPos)

        // Water and climbable completion in TraverseBreakPlace + isGoalReached
        val waterStep = BlockMovementStep.TraverseBreakPlace(
            src = BlockPos(0, 64, 0),
            dest = BlockPos(1, 64, 0),
            toBreak = emptyList(),
            placeTarget = null,
        )
        val airborne = waterStep.tick(
            MovementSensor(
                feetX = 1.5,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = false,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { air },
                inWater = false,
                onClimbable = false,
            ),
        )
        assertEquals(MovementStepStatus.RUNNING, airborne.status)

        val inWaterDone = waterStep.tick(
            MovementSensor(
                feetX = 1.5,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = false,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { air },
                inWater = true,
                onClimbable = false,
            ),
        )
        assertEquals(MovementStepStatus.COMPLETED, inWaterDone.status)

        val ladderStep = BlockMovementStep.TraverseBreakPlace(
            src = BlockPos(0, 64, 0),
            dest = BlockPos(1, 64, 0),
            toBreak = emptyList(),
            placeTarget = null,
        )
        val onLadderDone = ladderStep.tick(
            MovementSensor(
                feetX = 1.5,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = false,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { air },
                inWater = false,
                onClimbable = true,
            ),
        )
        assertEquals(MovementStepStatus.COMPLETED, onLadderDone.status)

        val target = InterceptedBaritoneTarget(
            process = BaritoneProcess.GOTO,
            kind = MacroGoalKind.EXACT_BLOCK,
            x = 1,
            y = 64,
            z = 0,
        )
        assertFalse(
            TungstenEngine.isGoalReached(
                target = target,
                px = 1.5,
                py = 64.0,
                pz = 0.5,
                vx = 0.0,
                vz = 0.0,
                onGround = false,
                inWater = false,
                onClimbable = false,
            ),
        )
        assertTrue(
            TungstenEngine.isGoalReached(
                target = target,
                px = 1.5,
                py = 64.0,
                pz = 0.5,
                vx = 0.0,
                vz = 0.0,
                onGround = false,
                inWater = false,
                onClimbable = true,
            ),
        )
        assertTrue(
            TungstenEngine.isGoalReached(
                target = target,
                px = 1.5,
                py = 64.0,
                pz = 0.5,
                vx = 0.0,
                vz = 0.0,
                onGround = false,
                inWater = true,
                onClimbable = false,
            ),
        )
    }

    // ---------------------------------------------------------------- Fix 4: Slabs & Doors/Gates/Trapdoors

    @Test
    fun `Fix 4 closed doors, gates, and trapdoors stay non-empty and OpenRefusalTable backs off on locked doors`() {
        val registry = VoxelArchetypeRegistry()
        registry.ensureAllRegistered()

        val closedOakDoor = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, false)
        val closedIronDoor = Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, false)
        val closedOakTrapdoor = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, false)
        val openOakTrapdoor = Blocks.OAK_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, true)
        val closedIronTrapdoor = Blocks.IRON_TRAPDOOR.defaultBlockState().setValue(TrapDoorBlock.OPEN, false)
        val closedGate = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, false)

        assertTrue(registry.propsOf(closedOakDoor).shapeKind != VoxelShapeKind.EMPTY)
        assertTrue(registry.propsOf(closedIronDoor).shapeKind != VoxelShapeKind.EMPTY)
        assertTrue(registry.propsOf(closedGate).shapeKind != VoxelShapeKind.EMPTY)
        assertTrue(TungstenEngine.isClosedHandOpenable(closedOakDoor))
        assertFalse(TungstenEngine.isClosedHandOpenable(closedIronDoor))
        assertTrue(TungstenEngine.isClosedHandOpenable(closedOakTrapdoor))
        assertFalse(TungstenEngine.isClosedHandOpenable(openOakTrapdoor))
        assertFalse(TungstenEngine.isClosedHandOpenable(closedIronTrapdoor))

        val openTable = OpenRefusalTable(cooldownTicks = 6, maxAttempts = 3, refusalMs = 60_000L)
        val doorPos = BlockPos(10, 64, 10)
        assertEquals(OpenAttemptOutcome.CLICK_ALLOWED, openTable.recordAttempt(doorPos, currentTick = 0, nowMs = 1000L))
        assertEquals(OpenAttemptOutcome.ON_COOLDOWN, openTable.recordAttempt(doorPos, currentTick = 3, nowMs = 1150L))
        assertEquals(OpenAttemptOutcome.CLICK_ALLOWED, openTable.recordAttempt(doorPos, currentTick = 6, nowMs = 1300L))
        assertEquals(OpenAttemptOutcome.CLICK_ALLOWED, openTable.recordAttempt(doorPos, currentTick = 12, nowMs = 1600L))
        // After 3 clicks and full cooldown with door still locked -> REFUSED for 60s!
        assertEquals(OpenAttemptOutcome.REFUSED, openTable.recordAttempt(doorPos, currentTick = 18, nowMs = 1900L))
        assertTrue(openTable.isRefused(doorPos, nowMs = 30_000L))
        assertFalse(openTable.canAttemptOpen(doorPos, currentTick = 200, nowMs = 30_000L))
        // Expires after 60s
        assertFalse(openTable.isRefused(doorPos, nowMs = 62_000L))
    }

    // ---------------------------------------------------------------- Fix 5: Dual-Controller & Interceptor

    @Test
    fun `Fix 5 NO_ROUTE fallback suppresses executor inputs, standalone expires, and interceptor honors GoalNear radius`() {
        val yielded = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = true,
            idleProjectileDodge = false,
            incomingProjectileThreat = false,
            hasBlockMovementStep = false,
            baritoneStationaryInteraction = false,
            combatMode = CombatArbitrationMode.NONE,
            arbiterPaused = false,
            yieldingNoRouteFallback = true,
        )
        assertFalse(yielded.shouldOverrideInputs)
        assertEquals(ActiveController.NONE, yielded.controller)

        assertFalse(
            TungstenEngine.shouldExpireStandaloneTarget(
                hasStandaloneTarget = true,
                hasCurrentPlan = false,
                hasActiveStep = false,
                noRouteTicks = TungstenEngine.STANDALONE_NO_ROUTE_MAX_TICKS - 1,
                stalledTicks = 0,
            ),
        )
        assertTrue(
            TungstenEngine.shouldExpireStandaloneTarget(
                hasStandaloneTarget = true,
                hasCurrentPlan = false,
                hasActiveStep = false,
                noRouteTicks = TungstenEngine.STANDALONE_NO_ROUTE_MAX_TICKS,
                stalledTicks = 0,
            ),
        )
        assertTrue(
            TungstenEngine.shouldExpireStandaloneTarget(
                hasStandaloneTarget = true,
                hasCurrentPlan = true,
                hasActiveStep = false,
                noRouteTicks = 0,
                stalledTicks = TungstenEngine.STANDALONE_STALL_MAX_TICKS,
            ),
        )
        assertFalse(
            TungstenEngine.shouldExpireStandaloneTarget(
                hasStandaloneTarget = true,
                hasCurrentPlan = true,
                hasActiveStep = true,
                noRouteTicks = 0,
                stalledTicks = TungstenEngine.STANDALONE_STALL_MAX_TICKS + 50,
            ),
        )

        // Exact GoalNear radius recovery without reflection
        for (expectedRadius in listOf(0, 1, 2, 3, 5, 10, 25, 64)) {
            assertEquals(
                expectedRadius,
                TungstenBaritoneInterceptor.resolveGoalNearRadius { offset -> offset <= expectedRadius },
            )
        }

        // Composite path tail minor jitter preserves current plan; large shift resets it
        val tailA = InterceptedBaritoneTarget(
            process = BaritoneProcess.MINE,
            kind = MacroGoalKind.EXACT_BLOCK,
            x = 100,
            y = 64,
            z = 0,
            mode = InterceptedTargetMode.COMPOSITE_PATH_TAIL,
        )
        val tailJitter = tailA.copy(x = 102, z = 1)
        val tailFar = tailA.copy(x = 120, z = 0)
        assertFalse(TungstenEngine.shouldResetPlanForTargetChange(tailA, tailJitter, hasCurrentPlan = true))
        assertTrue(TungstenEngine.shouldResetPlanForTargetChange(tailA, tailFar, hasCurrentPlan = true))

        // Widened realistic mining reach (3.8m)
        assertTrue(TungstenBaritoneInterceptor.isWithinMiningGoalReachSq(0.8, 65.62, 0.5, BlockPos(4, 65, 0)))
        assertFalse(TungstenBaritoneInterceptor.isWithinMiningGoalReachSq(0.5, 65.62, 0.5, BlockPos(4, 65, 0)))
        assertFalse(TungstenBaritoneInterceptor.isWithinMiningGoalReachSq(0.5, 65.62, 0.5, BlockPos(5, 65, 0)))
    }

    // ---------------------------------------------------------------- Fix 6: Physics-Snapshot & Water Pitch

    @Test
    fun `Fix 6 sprint eligibility, Slowness modifier, water pitch steering, and ABI jumpCooldown plus eyeHeight`() {
        assertTrue(TungstenEngine.isVanillaSprintEligible(foodLevel = 7, mayFly = false, hasBlindness = false))
        assertFalse(TungstenEngine.isVanillaSprintEligible(foodLevel = 6, mayFly = false, hasBlindness = false))
        assertTrue(TungstenEngine.isVanillaSprintEligible(foodLevel = 0, mayFly = true, hasBlindness = false))
        assertFalse(TungstenEngine.isVanillaSprintEligible(foodLevel = 20, mayFly = true, hasBlindness = true))

        assertEquals(0, TungstenEngine.resolveEffectiveSpeedAmp(speedAmp = 1, slownessAmp = 0))
        assertEquals(-1, TungstenEngine.resolveEffectiveSpeedAmp(speedAmp = 0, slownessAmp = 1))
        assertEquals(-1, TungstenEngine.resolveEffectiveSpeedAmp(speedAmp = -1, slownessAmp = 2))

        // Water pitch steering enabled whenever touchingWater is true (not only once swimming)
        assertEquals(4.0f, TungstenEngine.resolveMppiPitchNoiseDeg(touchingWater = true, swimming = false), 1e-4f)
        assertEquals(4.0f, TungstenEngine.resolveMppiPitchNoiseDeg(touchingWater = false, swimming = true), 1e-4f)
        assertEquals(0.0f, TungstenEngine.resolveMppiPitchNoiseDeg(touchingWater = false, swimming = false), 1e-4f)

        // Water dive must NOT snap pitch back to rawPlayerPitch when pitchDelta == 0
        val diveHold = TungstenExecutor.resolveMppiCameraTarget(
            lockYaw = false,
            yawDelta = 5.0f,
            pitchDelta = 0.0f,
            baseYaw = 0.0f,
            basePitch = 35.0f,
            rawPlayerYaw = 0.0f,
            rawPlayerPitch = 4.0f,
            latchedYaw = 0.0f,
            gcdStepDeg = 0.15f,
            inWater = true,
            latchedPitch = 35.0f,
        )
        assertNotNull(diveHold)
        assertEquals(35.0f, diveHold.second, 1e-3f)

        // PlayerSimState writes real jumpCooldown and eyeHeight to exact C ABI offsets (41 and 52)
        Arena.ofConfined().use { arena ->
            val buf = arena.allocate(TungstenNative.SIM_STATE_BYTES, 64L)
            val snap = PlayerPhysicsSnapshot(
                x = 1.0f,
                y = 64.0f,
                z = 2.0f,
                jumpCooldown = 7,
                eyeHeight = 1.27f,
                slownessAmp = 1,
                swiftSneak = 3,
                dolphinsGrace = true,
            )
            TungstenAbi.writeSimState(buf, snap)
            assertEquals(7, buf.get(ValueLayout.JAVA_BYTE, 41L).toInt() and 0xFF)
            assertEquals(1.27f, buf.get(ValueLayout.JAVA_FLOAT, 52L), 1e-5f)
            assertEquals(1, snap.slownessAmp)
            assertEquals(3, snap.swiftSneak)
            assertTrue(snap.dolphinsGrace)
        }
    }

    // ---------------------------------------------------------------- Fix 7: WorldSync & Distance-Sorted Caps

    @Test
    fun `Fix 7 on-route block edits invalidate plan immediately while ignoring distant or expected active-step edits`() {
        val wps = (0..10).map { x ->
            PlannedMacroWaypoint(
                x = x,
                y = 64,
                z = 0,
                moveKind = MacroMoveType.TRAVERSE,
                needsPhysics = false,
                toBreak = emptyList(),
                placePos = if (x == 3) BlockPos(3, 63, 0) else null,
                cumulativeTicks = x.toFloat(),
            )
        }
        val plan = MacroPlanData(
            waypoints = wps,
            nodesExpanded = 10,
            elapsedMs = 1f,
            totalTicks = 10f,
            reachedGoal = true,
            isPartial = false,
        )
        assertTrue(GroundPlanPolicy.isBlockEditNearRoute(plan, currentWaypointIndex = 2, pos = BlockPos(5, 64, 0)))
        assertTrue(GroundPlanPolicy.isBlockEditNearRoute(plan, currentWaypointIndex = 2, pos = BlockPos(5, 63, 1)))
        assertFalse(GroundPlanPolicy.isBlockEditNearRoute(plan, currentWaypointIndex = 2, pos = BlockPos(5, 64, 12)))

        // Expected edit from activeStep must NOT invalidate currentPlan
        val activeBridge = BlockMovementStep.TraverseBreakPlace(
            src = BlockPos(2, 64, 0),
            dest = BlockPos(3, 64, 0),
            toBreak = emptyList(),
            placeTarget = BlockPos(3, 63, 0),
        )
        TungstenEngine.setPlanForTest(plan, waypointIndex = 3, step = activeBridge)
        TungstenEngine.onWorldBlockChanged(BlockPos(3, 63, 0), isNowAir = false)
        assertNotNull(TungstenEngine.currentPlan, "Expected activeStep placement must not wipe currentPlan")

        // Distant edit must NOT invalidate currentPlan
        TungstenEngine.onWorldBlockChanged(BlockPos(50, 64, 50), isNowAir = false)
        assertNotNull(TungstenEngine.currentPlan)

        // Unexpected edit on route invalidates currentPlan AND clears activeStep immediately (Important #4)
        TungstenEngine.onWorldBlockChanged(BlockPos(6, 64, 0), isNowAir = false)
        assertNull(TungstenEngine.currentPlan)
        assertNull(TungstenEngine.activeStep, "Obsolete activeStep must be cleared when route is invalidated")
    }

    @Test
    fun `Review Critical #1 chunk key unpack and native unload remove stale archetype IDs on rebuild`() {
        for ((cx, cz) in listOf(0 to 0, -3 to -5, 42 to -19, -1024 to 777)) {
            val key = TungstenWorldSync.chunkKey(cx, cz)
            assertEquals(cx, TungstenWorldSync.unpackChunkX(key))
            assertEquals(cz, TungstenWorldSync.unpackChunkZ(key))
        }

        // Verify live native unload removes previously mirrored blocks before fresh archetype re-upload
        val registry = VoxelArchetypeRegistry()
        registry.ensureAllRegistered()
        val ctx = TungstenNative.createContext(minY = -64, height = 384)
        assertTrue(ctx != 0L)
        try {
            registry.uploadToNative(ctx)
            val stoneId = registry.archetypeIdOf(Blocks.STONE.defaultBlockState())
            for (x in 0..3) {
                for (z in 0..3) {
                    TungstenNative.setBlock(ctx = ctx, x = x, y = 63, z = z, archetypeId = stoneId)
                }
            }
            val start = PlayerPhysicsSnapshot(x = 1.5f, y = 64.0f, z = 1.5f, onGround = true)
            val idle = NativeControlInput(
                forward = 0,
                strafe = 0,
                jump = false,
                sneak = false,
                sprint = false,
                paddleLeft = false,
                paddleRight = false,
                boost = false,
                yawDelta = 0f,
                pitchDelta = 0f,
            )
            val onStone = TungstenNative.simulatePlayerTicks(ctx, start, listOf(idle), tickCount = 3)
            assertTrue(onStone.last().y >= 63.99f, "Player stands on stone before unload")

            // Unload stale chunk (0, 0) as clearMirroredChunksLocked does on archetype rebuild
            TungstenNative.unloadChunk(ctx, 0, 0)
            registry.rebuildForTest(tagsBound = true)
            registry.uploadToNative(ctx)
            val afterUnload = TungstenNative.simulatePlayerTicks(ctx, start, listOf(idle), tickCount = 5)
            assertTrue(afterUnload.last().y < 63.5f, "Unloaded stale chunk must not retain old solid IDs")
        } finally {
            TungstenNative.destroyContext(ctx)
        }
    }

    @Test
    fun `Review Critical #2 shouldDropStalledPlan drops kept plan on empty MacroPlanData as well as null`() {
        val wp = PlannedMacroWaypoint(
            x = 1,
            y = 64,
            z = 0,
            moveKind = MacroMoveType.TRAVERSE,
            needsPhysics = false,
            toBreak = emptyList(),
            placePos = null,
            cumulativeTicks = 1f,
        )
        val kept = MacroPlanData(
            waypoints = listOf(wp),
            nodesExpanded = 10,
            elapsedMs = 1f,
            totalTicks = 1f,
            reachedGoal = true,
            isPartial = false,
        )
        val emptyPlan = MacroPlanData(
            waypoints = emptyList(),
            nodesExpanded = 10,
            elapsedMs = 1f,
            totalTicks = 0f,
            reachedGoal = false,
            isPartial = true,
        )

        assertTrue(
            GroundPlanPolicy.shouldDropStalledPlan(
                current = kept,
                computed = emptyPlan,
                stalledTicks = GroundPlanPolicy.STALL_TICKS * 2,
            ),
        )
        assertTrue(
            GroundPlanPolicy.shouldDropStalledPlan(
                current = kept,
                computed = null,
                stalledTicks = GroundPlanPolicy.STALL_TICKS * 2,
            ),
        )
        assertFalse(
            GroundPlanPolicy.shouldDropStalledPlan(
                current = kept,
                computed = emptyPlan,
                stalledTicks = GroundPlanPolicy.STALL_TICKS * 2 - 1,
            ),
        )
        assertFalse(
            GroundPlanPolicy.shouldDropStalledPlan(
                current = kept,
                computed = kept,
                stalledTicks = GroundPlanPolicy.STALL_TICKS * 3,
            ),
        )
    }

    @Test
    fun `Review Critical #3 open trapdoors are passable in TraverseBreakPlace, PillarUp, and DigDownward`() {
        val openTrapdoor = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.TRAPDOOR_OPEN, breakTicks = 8.0f)
        val closedTrapdoor = VoxelArchetypeProfile(shapeKind = VoxelShapeKind.TRAPDOOR_BOTTOM, breakTicks = 8.0f)

        // TraverseBreakPlace: closed trapdoor targeted -> once opened (TRAPDOOR_OPEN), walks through instead of mining!
        val traverse = BlockMovementStep.TraverseBreakPlace(
            src = BlockPos(0, 64, 0),
            dest = BlockPos(1, 64, 0),
            toBreak = listOf(BlockPos(1, 64, 0)),
            placeTarget = null,
        )
        val closedCmd = traverse.tick(
            MovementSensor(
                feetX = 0.5,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { pos -> if (pos == BlockPos(1, 64, 0)) closedTrapdoor else air },
            ),
        )
        assertEquals(BlockPos(1, 64, 0), closedCmd.breakTarget)
        val openCmd = traverse.tick(
            MovementSensor(
                feetX = 0.5,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { pos -> if (pos == BlockPos(1, 64, 0)) openTrapdoor else air },
            ),
        )
        assertNull(openCmd.breakTarget, "Opened trapdoor must NOT be mined by TraverseBreakPlace")
        assertEquals(1, openCmd.forward)

        // PillarUp: open trapdoor at src.above(1) is passable (jumps instead of mining!)
        val pillar = BlockMovementStep.PillarUp(src = BlockPos(0, 64, 0), dest = BlockPos(0, 65, 0))
        val pillarCmd = pillar.tick(
            MovementSensor(
                feetX = 0.5,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { pos -> if (pos == BlockPos(0, 65, 0)) openTrapdoor else air },
            ),
        )
        assertNull(pillarCmd.breakTarget, "Opened trapdoor above PillarUp must NOT be mined")
        assertTrue(pillarCmd.jump)

        // DigDownward: open trapdoor at dest drops through instead of mining!
        val dig = BlockMovementStep.DigDownward(src = BlockPos(0, 64, 0), dest = BlockPos(0, 63, 0))
        val digCmd = dig.tick(
            MovementSensor(
                feetX = 0.5,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { pos -> if (pos == BlockPos(0, 63, 0)) openTrapdoor else air },
            ),
        )
        assertNull(digCmd.breakTarget, "Opened trapdoor beneath DigDownward must NOT be mined")
    }

    @Test
    fun `Review Important #2, #3 and Cross-Wave BoatBaritoneBridge integration work cleanly`() {
        // Important #2: defer door/trapdoor open while sneaking and clear openRefusals on server-confirmed open
        assertTrue(TungstenEngine.shouldDeferOpenWhileSneaking(isShiftKeyDown = true))
        assertFalse(TungstenEngine.shouldDeferOpenWhileSneaking(isShiftKeyDown = false))
        val doorPos = BlockPos(8, 64, 8)
        repeat(4) { i -> TungstenEngine.openRefusals.recordAttempt(doorPos, currentTick = i * 6, nowMs = 1000L) }
        assertTrue(TungstenEngine.openRefusals.isRefused(doorPos, nowMs = 2000L))
        TungstenEngine.onWorldBlockChanged(
            pos = doorPos,
            isNowAir = false,
            isOpenOpenable = true,
            canonicalOpenPos = doorPos,
        )
        assertFalse(TungstenEngine.openRefusals.isRefused(doorPos, nowMs = 2000L))

        // Important #3: Slowness reduces dry-ground effective sprint & NativeSimulationGate falls back to JVM
        assertTrue(TungstenEngine.resolveMovementSpeedMultiplier(speedAmp = -1, slownessAmp = 0) < 0.90f)
        assertFalse(
            TungstenEngine.resolveEffectiveNativeSprint(
                isSprinting = true,
                inWater = false,
                speedAmp = -1,
                slownessAmp = 0,
            ),
        )
        assertTrue(
            TungstenEngine.resolveEffectiveNativeSprint(
                isSprinting = true,
                inWater = true,
                speedAmp = -1,
                slownessAmp = 0,
            ),
            "Water swimming sprint flag must be preserved in water even under Slowness",
        )
        assertTrue(
            NativeSimulationGate.hasUnsupportedNativeMovementEffect(
                hasSlowness = true,
                hasDolphinsGrace = false,
                isSneakingWithSwiftSneak = false,
            ),
        )
        assertTrue(
            NativeSimulationGate.hasUnsupportedNativeMovementEffect(
                hasSlowness = false,
                hasDolphinsGrace = false,
                isSneakingWithSwiftSneak = true,
            ),
        )
        assertFalse(
            NativeSimulationGate.hasUnsupportedNativeMovementEffect(
                hasSlowness = false,
                hasDolphinsGrace = false,
                isSneakingWithSwiftSneak = false,
            ),
        )

        // Cross-wave: BoatBaritoneBridge.isPilotControllingInput controls pilot yield boundary
        try {
            BoatBaritoneBridge.setTestPilotState(active = true, playerX = 0.0, playerZ = 0.0)
            assertTrue(BoatBaritoneBridge.isPilotControllingInput())
            BoatBaritoneBridge.setTestPilotState(active = false, playerX = 0.0, playerZ = 0.0)
            assertFalse(BoatBaritoneBridge.isPilotControllingInput())
        } finally {
            BoatBaritoneBridge.clearOverrideState()
        }
    }

    @Test
    fun `Fix 7 ArchetypeRebuildCoordinator clears mirrored chunks and triggers reseed on rebuild`() {
        val registry = VoxelArchetypeRegistry()
        registry.ensureAllRegistered()
        val coordinator = ArchetypeRebuildCoordinator()
        coordinator.syncTo(registry.rebuildGeneration)

        val mirrored = mutableSetOf(1L, 2L, 3L)
        var reseedCount = 0

        // No rebuild yet -> no clear, no reseed
        assertFalse(
            coordinator.handleIfRebuilt(
                currentGeneration = registry.rebuildGeneration,
                onClearMirrored = { mirrored.clear() },
                onReseed = { reseedCount++ },
            ),
        )
        assertEquals(3, mirrored.size)
        assertEquals(0, reseedCount)

        // Simulate late tag-bind archetype rebuild -> callback fires, mirrored chunks cleared, reseed triggered once
        var callbackGen = -1L
        registry.onArchetypesRebuilt = { gen -> callbackGen = gen }
        val newGen = registry.rebuildForTest(tagsBound = true)
        assertEquals(newGen, callbackGen)
        assertTrue(
            coordinator.handleIfRebuilt(
                currentGeneration = registry.rebuildGeneration,
                onClearMirrored = { mirrored.clear() },
                onReseed = { reseedCount++ },
            ),
        )
        assertTrue(mirrored.isEmpty())
        assertEquals(1, reseedCount)

        // Re-running with same generation is a no-op
        assertFalse(
            coordinator.handleIfRebuilt(
                currentGeneration = registry.rebuildGeneration,
                onClearMirrored = { mirrored.clear() },
                onReseed = { reseedCount++ },
            ),
        )
        assertEquals(1, reseedCount)
    }

    @Test
    fun `Fix 7 distance-sorted caps keep closest entities and radial fluid offsets keep player feet first`() {
        val items = mutableListOf(
            "far-50" to 2500.0,
            "near-2" to 4.0,
            "mid-10" to 100.0,
            "closest-1" to 1.0,
            "far-30" to 900.0,
        )
        WorldScenePacker.capByDistanceSq(items, maxCount = 3) { it.second }
        assertEquals(listOf("closest-1", "near-2", "mid-10"), items.map { it.first })

        // Fluid scan offsets start at (0, 0, 0) and expand monotonically by squared distance
        val total = WorldScenePacker.fluidScanOffsetsCount()
        assertEquals(13 * 13 * 8, total)
        assertEquals(Triple(0, 0, 0), WorldScenePacker.fluidScanOffsetAt(0))
        var prevDistSq = -1
        for (i in 0 until total) {
            val (dx, dy, dz) = WorldScenePacker.fluidScanOffsetAt(i)
            val dSq = dx * dx + dy * dy + dz * dz
            assertTrue(dSq >= prevDistSq, "Fluid scan offsets must be sorted by distSq at index $i")
            prevDistSq = dSq
        }
    }
}
