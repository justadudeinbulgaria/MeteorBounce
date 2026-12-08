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
import net.minecraft.core.Direction
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal const val MAX_INTERACT_REACH = 4.5
internal const val DEFAULT_AIM_TOLERANCE_DEG = 8.0f
private const val MOVE_AXIS_DEADBAND = 0.38
private const val FACE_VISIBILITY_MIN_DOT = 0.0

/** Wraps an angle difference in degrees into `[-180, 180)`. */
internal fun wrapAngleDeltaDeg(deg: Float): Float {
    var d = deg % 360.0f
    if (d >= 180.0f) d -= 360.0f
    if (d < -180.0f) d += 360.0f
    return d
}

/** True when current aim `(currentYaw, currentPitch)` is within [maxErrDeg] of target look angles. */
internal fun isAimAligned(
    currentYaw: Float,
    currentPitch: Float,
    targetYaw: Float,
    targetPitch: Float,
    maxErrDeg: Float = DEFAULT_AIM_TOLERANCE_DEG,
): Boolean {
    val yawErr = abs(wrapAngleDeltaDeg(targetYaw - currentYaw))
    val pitchErr = abs(targetPitch - currentPitch)
    return yawErr <= maxErrDeg && pitchErr <= maxErrDeg
}

/**
 * Projects a desired world-space horizontal displacement `(moveDx, moveDz)` onto Minecraft's
 * yaw basis matching `PlayerPhysics.cpp:187-204, 442-444` and `TungstenExecutor.toDirectionalInput`:
 * - forward unit vector = `(-sin(yaw), cos(yaw))`
 * - right unit vector (`strafe = +1`) = `(-cos(yaw), -sin(yaw))`
 * - left unit vector (`strafe = -1`) = `(+cos(yaw), +sin(yaw))`
 *
 * @return `Pair(forward, strafe)` with each axis in `-1, 0, +1`.
 */
internal fun computeRelativeMoveInput(moveDx: Double, moveDz: Double, facingYawDeg: Float): Pair<Int, Int> {
    val len = hypot(moveDx, moveDz)
    if (len < 1e-4) return 0 to 0
    val nx = moveDx / len
    val nz = moveDz / len
    val rad = Math.toRadians(facingYawDeg.toDouble())
    val sinY = sin(rad)
    val cosY = cos(rad)
    val fwdDot = nx * (-sinY) + nz * cosY
    val rightDot = nx * (-cosY) + nz * (-sinY)
    val forward = when {
        fwdDot > MOVE_AXIS_DEADBAND -> 1
        fwdDot < -MOVE_AXIS_DEADBAND -> -1
        else -> 0
    }
    val strafe = when {
        rightDot > MOVE_AXIS_DEADBAND -> 1
        rightDot < -MOVE_AXIS_DEADBAND -> -1
        else -> 0
    }
    return forward to strafe
}

internal data class SupportFaceCandidate(
    val supportPos: BlockPos,
    val face: Direction,
    val hitVec: Vec3,
)

private fun supportFaceTier(
    neighbor: BlockPos,
    face: Direction,
    preferredSupportPos: BlockPos?,
    preferTopFace: Boolean,
): Int = when {
    preferTopFace && neighbor == preferredSupportPos && face == Direction.UP -> 0
    !preferTopFace && neighbor == preferredSupportPos && face.axis.isHorizontal -> 0
    preferTopFace && face == Direction.UP -> 1
    !preferTopFace && face.axis.isHorizontal -> 1
    face == Direction.UP -> 2
    else -> 3
}

/**
 * Selects the best reachable and strictly front-facing player-visible solid support face adjacent to [target].
 * Rejects faces outside [maxReach], back-facing or coplanar faces (`(eye - hitVec).dot(faceNormal) <= 0.0`),
 * and occluded faces failing [hasLineOfSight], preferring horizontal faces on [preferredSupportPos] (`src.below()`)
 * when bridging and the `UP` face of [preferredSupportPos] when pillaring.
 */
