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

import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.DoorBlock
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Suppress("LongMethod", "TooManyFunctions")
class TungstenWave2RegressionTest {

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
    private val lava = VoxelArchetypeProfile(
        shapeKind = VoxelShapeKind.EMPTY,
        flags = VoxelFlags.LAVA or VoxelFlags.HAZARD_LETHAL,
    )
    private val magma = VoxelArchetypeProfile(
        shapeKind = VoxelShapeKind.FULL_CUBE,
        flags = VoxelFlags.HAZARD_LETHAL or VoxelFlags.MAGMA,
    )

    @Test
    fun `C2 computeRelativeMoveInput matches Minecraft yaw basis and never walks away from bridge ledge`() {
        // Facing South (yaw = 0): forward = +Z, right (strafe=+1) = -X, left (strafe=-1) = +X
        assertEquals(1 to 0, computeRelativeMoveInput(0.0, 1.0, 0.0f))
        assertEquals(-1 to 0, computeRelativeMoveInput(0.0, -1.0, 0.0f))
        assertEquals(0 to 1, computeRelativeMoveInput(-1.0, 0.0, 0.0f))
        assertEquals(0 to -1, computeRelativeMoveInput(1.0, 0.0, 0.0f))

        // Facing East (yaw = -90, looking TOWARD +X gap): moving toward +X ledge must be forward=+1 (NOT -1!)
        assertEquals(1 to 0, computeRelativeMoveInput(0.42, 0.0, -90.0f))
        // Facing West (yaw = +90, looking AWAY from +X gap): moving toward +X ledge is forward=-1
        assertEquals(-1 to 0, computeRelativeMoveInput(0.42, 0.0, 90.0f))
        // Facing North (yaw = 180): +X is right (strafe=+1)
        assertEquals(0 to 1, computeRelativeMoveInput(0.42, 0.0, 180.0f))
        // Diagonal forward-right when facing South (yaw = 0): -X and +Z
        assertEquals(1 to 1, computeRelativeMoveInput(-1.0, 1.0, 0.0f))
        // Negligible displacement yields neutral input
        assertEquals(0 to 0, computeRelativeMoveInput(0.0, 0.0, -90.0f))
    }

    @Test
    fun `C2 isAimAligned handles yaw wraparound and pitch threshold cleanly`() {
        assertTrue(isAimAligned(currentYaw = 179.0f, currentPitch = 40.0f, targetYaw = -179.0f, targetPitch = 42.0f))
        assertTrue(isAimAligned(currentYaw = -179.0f, currentPitch = 40.0f, targetYaw = 179.0f, targetPitch = 38.0f))
        assertTrue(isAimAligned(currentYaw = 0.0f, currentPitch = 88.0f, targetYaw = 360.0f, targetPitch = 88.5f))
        assertFalse(isAimAligned(currentYaw = 0.0f, currentPitch = 0.0f, targetYaw = 180.0f, targetPitch = 0.0f))
        assertFalse(isAimAligned(currentYaw = -90.0f, currentPitch = 0.0f, targetYaw = -90.0f, targetPitch = 85.0f))
        assertTrue(
            isAimAligned(
                currentYaw = -90.0f,
                currentPitch = 80.0f,
                targetYaw = -84.0f,
                targetPitch = 86.0f,
                maxErrDeg = 8.0f,
            ),
        )
    }

