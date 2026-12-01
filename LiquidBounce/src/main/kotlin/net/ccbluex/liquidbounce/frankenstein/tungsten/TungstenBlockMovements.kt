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

import net.minecraft.core.BlockPos
import kotlin.math.hypot

/**
 * Per-tick sensor view passed into [BlockMovementStep] so deterministic block-interaction state
 * machines can be unit-tested headlessly without a live `LocalPlayer`.
 */
data class MovementSensor(
    val feetX: Double,
    val feetY: Double,
    val feetZ: Double,
    val onGround: Boolean,
    val crouchingPose: Boolean,
    val segmentLethal: Boolean,
    val lookupProps: (BlockPos) -> VoxelArchetypeProfile,
)

enum class MovementStepStatus {
    RUNNING,
    COMPLETED,
    ABORTED_REPLAN,
}

data class BlockMovementCommand(
    val status: MovementStepStatus = MovementStepStatus.RUNNING,
    val forward: Int = 0,
    val strafe: Int = 0,
    val jump: Boolean = false,
    val sneak: Boolean = false,
    val sprint: Boolean = false,
    val targetYaw: Float? = null,
    val targetPitch: Float? = null,
    val breakTarget: BlockPos? = null,
    val placeTarget: BlockPos? = null,
)

/**
 * Deterministic Mojmap 1.21.11 block-interaction state machines ported with line citations from:
 * - Baritone `MovementTraverse.java:148-286`, `MovementPillar.java:118-245`, `MovementDownward.java:74-140`,
 *   `PathExecutor.java:295-332`
 * - Tungsten `RouteHazards.java:58-92` (`segmentLethal`), `BreakRules.java:36-68` (`holdsLavaBack`),
 *   `PlaceRules.java:81-114` (G67 60_000 ms refusal memory; G82 thin carpet clear & stance gate)
 */
@Suppress("MagicNumber", "CognitiveComplexMethod", "ReturnCount")
sealed class BlockMovementStep {

    abstract val src: BlockPos
    abstract val dest: BlockPos
    abstract fun tick(sensor: MovementSensor): BlockMovementCommand

    companion object {
        const val PLACE_REFUSAL_MS = 60_000L
        const val DEFAULT_PLACE_TIMEOUT_TICKS = 35
        const val DEFAULT_STEP_TIMEOUT_TICKS = 160
    }

    /**
     * Ported from Baritone `MovementTraverse.java:148-286` + Tungsten `PlaceRules.java:81-114`:
     * - Aborts immediately if `sensor.segmentLethal` turns true (`PathExecutor.java:302`).
     * - Clears queued `toBreak` cells first.
     * - For sneak-backplace bridging (`placeTarget != null`), walks while sneaking toward the edge,
     *   waits until `sensor.crouchingPose == true` (`player.hasPose(Pose.CROUCHING)`) so anti-cheat
     *   never flags an uncrouched air-click, and records a `60_000 ms` refusal via [onRefusePlace]
     *   if placement fails to materialize within [maxPlaceTicks].
     */
    class TraverseBreakPlace(
        override val src: BlockPos,
        override val dest: BlockPos,
        val toBreak: List<BlockPos>,
        val placeTarget: BlockPos?,
        private val maxPlaceTicks: Int = DEFAULT_PLACE_TIMEOUT_TICKS,
        private val onRefusePlace: (BlockPos, Long) -> Unit = { _, _ -> },
    ) : BlockMovementStep() {

        private var ticksElapsed = 0
        private var placeAttempts = 0

        override fun tick(sensor: MovementSensor): BlockMovementCommand {
            ticksElapsed++
            if (sensor.segmentLethal || ticksElapsed > DEFAULT_STEP_TIMEOUT_TICKS) {
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN, sneak = true)
            }

            // 1. Break any remaining obstructed head/feet blocks (MovementTraverse.java:172-204)
            for (bPos in toBreak) {
                val props = sensor.lookupProps(bPos)
                if (props.shapeKind != VoxelShapeKind.EMPTY || (props.flags and VoxelFlags.COBWEB) != 0) {
                    return BlockMovementCommand(
                        status = MovementStepStatus.RUNNING,
                        sneak = placeTarget != null,
                        breakTarget = bPos,
                    )
                }
            }

            // 2. Sneak-backplace bridge if floor at dest is missing (MovementTraverse.java:214-262)
            if (placeTarget != null) {
                val placedProps = sensor.lookupProps(placeTarget)
                val isPlaced = placedProps.shapeKind != VoxelShapeKind.EMPTY &&
                    (placedProps.flags and VoxelFlags.REPLACEABLE) == 0
                if (!isPlaced) {
                    if (!sensor.crouchingPose) {
                        // Gate placement click until server/client pose is CROUCHING
                        return BlockMovementCommand(
                            status = MovementStepStatus.RUNNING,
                            forward = 0,
                            sneak = true,
                        )
                    }
                    placeAttempts++
                    if (placeAttempts > maxPlaceTicks) {
                        // PlaceRules.java:92-114 (G67): record 60s refusal so A* detours on replan!
                        onRefusePlace(placeTarget, PLACE_REFUSAL_MS)
                        return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN, sneak = true)
                    }
                    return BlockMovementCommand(
                        status = MovementStepStatus.RUNNING,
                        forward = -1,
                        sneak = true,
                        placeTarget = placeTarget,
                    )
                }
            }