@Suppress("LongParameterList")
internal fun selectSupportFace(
    target: BlockPos,
    eye: Vec3,
    preferredSupportPos: BlockPos?,
    preferTopFace: Boolean,
    canPlaceAgainst: (BlockPos) -> Boolean,
    maxReach: Double = MAX_INTERACT_REACH,
    hasLineOfSight: (Vec3, BlockPos, Direction) -> Boolean = { _, _, _ -> true },
): SupportFaceCandidate? {
    val maxReachSq = maxReach * maxReach
    var best: SupportFaceCandidate? = null
    var bestTier = Int.MAX_VALUE
    var bestVisDot = Double.NEGATIVE_INFINITY
    for (dir in Direction.entries) {
        val neighbor = target.relative(dir)
        if (!canPlaceAgainst(neighbor)) continue
        val face = dir.opposite
        val hitVec = Vec3(
            neighbor.x + 0.5 + face.stepX * 0.5,
            neighbor.y + 0.5 + face.stepY * 0.5,
            neighbor.z + 0.5 + face.stepZ * 0.5,
        )
        val visDot = (eye.x - hitVec.x) * face.stepX +
            (eye.y - hitVec.y) * face.stepY +
            (eye.z - hitVec.z) * face.stepZ
        if (eye.distanceToSqr(hitVec) > maxReachSq || visDot <= FACE_VISIBILITY_MIN_DOT) continue
        if (!hasLineOfSight(hitVec, neighbor, face)) continue
        val tier = supportFaceTier(neighbor, face, preferredSupportPos, preferTopFace)
        if (tier < bestTier || (tier == bestTier && visDot > bestVisDot)) {
            bestTier = tier
            bestVisDot = visDot
            best = SupportFaceCandidate(neighbor, face, hitVec)
        }
    }
    return best
}

/**
 * Short post-place RTT cooldown tracker preventing bridging/pillaring from spamming `useItemOn`
 * every single tick while waiting for server block-update confirmation.
 */
internal class PlaceCooldownTracker(
    val cooldownTicks: Int = BlockMovementStep.PLACE_RTT_COOLDOWN_TICKS,
) {
    private var nextAllowedTick: Int = Int.MIN_VALUE

    fun isCoolingDown(currentTick: Int): Boolean = currentTick < nextAllowedTick

    fun recordPlacement(currentTick: Int) {
        nextAllowedTick = currentTick + cooldownTicks.coerceAtLeast(1)
    }

    fun reset() {
        nextAllowedTick = Int.MIN_VALUE
    }
}

/**
 * Temporary blacklist for unbreakable, server-protected, or timed-out block breaks (analogous to
 * native `PlaceRefusalTable`) so Tungsten detours cleanly instead of looping forever.
 */
internal class BreakRefusalTable {
    private val refusedUntil = ConcurrentHashMap<BlockPos, Long>()

    fun refuseForMs(
        pos: BlockPos,
        durationMs: Long = BlockMovementStep.BREAK_REFUSAL_MS,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        refusedUntil[pos.immutable()] = nowMs + durationMs.coerceAtLeast(1L)
    }

    fun isRefused(pos: BlockPos, nowMs: Long = System.currentTimeMillis()): Boolean {
        val until = refusedUntil[pos] ?: return false
        if (until <= nowMs) {
            refusedUntil.remove(pos, until)
            return false
        }
        return true
    }

    fun clearPos(pos: BlockPos) {
        refusedUntil.remove(pos)
    }

    fun drainExpired(nowMs: Long = System.currentTimeMillis()): List<BlockPos> {
        val expired = ArrayList<BlockPos>()
        for ((pos, until) in refusedUntil) {
            if (until <= nowMs && refusedUntil.remove(pos, until)) {
                expired.add(pos)
            }
        }
        return expired
    }

    fun activePositions(nowMs: Long = System.currentTimeMillis()): Set<BlockPos> {
        val active = HashSet<BlockPos>()
        for ((pos, until) in refusedUntil) {
            if (until > nowMs) {
                active.add(pos)
            }
        }
        return active
    }