    @Test
    fun `C2 selectSupportFace rejects occluded ceiling DOWN face and out-of-reach faces`() {
        val target = BlockPos(3, 63, 0)
        val srcBelow = BlockPos(2, 63, 0)
        val ceilingAboveTarget = BlockPos(3, 64, 0)
        // Sneak rim overhang (2.5 + 0.65 = 3.15): EAST face (x=3.0) is genuinely front-facing (visDot = +0.15 > 0)
        val eyeAtEdge = Vec3(3.15, 65.27, 0.5)

        // Back-face behind x=3.0 plane (visDot = -0.08 <= 0.0) must be rejected
        val backFaceEye = Vec3(2.92, 65.27, 0.5)
        assertNull(
            selectSupportFace(
                target = target,
                eye = backFaceEye,
                preferredSupportPos = srcBelow,
                preferTopFace = false,
                canPlaceAgainst = { pos -> pos == srcBelow },
            ),
        )

        // Both ceiling (UP neighbor -> occluded DOWN face) and srcBelow (WEST neighbor -> visible EAST face) are solid
        val pickedBridge = selectSupportFace(
            target = target,
            eye = eyeAtEdge,
            preferredSupportPos = srcBelow,
            preferTopFace = false,
            canPlaceAgainst = { pos -> pos == ceilingAboveTarget || pos == srcBelow },
        )
        assertNotNull(pickedBridge)
        assertEquals(srcBelow, pickedBridge.supportPos)
        assertEquals(Direction.EAST, pickedBridge.face)

        // Occluded ceiling face alone must be rejected
        val occludedOnly = selectSupportFace(
            target = target,
            eye = eyeAtEdge,
            preferredSupportPos = srcBelow,
            preferTopFace = false,
            canPlaceAgainst = { pos -> pos == ceilingAboveTarget },
        )
        assertNull(occludedOnly)

        // Out-of-reach support face (> 4.5 blocks) must be rejected
        val outOfReach = selectSupportFace(
            target = target,
            eye = Vec3(2.92, 72.0, 0.5),
            preferredSupportPos = srcBelow,
            preferTopFace = false,
            canPlaceAgainst = { pos -> pos == srcBelow },
        )
        assertNull(outOfReach)

        // Pillaring prefers src.below() UP face over horizontal side wall
        val pillarTarget = BlockPos(0, 64, 0)
        val pillarFloor = BlockPos(0, 63, 0)
        val sideWall = BlockPos(1, 64, 0)
        val pickedPillar = selectSupportFace(
            target = pillarTarget,
            eye = Vec3(0.5, 66.32, 0.5),
            preferredSupportPos = pillarFloor,
            preferTopFace = true,
            canPlaceAgainst = { pos -> pos == pillarFloor || pos == sideWall },
        )
        assertNotNull(pickedPillar)
        assertEquals(pillarFloor, pickedPillar.supportPos)
        assertEquals(Direction.UP, pickedPillar.face)
    }

    @Test
    fun `C2 TraverseBreakPlace approaches ledge before placing and refunds deferred aim ticks without M2 refusal poisoning`() {
        var refused = false
        val bridge = BlockMovementStep.TraverseBreakPlace(
            src = BlockPos(2, 64, 0),
            dest = BlockPos(3, 64, 0),
            toBreak = emptyList(),
            placeTarget = BlockPos(3, 63, 0),
            maxPlaceTicks = 2,
            onRefusePlace = { _, _ -> refused = true },
        )

        // Far from edge at src center: sneak-walk onto rim overhang (2.5 + 0.65 = 3.15), do not emit placeTarget yet
        val approach = bridge.tick(
            MovementSensor(
                feetX = 2.50,
                feetY = 64.0,
                feetZ = 0.50,
                onGround = true,
                crouchingPose = true,
                segmentLethal = false,
                lookupProps = { air },
            ),
        )
        assertTrue(approach.sneak)
        assertNull(approach.placeTarget)
        assertEquals(3.15, approach.moveToX!!, 1e-4)
        assertEquals(0.50, approach.moveToZ!!, 1e-4)

        // On sneak rim overhang (alongStep = 0.60 >= 0.52): emits placeTarget; aim deferrals must NOT burn placeAttempts
        repeat(3) {
            val cmd = bridge.tick(
                MovementSensor(
                    feetX = 3.10,
                    feetY = 64.0,
                    feetZ = 0.50,
                    onGround = true,
                    crouchingPose = true,
                    segmentLethal = false,
                    lookupProps = { air },
                ),
            )
            assertEquals(MovementStepStatus.RUNNING, cmd.status)
            assertEquals(BlockPos(3, 63, 0), cmd.placeTarget)
            bridge.onPlaceDeferred()
        }
        assertFalse(refused, "Aim-alignment deferrals must never exhaust maxPlaceTicks")

        // M2: running out of throwaway blocks aborts cleanly WITHOUT poisoning PlaceRefusalTable
        val noBlocks = bridge.tick(
            MovementSensor(
                feetX = 3.10,
                feetY = 64.0,
                feetZ = 0.50,
                onGround = true,
                crouchingPose = true,
                segmentLethal = false,
                lookupProps = { air },
                hasThrowaway = false,
            ),
        )
        assertEquals(MovementStepStatus.ABORTED_REPLAN, noBlocks.status)
        assertFalse(refused, "M2: missing throwaway must never record a 60s refusal")
    }