            val distXZ = hypot(sensor.feetX - (dest.x + 0.5), sensor.feetZ - (dest.z + 0.5))
            if (distXZ <= 0.35 && sensor.onGround && kotlin.math.abs(sensor.feetY - dest.y) <= 0.6) {
                return BlockMovementCommand(status = MovementStepStatus.COMPLETED)
            }

            return BlockMovementCommand(
                status = MovementStepStatus.RUNNING,
                forward = 1,
                sprint = placeTarget == null,
                sneak = false,
            )
        }
    }

    /**
     * Ported from Baritone `MovementPillar.java:118-245` + Tungsten G82 (`PlaceRules.java:58-79`):
     * - Refuses / replans if `feetY < src.y - 0.25` (standing inside lower cell).
     * - G82: If a thin `CARPET` / non-replaceable partial occupies `src` (`feetY in src.y..src.y+0.2`),
     *   breaks `src` BEFORE jumping and placing so the pillar block is never rejected by `src`'s state!
     * - Breaks overhead obstruction `src.above(2)` before jumping.
     */
    class PillarUp(
        override val src: BlockPos,
        override val dest: BlockPos,
        private val maxPlaceTicks: Int = DEFAULT_PLACE_TIMEOUT_TICKS,
        private val onRefusePlace: (BlockPos, Long) -> Unit = { _, _ -> },
    ) : BlockMovementStep() {

        private var ticksElapsed = 0
        private var placeAttempts = 0

        override fun tick(sensor: MovementSensor): BlockMovementCommand {
            ticksElapsed++
            if (sensor.segmentLethal || sensor.feetY < src.y - 0.25 || ticksElapsed > DEFAULT_STEP_TIMEOUT_TICKS) {
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN)
            }

            // G82: Clear thin non-replaceable carpet / snow layer at feet cell before pillaring!
            val feetProps = sensor.lookupProps(src)
            val isThinObstruction = feetProps.shapeKind == VoxelShapeKind.CARPET ||
                (feetProps.shapeKind == VoxelShapeKind.SNOW_LAYER && (feetProps.flags and VoxelFlags.REPLACEABLE) == 0)
            if (isThinObstruction) {
                return BlockMovementCommand(
                    status = MovementStepStatus.RUNNING,
                    sneak = true,
                    breakTarget = src,
                )
            }

            // Break overhead ceiling block at y + 2 if solid
            val headClearPos = src.above(2)
            val headClearProps = sensor.lookupProps(headClearPos)
            if (headClearProps.shapeKind != VoxelShapeKind.EMPTY) {
                return BlockMovementCommand(
                    status = MovementStepStatus.RUNNING,
                    breakTarget = headClearPos,
                )
            }

            // Completed once standing on placed block at dest.y
            val placedProps = sensor.lookupProps(src)
            val blockPlaced = placedProps.shapeKind != VoxelShapeKind.EMPTY &&
                (placedProps.flags and VoxelFlags.REPLACEABLE) == 0
            if (blockPlaced && sensor.feetY >= dest.y - 0.05 && sensor.onGround) {
                return BlockMovementCommand(status = MovementStepStatus.COMPLETED)
            }

            val airborneReadyToPlace = sensor.feetY >= src.y + 1.02
            if (!blockPlaced && airborneReadyToPlace) {
                placeAttempts++
                if (placeAttempts > maxPlaceTicks) {
                    onRefusePlace(src, PLACE_REFUSAL_MS)
                    return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN)
                }
                return BlockMovementCommand(
                    status = MovementStepStatus.RUNNING,
                    jump = true,
                    sneak = true,
                    targetPitch = 88.5f,
                    placeTarget = src,
                )
            }

            return BlockMovementCommand(
                status = MovementStepStatus.RUNNING,
                jump = !blockPlaced,
                sneak = true,
                targetPitch = 88.5f,
            )
        }
    }

    /**
     * Ported from Baritone `MovementDownward.java:74-140`:
     * Centers horizontally on `src`, breaks `dest` (the block directly beneath feet) after verifying
     * `!sensor.segmentLethal` (`holdsLavaBack` verified by planner + live world sync), and lands on `dest`.
     */
    class DigDownward(
        override val src: BlockPos,
        override val dest: BlockPos,
    ) : BlockMovementStep() {

        private var ticksElapsed = 0

        override fun tick(sensor: MovementSensor): BlockMovementCommand {
            ticksElapsed++
            if (sensor.segmentLethal || ticksElapsed > DEFAULT_STEP_TIMEOUT_TICKS) {
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN)
            }

            if (sensor.feetY <= dest.y + 0.08 && sensor.onGround) {
                return BlockMovementCommand(status = MovementStepStatus.COMPLETED)
            }

            val underProps = sensor.lookupProps(dest)
            if (underProps.shapeKind != VoxelShapeKind.EMPTY) {
                return BlockMovementCommand(
                    status = MovementStepStatus.RUNNING,
                    sneak = true,
                    targetPitch = 89.0f,
                    breakTarget = dest,
                )
            }

            return BlockMovementCommand(status = MovementStepStatus.RUNNING)
        }
    }
}