    fun clear() {
        refusedUntil.clear()
    }
}

internal enum class OpenAttemptOutcome {
    CLICK_ALLOWED,
    ON_COOLDOWN,
    REFUSED,
}

/**
 * Tracks door/fence-gate/trapdoor open attempts with per-block cooldown and temporary refusal
 * when a server protection plugin locks the door so Tungsten stops spamming and falls back cleanly.
 */
@Suppress("MagicNumber")
internal class OpenRefusalTable(
    private val cooldownTicks: Int = DEFAULT_COOLDOWN_TICKS,
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val refusalMs: Long = DEFAULT_REFUSAL_MS,
) {
    private data class AttemptState(val count: Int, val cooldownUntilTick: Int)

    private val attempts = ConcurrentHashMap<BlockPos, AttemptState>()
    private val refusedUntil = ConcurrentHashMap<BlockPos, Long>()

    fun isRefused(pos: BlockPos, nowMs: Long = System.currentTimeMillis()): Boolean {
        val until = refusedUntil[pos] ?: return false
        if (until <= nowMs) {
            refusedUntil.remove(pos, until)
            return false
        }
        return true
    }

    fun canAttemptOpen(pos: BlockPos, currentTick: Int, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (isRefused(pos, nowMs)) return false
        val state = attempts[pos] ?: return true
        return currentTick >= state.cooldownUntilTick
    }

    fun recordAttempt(pos: BlockPos, currentTick: Int, nowMs: Long = System.currentTimeMillis()): OpenAttemptOutcome {
        val key = pos.immutable()
        if (isRefused(key, nowMs)) return OpenAttemptOutcome.REFUSED
        val prev = attempts[key]
        if (prev != null && currentTick < prev.cooldownUntilTick) {
            return OpenAttemptOutcome.ON_COOLDOWN
        }
        if (prev != null && prev.count >= maxAttempts) {
            attempts.remove(key)
            refusedUntil[key] = nowMs + refusalMs
            return OpenAttemptOutcome.REFUSED
        }
        if (attempts.size > 64) {
            attempts.entries.removeIf { it.value.cooldownUntilTick + cooldownTicks * 4 < currentTick }
        }
        attempts[key] = AttemptState(count = (prev?.count ?: 0) + 1, cooldownUntilTick = currentTick + cooldownTicks)
        return OpenAttemptOutcome.CLICK_ALLOWED
    }

    fun clearPos(pos: BlockPos) {
        attempts.remove(pos)
        refusedUntil.remove(pos)
    }

    fun clear() {
        attempts.clear()
        refusedUntil.clear()
    }

    companion object {
        const val DEFAULT_COOLDOWN_TICKS = 6
        const val DEFAULT_MAX_ATTEMPTS = 3
        const val DEFAULT_REFUSAL_MS = 60_000L
    }
}

/** Scales step timeout from total estimated tool-aware break ticks so obsidian never times out prematurely. */
@Suppress("MagicNumber")
internal fun computeStepTimeoutTicks(estimatedBreakTicks: Float, hasPlace: Boolean = false): Int {
    if (!estimatedBreakTicks.isFinite() || estimatedBreakTicks <= 0f) {
        return BlockMovementStep.DEFAULT_STEP_TIMEOUT_TICKS
    }
    val breakBudget = ceil(estimatedBreakTicks * 1.6f).toInt()
    val overhead = if (hasPlace) 100 else 80
    return (breakBudget + overhead).coerceIn(
        BlockMovementStep.DEFAULT_STEP_TIMEOUT_TICKS,
        BlockMovementStep.MAX_STEP_TIMEOUT_TICKS,
    )
}