    @Test
    fun `C4 TraverseBreakPlace jumps on ASCEND steps once obstructions are clear`() {
        val ascend = BlockMovementStep.TraverseBreakPlace(
            src = BlockPos(0, 64, 0),
            dest = BlockPos(1, 65, 0),
            toBreak = listOf(BlockPos(1, 65, 0)),
            placeTarget = null,
        )

        // First breaks the obstructing step block
        val breakCmd = ascend.tick(
            MovementSensor(
                feetX = 0.5,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { pos -> if (pos == BlockPos(1, 65, 0)) stone else air },
            ),
        )
        assertEquals(BlockPos(1, 65, 0), breakCmd.breakTarget)

        // Once clear and grounded below dest.y: must jump while moving forward onto +1Y ledge
        val jumpCmd = ascend.tick(
            MovementSensor(
                feetX = 0.75,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { air },
            ),
        )
        assertEquals(MovementStepStatus.RUNNING, jumpCmd.status)
        assertEquals(1, jumpCmd.forward)
        assertTrue(jumpCmd.jump, "ASCEND step must jump up onto dest.y > src.y")

        // Airborne: stop holding jump
        val airCmd = ascend.tick(
            MovementSensor(
                feetX = 0.95,
                feetY = 64.8,
                feetZ = 0.5,
                onGround = false,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { air },
            ),
        )
        assertFalse(airCmd.jump)

        // Landed on dest: completes
        val doneCmd = ascend.tick(
            MovementSensor(
                feetX = 1.4,
                feetY = 65.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { air },
            ),
        )
        assertEquals(MovementStepStatus.COMPLETED, doneCmd.status)
    }

    @Test
    fun `C3 PillarUp centers, breaks toBreak, gates M2 throwaway, and requires centered completion`() {
        val src = BlockPos(4, 64, 2)
        val dest = BlockPos(4, 65, 2)
        assertEquals(src, TungstenEngine.resolveStepSrcPos(MacroMoveType.PILLAR, dest, BlockPos(3, 64, 2)))
        assertFalse(TungstenEngine.shouldActivateVerticalStep(3.5, 64.0, 2.5, src))
        assertTrue(TungstenEngine.shouldActivateVerticalStep(4.85, 64.0, 2.5, src))

        var refused = false
        val pillar = BlockMovementStep.PillarUp(
            src = src,
            dest = dest,
            toBreak = listOf(src.above(1), src.above(2)),
            onRefusePlace = { _, _ -> refused = true },
        )

        // 1. Off-center (distXZ = 0.35 > 0.22): center onto (4.5, 2.5) first
        val centerCmd = pillar.tick(
            MovementSensor(
                feetX = 4.85,
                feetY = 64.0,
                feetZ = 2.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { air },
            ),
        )
        assertEquals(4.5, centerCmd.moveToX)
        assertEquals(2.5, centerCmd.moveToZ)
        assertNull(centerCmd.breakTarget)

        // 2. Centered: breaks toBreak head obstruction before jumping
        val breakHead = pillar.tick(
            MovementSensor(
                feetX = 4.5,
                feetY = 64.0,
                feetZ = 2.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { pos -> if (pos == src.above(1)) stone else air },
            ),
        )
        assertEquals(src.above(1), breakHead.breakTarget)
        assertFalse(breakHead.jump)

        // 3. No throwaway blocks: aborts cleanly without refusal
        val noThrowaway = pillar.tick(
            MovementSensor(
                feetX = 4.5,
                feetY = 64.0,
                feetZ = 2.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { air },
                hasThrowaway = false,
            ),
        )
        assertEquals(MovementStepStatus.ABORTED_REPLAN, noThrowaway.status)
        assertFalse(refused)

        // 4. Placed block, standing at dest.y but off-column (distXZ = 0.55 > 0.45): must NOT complete yet
        val offColumnLand = pillar.tick(
            MovementSensor(
                feetX = 5.05,
                feetY = 65.0,
                feetZ = 2.5,
                onGround = true,
                crouchingPose = true,
                segmentLethal = false,
                lookupProps = { pos -> if (pos == src) stone else air },
            ),
        )
        assertEquals(MovementStepStatus.RUNNING, offColumnLand.status)
        assertEquals(4.5, offColumnLand.moveToX)

        // 5. Centered on placed block at dest.y -> COMPLETED
        val done = pillar.tick(
            MovementSensor(
                feetX = 4.55,
                feetY = 65.0,
                feetZ = 2.5,
                onGround = true,
                crouchingPose = true,
                segmentLethal = false,
                lookupProps = { pos -> if (pos == src) stone else air },
            ),
        )
        assertEquals(MovementStepStatus.COMPLETED, done.status)
    }

