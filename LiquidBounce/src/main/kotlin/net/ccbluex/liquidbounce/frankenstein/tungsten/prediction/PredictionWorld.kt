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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import net.ccbluex.liquidbounce.frankenstein.tungsten.BallisticAbi
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.aiming.resolveMovementYaw
import net.minecraft.world.phys.Vec3

/** A rollout start: the native state plus the exact (double) position and the entity id the rollout ignores. */
internal class StartState(
    val state: PlayerPhysicsSnapshot,
    val x: Double,
    val y: Double,
    val z: Double,
    val ignoreEntityId: Int,
)

/** The local input for a query after phase resolution (spec §5.1); [phase] is the phase actually used. */
internal class LocalInput(val control: NativeControlInput, val yaw: Float, val phase: PredictionPhase)

/** Merged provider overrides and the exact module name of each provider that answered. */
internal class ProviderOverrides(val overrides: SimOverrides, val excused: Set<String>)

/**
 * What the world knows about an entity. [model] is the AUTO resolution, [control] is null for non-players,
 * [nativeBlocker] is the §7.1 fallback reason specific to this entity.
 */
internal class EntityObservation(
    val start: StartState,
    val lastPos: Vec3,
    val control: NativeControlInput?,
    val model: EntityModel,
    val nativeBlocker: String?,
    val ballistic: BallisticAbi,
)

/** Everything the prediction engine reads from the game; tests supply a fake over a hand-built native context. */
internal interface PredictionWorld {
    fun ctx(): Long
    fun isGameThread(): Boolean
    fun isMirrored(x: Double, z: Double): Boolean
    fun localStart(): StartState?
    fun localInput(phase: PredictionPhase): LocalInput
    fun localNativeBlocker(excused: Set<String>): String?
    fun localOverrides(): ProviderOverrides
    fun entity(id: Int): EntityObservation?
    /** The surface supporting a player's footprint whose feet probe is at ([x], [y], [z]). */
    fun landingSurface(x: Double, y: Double, z: Double): LandingSurface
    fun livePosition(subject: Subject): Vec3?
    fun minY(): Int
}

/** Reader of the epoch and generation counters ([EpochState], [PredictionEpoch]). */
internal interface EpochView {
    val epoch: Long
    val globalGeneration: Long
    fun subjectGeneration(s: Subject): Long
}

/**
 * Spec §5.1 phase resolution. Each input is paired with the yaw it moves along: [preTick] is the previous epoch's
 * final input and [preTickYaw] the movement yaw captured with it, [inInput] the input of the dispatching
 * `MovementInputEvent` and [inInputYaw] its movement yaw ([inInputMovementYaw]), [finalInput] this epoch's captured
 * final input with [finalYaw]; a phase not reached yet falls back.
 */
internal fun resolveLocalInput(
    phase: PredictionPhase,
    preTick: NativeControlInput,
    preTickYaw: Float,
    inInput: NativeControlInput?,
    inInputYaw: Float,
    finalInput: NativeControlInput?,
    finalYaw: Float,
): LocalInput {
    val pre = LocalInput(preTick, preTickYaw, PredictionPhase.PRE_TICK)
    val live = inInput?.let { LocalInput(it, inInputYaw, PredictionPhase.IN_INPUT) }
    return when (phase) {
        PredictionPhase.PRE_TICK, PredictionPhase.POST_MOVE -> pre
        PredictionPhase.IN_INPUT -> live ?: pre
        PredictionPhase.FINAL_INPUT ->
            finalInput?.let { LocalInput(it, finalYaw, PredictionPhase.FINAL_INPUT) } ?: live ?: pre
    }
}

/**
 * The yaw the untransformed `MovementInputEvent` keys move along. SILENT rotates the keys later (the transform
 * cancels the managed yaw), so raw keys go along the camera yaw; STRICT / CHANGE_LOOK keep the keys and move along
 * the managed yaw; OFF, or no managed rotation, is the camera yaw.
 */
internal fun inInputMovementYaw(cameraYaw: Float, managedYaw: Float, correction: MovementCorrection?): Float =
    if (correction == MovementCorrection.SILENT) cameraYaw else resolveMovementYaw(cameraYaw, managedYaw, correction)

private const val AIR_FRICTION = 0.91f
private const val DEFAULT_SLIPPERINESS = 0.6f
private const val GRAVITY = 0.08f
private const val VERTICAL_DRAG = 0.98f

/**
 * Converts a velocity holding the observed position delta into vanilla's stored velocity, as
 * `storedVelocityFromDelta` in the native bridge does: the delta is what moved the player, the stored value is what
 * remains after that tick's friction and gravity.
 */
internal fun PlayerPhysicsSnapshot.withStoredVelocity(slipperiness: Float): PlayerPhysicsSnapshot {
    val slip = if (slipperiness > 0f) slipperiness else DEFAULT_SLIPPERINESS
    val friction = if (onGround) slip * AIR_FRICTION else AIR_FRICTION
    return copy(vx = vx * friction, vy = (vy - GRAVITY) * VERTICAL_DRAG, vz = vz * friction)
}