/** Per-block break-attempt timeout derived from estimated break ticks before blacklisting in [BreakRefusalTable]. */
@Suppress("MagicNumber")
internal fun computeBlockBreakLimitTicks(estimatedBlockTicks: Float): Int {
    if (!estimatedBlockTicks.isFinite() || estimatedBlockTicks <= 0f) {
        return BlockMovementStep.DEFAULT_BREAK_TIMEOUT_TICKS
    }
    val scaled = ceil(estimatedBlockTicks * 1.6f).toInt() + 40
    return scaled.coerceIn(
        BlockMovementStep.DEFAULT_BREAK_TIMEOUT_TICKS,
        BlockMovementStep.MAX_STEP_TIMEOUT_TICKS,
    )
}

/**
 * Per-tick sensor view passed into [BlockMovementStep] so deterministic block-interaction state
 * machines can be unit-tested headlessly without a live `LocalPlayer`.
 */
@Suppress("LongParameterList")
data class MovementSensor(
    val feetX: Double,
    val feetY: Double,
    val feetZ: Double,
    val onGround: Boolean,
    val crouchingPose: Boolean,
    val segmentLethal: Boolean,
    val lookupProps: (BlockPos) -> VoxelArchetypeProfile,
    val hasThrowaway: Boolean = true,
    val inWater: Boolean = false,
    val onClimbable: Boolean = false,
)

enum class MovementStepStatus {
    RUNNING,
    COMPLETED,
    ABORTED_REPLAN,
}

@Suppress("LongParameterList")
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
    val moveToX: Double? = null,
    val moveToZ: Double? = null,
)

/**
 * Deterministic Mojmap 1.21.11 block-interaction state machines ported with line citations from:
 * - Baritone `MovementTraverse.java:148-286`, `MovementPillar.java:118-245`, `MovementDownward.java:74-140`,
 *   `PathExecutor.java:295-332`
 * - Tungsten `RouteHazards.java:58-92` (`segmentLethal`), `BreakRules.java:36-68` (`holdsLavaBack`),
 *   `PlaceRules.java:81-114` (G67 60_000 ms refusal memory; G82 thin carpet clear & stance gate)
 */
@Suppress("MagicNumber", "CognitiveComplexMethod", "ReturnCount", "LongParameterList")
sealed class BlockMovementStep {

    abstract val src: BlockPos
    abstract val dest: BlockPos
    abstract fun tick(sensor: MovementSensor): BlockMovementCommand

    /** Called by the executor when aim alignment / missing support / cooldown defers a place click. */
    internal open fun onPlaceDeferred() = Unit

    /** Called by the executor when aim alignment / settle / door-open defers a break click. */
    internal open fun onBreakDeferred() = Unit

    protected var activeBreakPos: BlockPos? = null
    protected var breakAttempts: Int = 0

    protected fun trackBreakOrAbort(
        target: BlockPos,
        maxBreakTicksPerBlock: Int,
        isBreakRefused: (BlockPos) -> Boolean,
        onRefuseBreak: (BlockPos, Long) -> Unit,
    ): Boolean {
        if (isBreakRefused(target)) return false
        if (activeBreakPos != target) {
            activeBreakPos = target
            breakAttempts = 0
        }
        breakAttempts++
        if (breakAttempts > maxBreakTicksPerBlock) {
            onRefuseBreak(target, BREAK_REFUSAL_MS)
            return false
        }
        return true
    }

    protected fun refuseActiveBreakIfStillSolid(
        sensor: MovementSensor,
        onRefuseBreak: (BlockPos, Long) -> Unit,
    ) {
        val pos = activeBreakPos ?: return
        val props = sensor.lookupProps(pos)
        if (needsBreakingForPassage(props)) {
            onRefuseBreak(pos, BREAK_REFUSAL_MS)
        }
    }