    @Test
    fun `C3 DigDownward derives true column and centers before and after breaking dest`() {
        val src = BlockPos(0, 64, 0)
        val dest = BlockPos(0, 63, 0)
        assertEquals(src, TungstenEngine.resolveStepSrcPos(MacroMoveType.DOWNWARD, dest, BlockPos(1, 64, 0)))

        val dig = BlockMovementStep.DigDownward(src = src, dest = dest)

        // 1. Before breaking dest, off-center (distXZ = 0.25 > 0.14): center with sneak before digging
        val preCenter = dig.tick(
            MovementSensor(
                feetX = 0.75,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = true,
                segmentLethal = false,
                lookupProps = { pos -> if (pos == dest) stone else air },
            ),
        )
        assertNull(preCenter.breakTarget)
        assertTrue(preCenter.sneak)
        assertEquals(0.5, preCenter.moveToX)
        assertEquals(0.5, preCenter.moveToZ)

        // 2. Centered (distXZ = 0.05 <= 0.14): breaks dest
        val breakCmd = dig.tick(
            MovementSensor(
                feetX = 0.55,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = true,
                segmentLethal = false,
                lookupProps = { pos -> if (pos == dest) stone else air },
            ),
        )
        assertEquals(dest, breakCmd.breakTarget)

        // 3. After breaking dest, perched on 0.3-width rim (distXZ = 0.25 > 0.14): center into hole without sneak clamp
        val postCenter = dig.tick(
            MovementSensor(
                feetX = 0.75,
                feetY = 64.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { air },
            ),
        )
        assertEquals(MovementStepStatus.RUNNING, postCenter.status)
        assertFalse(postCenter.sneak)
        assertEquals(0.5, postCenter.moveToX)
        assertEquals(0.5, postCenter.moveToZ)

        // 4. Dropped onto dest -> COMPLETED
        val done = dig.tick(
            MovementSensor(
                feetX = 0.5,
                feetY = 63.0,
                feetZ = 0.5,
                onGround = true,
                crouchingPose = false,
                segmentLethal = false,
                lookupProps = { air },
            ),
        )
        assertEquals(MovementStepStatus.COMPLETED, done.status)
    }

    @Test
    fun `C5 MineProcess yields stationary interaction when paused, clicking, or within reach but lets Tungsten walk to distant ores`() {
        // Walking to a distant ore: Tungsten owns ground movement
        assertFalse(
            TungstenBaritoneInterceptor.isStationaryInteractionState(
                builderActive = false,
                farmActive = false,
                mineActive = true,
                isPathing = true,
                clickLeftForced = false,
                requestPauseActive = false,
                withinMiningGoalReach = false,
            ),
        )
        // MineProcess paused pathing (REQUEST_PAUSE / !isPathing) to mine ore: yield!
        assertTrue(
            TungstenBaritoneInterceptor.isStationaryInteractionState(
                builderActive = false,
                farmActive = false,
                mineActive = true,
                isPathing = false,
                clickLeftForced = false,
                requestPauseActive = false,
                withinMiningGoalReach = false,
            ),
        )
        // MineProcess holding CLICK_LEFT while mining: yield!
        assertTrue(
            TungstenBaritoneInterceptor.isStationaryInteractionState(
                builderActive = false,
                farmActive = false,
                mineActive = true,
                isPathing = true,
                clickLeftForced = true,
                requestPauseActive = false,
                withinMiningGoalReach = false,
            ),
        )
        // MineProcess requesting pause or within direct mining reach: yield!
        assertTrue(
            TungstenBaritoneInterceptor.isStationaryInteractionState(
                builderActive = false,
                farmActive = false,
                mineActive = true,
                isPathing = true,
                clickLeftForced = false,
                requestPauseActive = true,
                withinMiningGoalReach = false,
            ),
        )
        assertTrue(
            TungstenBaritoneInterceptor.isStationaryInteractionState(
                builderActive = false,
                farmActive = false,
                mineActive = true,
                isPathing = true,
                clickLeftForced = false,
                requestPauseActive = false,
                withinMiningGoalReach = true,
            ),
        )
        // Builder / Farm stationary interaction remains preserved
        assertTrue(
            TungstenBaritoneInterceptor.isStationaryInteractionState(
                builderActive = true,
                farmActive = false,
                mineActive = false,
                isPathing = false,
                clickLeftForced = false,
                requestPauseActive = false,
                withinMiningGoalReach = false,
            ),
        )
    }

    @Test
    fun `Wave 3 TungstenEngine contract methods manage standalone goal, new task reset, and danger invalidation`() {
        TungstenEngine.startStandaloneGoal(MacroGoalKind.EXACT_BLOCK, 10, 64, -20)
        assertEquals("10 64 -20", TungstenEngine.standaloneGoalText)
        assertEquals(BlockPos(10, 64, -20), TungstenEngine.standaloneGoalPos)

        // Danger invalidation clears plan without wiping standalone target
        TungstenEngine.invalidatePlanForDanger()
        assertEquals(BlockPos(10, 64, -20), TungstenEngine.standaloneGoalPos)
        assertNull(TungstenEngine.currentPlan)

        // Starting a new Baritone task clears stale standalone state cleanly
        TungstenEngine.onNewBaritoneTask()
        assertNull(TungstenEngine.standaloneTarget)
        assertNull(TungstenEngine.standaloneGoalText)
        assertNull(TungstenEngine.standaloneGoalPos)
        assertFalse(TungstenEngine.isStandaloneActive)
    }

    @Test
    fun `H2 evaluateSegmentLethality checks vertical DigDownward lava and PillarUp ceiling hazards`() {
        // DigDownward into lava directly below dest -> LETHAL
        assertTrue(
            TungstenEngine.evaluateSegmentLethality(
                src = BlockPos(0, 64, 0),
                dest = BlockPos(0, 63, 0),
                minWorldY = -64,
                pendingPlaceSupport = null,
                lookupProps = { pos ->
                    when (pos.y) {
                        63 -> stone
                        62 -> lava
                        else -> air
                    }
                },
            ),
        )
        // DigDownward onto solid floor at y=62 -> SAFE
        assertFalse(
            TungstenEngine.evaluateSegmentLethality(
                src = BlockPos(0, 64, 0),
                dest = BlockPos(0, 63, 0),
                minWorldY = -64,
                pendingPlaceSupport = null,
                lookupProps = { pos -> if (pos.y <= 63) stone else air },
            ),
        )
        // PillarUp into lava/magma ceiling at src.above(2) -> LETHAL
        assertTrue(
            TungstenEngine.evaluateSegmentLethality(
                src = BlockPos(0, 64, 0),
                dest = BlockPos(0, 65, 0),
                minWorldY = -64,
                pendingPlaceSupport = null,
                lookupProps = { pos ->
                    when (pos.y) {
                        63 -> stone
                        66 -> magma
                        else -> air
                    }
                },
            ),
        )
        // PillarUp with normal mineable stone ceiling at src.above(2) -> SAFE
        assertFalse(
            TungstenEngine.evaluateSegmentLethality(
                src = BlockPos(0, 64, 0),
                dest = BlockPos(0, 65, 0),
                minWorldY = -64,
                pendingPlaceSupport = null,
                lookupProps = { pos -> if (pos.y == 63 || pos.y == 66) stone else air },
            ),
        )
    }