    companion object {
        internal fun isPassableShape(shapeKind: VoxelShapeKind): Boolean =
            shapeKind == VoxelShapeKind.EMPTY ||
                shapeKind == VoxelShapeKind.TRAPDOOR_OPEN ||
                shapeKind == VoxelShapeKind.LADDER

        internal fun needsBreakingForPassage(props: VoxelArchetypeProfile): Boolean =
            !isPassableShape(props.shapeKind) || (props.flags and VoxelFlags.COBWEB) != 0

        const val PLACE_REFUSAL_MS = 60_000L
        const val BREAK_REFUSAL_MS = 60_000L
        const val PLACE_RTT_COOLDOWN_TICKS = 3
        const val DEFAULT_PLACE_TIMEOUT_TICKS = 35
        const val DEFAULT_BREAK_TIMEOUT_TICKS = 60
        const val DEFAULT_STEP_TIMEOUT_TICKS = 160
        const val MAX_STEP_TIMEOUT_TICKS = 1200
        internal const val BRIDGE_EDGE_OFFSET = 0.65
        private const val BRIDGE_PLACE_READY_DIST = 0.13
        private const val BRIDGE_PLACE_READY_ALONG = 0.52
        private const val BRIDGE_EDGE_HOLD_TOL = 0.05
        private const val PILLAR_CENTER_TOL = 0.22
        private const val PILLAR_COMPLETE_TOL = 0.45
        private const val DOWNWARD_CENTER_TOL = 0.14
    }

    /**
     * Ported from Baritone `MovementTraverse.java:148-286` + Tungsten `PlaceRules.java:81-114`:
     * - Aborts immediately if `sensor.segmentLethal` turns true (`PathExecutor.java:302`).
     * - Clears queued `toBreak` cells first (with tool-aware timeouts and [onRefuseBreak] fallback).
     * - For sneak-backplace bridging (`placeTarget != null`), walks while sneaking onto the sneak rim
     *   overhang (`BRIDGE_EDGE_OFFSET = 0.65`) so the support side face is genuinely front-facing
     *   (`visDot > 0.0`), waits until `sensor.crouchingPose == true`, aborts cleanly without poisoning
     *   refusals if hotbar has no throwaway blocks, and records a `60_000 ms` refusal via [onRefusePlace].
     * - Completes cleanly on solid ground, in water, or on climbables (`sensor.onGround || sensor.inWater || sensor.onClimbable`).
     */
    class TraverseBreakPlace(
        override val src: BlockPos,
        override val dest: BlockPos,
        val toBreak: List<BlockPos>,
        val placeTarget: BlockPos?,
        private val maxPlaceTicks: Int = DEFAULT_PLACE_TIMEOUT_TICKS,
        private val onRefusePlace: (BlockPos, Long) -> Unit = { _, _ -> },
        private val maxStepTicks: Int = DEFAULT_STEP_TIMEOUT_TICKS,
        private val maxBreakTicksPerBlock: Int = DEFAULT_BREAK_TIMEOUT_TICKS,
        private val isBreakRefused: (BlockPos) -> Boolean = { false },
        private val onRefuseBreak: (BlockPos, Long) -> Unit = { _, _ -> },
    ) : BlockMovementStep() {

        private var ticksElapsed = 0
        private var placeAttempts = 0

        override fun onPlaceDeferred() {
            placeAttempts = (placeAttempts - 1).coerceAtLeast(0)
        }

        override fun onBreakDeferred() {
            breakAttempts = (breakAttempts - 1).coerceAtLeast(0)
        }

        override fun tick(sensor: MovementSensor): BlockMovementCommand {
            ticksElapsed++
            if (sensor.segmentLethal) {
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN, sneak = true)
            }
            if (ticksElapsed > maxStepTicks) {
                refuseActiveBreakIfStillSolid(sensor, onRefuseBreak)
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN, sneak = true)
            }

            // 1. Break any remaining obstructed head/feet blocks (MovementTraverse.java:172-204)
            for (bPos in toBreak) {
                val props = sensor.lookupProps(bPos)
                if (needsBreakingForPassage(props)) {
                    if (!trackBreakOrAbort(bPos, maxBreakTicksPerBlock, isBreakRefused, onRefuseBreak)) {
                        return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN, sneak = placeTarget != null)
                    }
                    return BlockMovementCommand(
                        status = MovementStepStatus.RUNNING,
                        sneak = placeTarget != null,
                        breakTarget = bPos,
                    )
                }
            }
            activeBreakPos = null
            breakAttempts = 0

            // 2. Sneak-bridge if floor at dest is missing (MovementTraverse.java:214-262)
            if (placeTarget != null) {
                val placedProps = sensor.lookupProps(placeTarget)
                val isPlaced = placedProps.shapeKind != VoxelShapeKind.EMPTY &&
                    (placedProps.flags and VoxelFlags.REPLACEABLE) == 0
                if (!isPlaced) {
                    return tickBridgePlace(sensor, placeTarget)
                }
            }

            val supported = sensor.onGround || sensor.inWater || sensor.onClimbable
            val distXZ = hypot(sensor.feetX - (dest.x + 0.5), sensor.feetZ - (dest.z + 0.5))
            if (distXZ <= 0.35 && supported && abs(sensor.feetY - dest.y) <= 0.6) {
                return BlockMovementCommand(status = MovementStepStatus.COMPLETED)
            }

            val needAscendJump = dest.y > src.y && supported && sensor.feetY < dest.y - 0.1
            return BlockMovementCommand(
                status = MovementStepStatus.RUNNING,
                forward = 1,
                jump = needAscendJump,
                sprint = placeTarget == null && dest.y <= src.y && !sensor.inWater && !sensor.onClimbable,
                sneak = false,
                moveToX = dest.x + 0.5,
                moveToZ = dest.z + 0.5,
            )
        }

        private fun tickBridgePlace(sensor: MovementSensor, target: BlockPos): BlockMovementCommand {
            if (!sensor.hasThrowaway) {
                // M2: no throwaway blocks left -> replan immediately without poisoning PlaceRefusalTable
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN, sneak = true)
            }
            if (!sensor.crouchingPose) {
                // Gate movement and placement click until server/client pose is CROUCHING
                return BlockMovementCommand(
                    status = MovementStepStatus.RUNNING,
                    forward = 0,
                    sneak = true,
                )
            }

            val stepDx = (dest.x - src.x).coerceIn(-1, 1)
            val stepDz = (dest.z - src.z).coerceIn(-1, 1)
            val stepLen = hypot(stepDx.toDouble(), stepDz.toDouble()).coerceAtLeast(1.0)
            val edgeX = src.x + 0.5 + stepDx * BRIDGE_EDGE_OFFSET
            val edgeZ = src.z + 0.5 + stepDz * BRIDGE_EDGE_OFFSET
            val distToEdge = hypot(edgeX - sensor.feetX, edgeZ - sensor.feetZ)
            val alongStep = ((sensor.feetX - (src.x + 0.5)) * stepDx + (sensor.feetZ - (src.z + 0.5)) * stepDz) / stepLen
            val needMoveToEdge = distToEdge > BRIDGE_EDGE_HOLD_TOL && alongStep < BRIDGE_EDGE_OFFSET
            val moveX = if (needMoveToEdge) edgeX else null
            val moveZ = if (needMoveToEdge) edgeZ else null

            val readyToPlace = distToEdge <= BRIDGE_PLACE_READY_DIST || alongStep >= BRIDGE_PLACE_READY_ALONG
            if (!readyToPlace) {
                return BlockMovementCommand(
                    status = MovementStepStatus.RUNNING,
                    forward = 1,
                    sneak = true,
                    moveToX = moveX,
                    moveToZ = moveZ,
                )
            }

            placeAttempts++
            if (placeAttempts > maxPlaceTicks) {
                // PlaceRules.java:92-114 (G67): record 60s refusal so A* detours on replan!
                onRefusePlace(target, PLACE_REFUSAL_MS)
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN, sneak = true)
            }
            return BlockMovementCommand(
                status = MovementStepStatus.RUNNING,
                forward = if (needMoveToEdge) 1 else 0,
                sneak = true,
                placeTarget = target,
                moveToX = moveX,
                moveToZ = moveZ,
            )
        }
    }

    /**
     * Ported from Baritone `MovementPillar.java:118-245` + Tungsten G82 (`PlaceRules.java:58-79`):
     * - Refuses / replans if `feetY < src.y - 0.25` (standing inside lower cell).
     * - Centers horizontally onto `(src.x + 0.5, src.z + 0.5)` while `distXZ > 0.22` before pillaring.
     * - Clears `toBreak`, G82 thin `CARPET` / non-replaceable partial at `src`, and `src.above(1..2)`
     *   before jumping and placing.
     */
    class PillarUp(
        override val src: BlockPos,
        override val dest: BlockPos,
        val toBreak: List<BlockPos> = emptyList(),
        private val maxPlaceTicks: Int = DEFAULT_PLACE_TIMEOUT_TICKS,
        private val onRefusePlace: (BlockPos, Long) -> Unit = { _, _ -> },
        private val maxStepTicks: Int = DEFAULT_STEP_TIMEOUT_TICKS,
        private val maxBreakTicksPerBlock: Int = DEFAULT_BREAK_TIMEOUT_TICKS,
        private val isBreakRefused: (BlockPos) -> Boolean = { false },
        private val onRefuseBreak: (BlockPos, Long) -> Unit = { _, _ -> },
    ) : BlockMovementStep() {

        private var ticksElapsed = 0
        private var placeAttempts = 0

        override fun onPlaceDeferred() {
            placeAttempts = (placeAttempts - 1).coerceAtLeast(0)
        }

        override fun onBreakDeferred() {
            breakAttempts = (breakAttempts - 1).coerceAtLeast(0)
        }

        override fun tick(sensor: MovementSensor): BlockMovementCommand {
            ticksElapsed++
            if (sensor.segmentLethal || sensor.feetY < src.y - 0.25) {
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN)
            }
            if (ticksElapsed > maxStepTicks) {
                refuseActiveBreakIfStillSolid(sensor, onRefuseBreak)
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN)
            }

            val centerX = src.x + 0.5
            val centerZ = src.z + 0.5
            val distXZ = hypot(sensor.feetX - centerX, sensor.feetZ - centerZ)
            val feetProps = sensor.lookupProps(src)
            val isThinObstruction = feetProps.shapeKind == VoxelShapeKind.CARPET ||
                (feetProps.shapeKind == VoxelShapeKind.SNOW_LAYER && (feetProps.flags and VoxelFlags.REPLACEABLE) == 0)
            val blockPlaced = !isThinObstruction && feetProps.shapeKind != VoxelShapeKind.EMPTY &&
                (feetProps.flags and VoxelFlags.REPLACEABLE) == 0

            if (blockPlaced && sensor.feetY >= dest.y - 0.05 && sensor.onGround && distXZ <= PILLAR_COMPLETE_TOL) {
                return BlockMovementCommand(status = MovementStepStatus.COMPLETED)
            }
            if ((!blockPlaced && distXZ > PILLAR_CENTER_TOL) || (blockPlaced && distXZ > PILLAR_COMPLETE_TOL)) {
                return BlockMovementCommand(
                    status = MovementStepStatus.RUNNING,
                    sneak = true,
                    moveToX = centerX,
                    moveToZ = centerZ,
                )
            }
            findPillarBreakTarget(sensor, isThinObstruction)?.let { breakPos ->
                return if (!trackBreakOrAbort(breakPos, maxBreakTicksPerBlock, isBreakRefused, onRefuseBreak)) {
                    BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN)
                } else {
                    BlockMovementCommand(status = MovementStepStatus.RUNNING, sneak = true, breakTarget = breakPos)
                }
            }
            activeBreakPos = null
            breakAttempts = 0
            if (!blockPlaced && !sensor.hasThrowaway) {
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN, sneak = true)
            }
            return tickPillarJumpAndPlace(
                sensor = sensor,
                blockPlaced = blockPlaced,
                distXZ = distXZ,
                centerX = centerX,
                centerZ = centerZ,
            )
        }

        private fun tickPillarJumpAndPlace(
            sensor: MovementSensor,
            blockPlaced: Boolean,
            distXZ: Double,
            centerX: Double,
            centerZ: Double,
        ): BlockMovementCommand {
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
                moveToX = if (distXZ > DOWNWARD_CENTER_TOL) centerX else null,
                moveToZ = if (distXZ > DOWNWARD_CENTER_TOL) centerZ else null,
            )
        }

        private fun findPillarBreakTarget(sensor: MovementSensor, isThinObstruction: Boolean): BlockPos? {
            for (bPos in toBreak) {
                if (needsBreakingForPassage(sensor.lookupProps(bPos))) {
                    return bPos
                }
            }
            if (isThinObstruction) return src
            val above1 = src.above(1)
            if (needsBreakingForPassage(sensor.lookupProps(above1))) return above1
            val above2 = src.above(2)
            if (needsBreakingForPassage(sensor.lookupProps(above2))) return above2
            return null
        }
    }

    /**
     * Ported from Baritone `MovementDownward.java:74-140`:
     * Centers horizontally on `src` before and after breaking `dest` (the block directly beneath feet)
     * so the player never stays perched on the 0.3-width hole rim, after verifying `!sensor.segmentLethal`.
     */
    class DigDownward(
        override val src: BlockPos,
        override val dest: BlockPos,
        private val maxStepTicks: Int = DEFAULT_STEP_TIMEOUT_TICKS,
        private val maxBreakTicksPerBlock: Int = DEFAULT_BREAK_TIMEOUT_TICKS,
        private val isBreakRefused: (BlockPos) -> Boolean = { false },
        private val onRefuseBreak: (BlockPos, Long) -> Unit = { _, _ -> },
    ) : BlockMovementStep() {

        private var ticksElapsed = 0

        override fun onBreakDeferred() {
            breakAttempts = (breakAttempts - 1).coerceAtLeast(0)
        }

        override fun tick(sensor: MovementSensor): BlockMovementCommand {
            ticksElapsed++
            if (sensor.segmentLethal) {
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN)
            }
            if (ticksElapsed > maxStepTicks) {
                refuseActiveBreakIfStillSolid(sensor, onRefuseBreak)
                return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN)
            }

            val supported = sensor.onGround || sensor.inWater || sensor.onClimbable
            if (sensor.feetY <= dest.y + 0.08 && supported) {
                return BlockMovementCommand(status = MovementStepStatus.COMPLETED)
            }

            val centerX = src.x + 0.5
            val centerZ = src.z + 0.5
            val distXZ = hypot(sensor.feetX - centerX, sensor.feetZ - centerZ)
            val underProps = sensor.lookupProps(dest)
            if (needsBreakingForPassage(underProps)) {
                if (distXZ > DOWNWARD_CENTER_TOL) {
                    // Center strictly inside the 1x1 column with sneak before digging out the floor
                    return BlockMovementCommand(
                        status = MovementStepStatus.RUNNING,
                        sneak = true,
                        targetPitch = 89.0f,
                        moveToX = centerX,
                        moveToZ = centerZ,
                    )
                }
                if (!trackBreakOrAbort(dest, maxBreakTicksPerBlock, isBreakRefused, onRefuseBreak)) {
                    return BlockMovementCommand(status = MovementStepStatus.ABORTED_REPLAN)
                }
                return BlockMovementCommand(
                    status = MovementStepStatus.RUNNING,
                    sneak = true,
                    targetPitch = 89.0f,
                    breakTarget = dest,
                )
            }
            activeBreakPos = null
            breakAttempts = 0

            // Block beneath is already broken: if perched on the 0.3-width rim, step off toward column center
            // without sneak so vanilla maybeBackOffFromEdge does not pin the hitbox on the adjacent rim.
            if (distXZ > DOWNWARD_CENTER_TOL) {
                return BlockMovementCommand(
                    status = MovementStepStatus.RUNNING,
                    sneak = false,
                    moveToX = centerX,
                    moveToZ = centerZ,
                )
            }

            return BlockMovementCommand(status = MovementStepStatus.RUNNING)
        }
    }
}