    @Test
    fun `H4 ChunkGenerationTracker invalidates stale async packs after live block edits`() {
        val tracker = ChunkGenerationTracker()
        val keyA = 100L
        val keyB = 200L
        val genA0 = tracker.current(keyA)
        assertTrue(tracker.isStillCurrent(keyA, genA0))

        // Live edit in chunk A bumps generation A only
        val genA1 = tracker.bump(keyA)
        assertTrue(genA1 > genA0)
        assertFalse(tracker.isStillCurrent(keyA, genA0))
        assertTrue(tracker.isStillCurrent(keyA, genA1))
        assertTrue(tracker.isStillCurrent(keyB, 0L))

        tracker.clear()
        assertEquals(0L, tracker.current(keyA))
    }

    @Test
    fun `H5 VoxelArchetypeRegistry makes wooden doors and fence gates passable, keeps iron doors solid, and protects containers and disallowed blocks`() {
        val registry = VoxelArchetypeRegistry()
        registry.ensureAllRegistered()

        val closedOakDoor = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, false)
        val openOakDoor = Blocks.OAK_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, true)
        val closedIronDoor = Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, false)
        val openIronDoor = Blocks.IRON_DOOR.defaultBlockState().setValue(DoorBlock.OPEN, true)
        val closedGate = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, false)
        val openGate = Blocks.OAK_FENCE_GATE.defaultBlockState().setValue(FenceGateBlock.OPEN, true)

        assertEquals(VoxelShapeKind.EMPTY, registry.propsOf(openOakDoor).shapeKind)
        assertTrue(registry.propsOf(closedOakDoor).shapeKind != VoxelShapeKind.EMPTY, "Closed wooden door must retain solid shape")
        assertEquals(VoxelShapeKind.EMPTY, registry.propsOf(openIronDoor).shapeKind)
        assertTrue(registry.propsOf(closedIronDoor).shapeKind != VoxelShapeKind.EMPTY, "Closed iron door must stay solid")
        assertEquals(VoxelShapeKind.EMPTY, registry.propsOf(openGate).shapeKind)
        assertTrue(registry.propsOf(closedGate).shapeKind != VoxelShapeKind.EMPTY, "Closed fence gate must retain solid shape")
        assertEquals(VoxelShapeKind.FENCE_WALL_1_5, registry.propsOf(Blocks.OAK_FENCE.defaultBlockState()).shapeKind)
        assertEquals(VoxelShapeKind.FENCE_WALL_1_5, registry.propsOf(Blocks.COBBLESTONE_WALL.defaultBlockState()).shapeKind)

        // Door auto-opener helpers
        assertTrue(TungstenEngine.isClosedHandOpenable(closedOakDoor))
        assertTrue(TungstenEngine.isClosedHandOpenable(closedGate))
        assertFalse(TungstenEngine.isClosedHandOpenable(openOakDoor))
        assertFalse(TungstenEngine.isClosedHandOpenable(openGate))
        assertFalse(TungstenEngine.isClosedHandOpenable(closedIronDoor))
        assertFalse(TungstenEngine.isClosedHandOpenable(Blocks.STONE.defaultBlockState()))

        val upperDoor = closedOakDoor.setValue(DoorBlock.HALF, DoubleBlockHalf.UPPER)
        assertEquals(BlockPos(5, 64, 5), TungstenEngine.canonicalDoorPos(BlockPos(5, 65, 5), upperDoor))
        assertEquals(BlockPos(5, 64, 5), TungstenEngine.canonicalDoorPos(BlockPos(5, 64, 5), closedOakDoor))
        assertTrue(TungstenEngine.shouldOpenDoorWithCooldown(null, currentTick = 10))
        assertFalse(TungstenEngine.shouldOpenDoorWithCooldown(cooldownUntilTick = 16, currentTick = 15))
        assertTrue(TungstenEngine.shouldOpenDoorWithCooldown(cooldownUntilTick = 16, currentTick = 16))

        // Protected containers & spawner must have AVOID_BREAKING + infinite breakTicks
        val protectedBlocks = listOf(
            Blocks.CHEST,
            Blocks.TRAPPED_CHEST,
            Blocks.BARREL,
            Blocks.SHULKER_BOX,
            Blocks.SPAWNER,
            Blocks.FURNACE,
            Blocks.BLAST_FURNACE,
            Blocks.SMOKER,
            Blocks.HOPPER,
            Blocks.DISPENSER,
            Blocks.DROPPER,
            Blocks.BREWING_STAND,
            Blocks.BEACON,
            Blocks.ENDER_CHEST,
        )
        for (b in protectedBlocks) {
            val props = registry.propsOf(b.defaultBlockState())
            assertTrue((props.flags and VoxelFlags.AVOID_BREAKING) != 0, "$b must carry AVOID_BREAKING")
            assertFalse(props.breakTicks.isFinite(), "$b must have infinite breakTicks")
        }

        // Dynamic blocksToDisallowBreaking updates only targeted blocks without renumbering stone
        val stoneIdBefore = registry.archetypeIdOf(Blocks.STONE.defaultBlockState())
        assertTrue(registry.propsOf(Blocks.DIAMOND_BLOCK.defaultBlockState()).breakTicks.isFinite())
        assertTrue(registry.syncDisallowedBreakBlocks("minecraft:diamond_block, obsidian"))
        assertEquals(stoneIdBefore, registry.archetypeIdOf(Blocks.STONE.defaultBlockState()))
        assertTrue((registry.propsOf(Blocks.DIAMOND_BLOCK.defaultBlockState()).flags and VoxelFlags.AVOID_BREAKING) != 0)
        assertTrue((registry.propsOf(Blocks.OBSIDIAN.defaultBlockState()).flags and VoxelFlags.AVOID_BREAKING) != 0)
        assertFalse(registry.syncDisallowedBreakBlocks("obsidian, minecraft:diamond_block"))
        assertTrue(registry.syncDisallowedBreakBlocks(""))
        assertTrue(registry.propsOf(Blocks.DIAMOND_BLOCK.defaultBlockState()).breakTicks.isFinite())
    }

    @Test
    fun `H7 isAtGoalHandoff succeeds on soul sand and slabs while rejecting off-level positions`() {
        val lastPos = BlockPos(10, 64, 5)
        assertTrue(TungstenBaritoneInterceptor.isAtGoalHandoff(10.5, 64.0, 5.5, lastPos))
        // Soul sand / mud puts feet at y = 63.875 (blockPosition().y == 63 != 64!)
        assertTrue(TungstenBaritoneInterceptor.isAtGoalHandoff(10.5, 63.875, 5.5, lastPos))
        // Bottom slab puts feet at y = 63.5
        assertTrue(TungstenBaritoneInterceptor.isAtGoalHandoff(10.5, 63.5, 5.5, lastPos))
        // Full block below or too far horizontally must stay false
        assertFalse(TungstenBaritoneInterceptor.isAtGoalHandoff(10.5, 63.0, 5.5, lastPos))
        assertFalse(TungstenBaritoneInterceptor.isAtGoalHandoff(11.3, 64.0, 5.5, lastPos))
    }

    @Test
    fun `Auditor 14 bowaimbot, aimassist, and bowpop only act when threats are nearby`() {
        for (name in listOf("BowAimbot", "BowAimbot - Wurst", "AimAssist", "BowPop")) {
            assertFalse(
                TungstenEngine.isCombatModuleActing(name, threatsNear = false, holeSnapActive = false, killAuraHasTarget = false),
                "$name must not lock yaw when no threats are nearby",
            )
            assertTrue(
                TungstenEngine.isCombatModuleActing(name, threatsNear = true, holeSnapActive = false, killAuraHasTarget = false),
                "$name must act when threats are nearby",
            )
        }
    }
}
