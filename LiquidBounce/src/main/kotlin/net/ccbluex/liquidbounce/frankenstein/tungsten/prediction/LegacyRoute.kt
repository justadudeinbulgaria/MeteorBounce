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

import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenAbi
import net.ccbluex.liquidbounce.utils.entity.LinearPositionExtrapolation
import net.ccbluex.liquidbounce.utils.entity.PlayerSimulationExtrapolation
import net.ccbluex.liquidbounce.utils.entity.PositionExtrapolation
import net.ccbluex.liquidbounce.utils.entity.SimulatedPlayerCache
import net.ccbluex.liquidbounce.utils.entity.SimulatedPlayerSnapshot
import net.minecraft.world.phys.Vec3

/** How `PositionExtrapolation.getBestForEntity` predicts a target (spec §6.1). */
internal enum class LegacyRoute {
    /** The local player: `local(PRE_TICK)` with its real input. */
    LOCAL,
    /** Another player: `entity(id, GUESSED_INPUT)`. */
    PLAYER,
    /** Anything else: `pos + k * (pos - lastPos)`. */
    LINEAR,
}

internal fun legacyRouteOf(isPlayer: Boolean, isLocalPlayer: Boolean): LegacyRoute = when {
    isPlayer && isLocalPlayer -> LegacyRoute.LOCAL
    isPlayer -> LegacyRoute.PLAYER
    else -> LegacyRoute.LINEAR
}

/**
 * Spec §6.1: players keep [PlayerSimulationExtrapolation] (30-tick clamp, integer rounding) over the cache [simulation]
 * returns; everything else stays linear and never asks for a simulation.
 */
internal inline fun legacyExtrapolationOf(
    route: LegacyRoute,
    pos: Vec3,
    lastPos: Vec3,
    simulation: () -> SimulatedPlayerCache,
): PositionExtrapolation = when (route) {
    LegacyRoute.LINEAR -> LinearPositionExtrapolation(pos, pos.subtract(lastPos))
    LegacyRoute.LOCAL, LegacyRoute.PLAYER -> PlayerSimulationExtrapolation(simulation())
}

/**
 * Spec §6.2 / §5.1: the phase `PlayerSimulationCache.getSimulationForLocalPlayer` asks for. IN_INPUT while a
 * `MovementInputEvent` is dispatching, FINAL_INPUT once this epoch's final input was captured, PRE_TICK before.
 */
internal fun legacyLocalPhase(inInputActive: Boolean, finalCaptured: Boolean): PredictionPhase = when {
    inInputActive -> PredictionPhase.IN_INPUT
    finalCaptured -> PredictionPhase.FINAL_INPUT
    else -> PredictionPhase.PRE_TICK
}

/** Tick [i] as the legacy snapshot type; index 0 keeps the double start position. */
internal fun Trajectory.legacySnapshot(i: Int): SimulatedPlayerSnapshot {
    val f = flags(i)
    return SimulatedPlayerSnapshot(
        pos = pos(i),
        fallDistance = fallDistance(i).toDouble(),
        velocity = velocity(i),
        onGround = f and TungstenAbi.PSF_ON_GROUND != 0,
        clipLedged = f and TungstenAbi.PSF_CLIP_LEDGED != 0,
    )
}

/** Tick [i] as a native state (what `NativePlayerTickSimulator.simulateTicks` returned); yaw, pitch and pose are 0. */
internal fun Trajectory.physicsState(i: Int): PlayerPhysicsSnapshot {
    val f = flags(i)
    fun has(bit: Int) = f and bit != 0
    val p = pos(i)
    val v = velocity(i)
    return PlayerPhysicsSnapshot(
        x = p.x.toFloat(), y = p.y.toFloat(), z = p.z.toFloat(),
        vx = v.x.toFloat(), vy = v.y.toFloat(), vz = v.z.toFloat(),
        fallDistance = fallDistance(i),
        onGround = has(TungstenAbi.PSF_ON_GROUND),
        sprinting = has(TungstenAbi.PSF_SPRINTING),
        sneaking = has(TungstenAbi.PSF_SNEAKING),
        touchingWater = has(TungstenAbi.PSF_TOUCHING_WATER),
        submergedWater = has(TungstenAbi.PSF_SUBMERGED_WATER),
        swimming = has(TungstenAbi.PSF_SWIMMING),
        horizCollision = has(TungstenAbi.PSF_HORIZ_COLLISION),
        vertCollision = has(TungstenAbi.PSF_VERT_COLLISION),
        clipLedged = has(TungstenAbi.PSF_CLIP_LEDGED),
        hitLethalHazard = has(TungstenAbi.PSF_HIT_LETHAL_HAZARD),
        touchedLava = has(TungstenAbi.PSF_TOUCHED_LAVA),
        climbing = has(TungstenAbi.PSF_CLIMBING),
        fallDamaged = has(TungstenAbi.PSF_FALL_DAMAGED),
        slowFalling = has(TungstenAbi.PSF_SLOW_FALLING),
        gliding = has(TungstenAbi.PSF_GLIDING),
        hazardBits = hazardBits(i),
        eyeHeight = eyeHeight(i),
        supported = has(TungstenAbi.PSF_SUPPORTED),
    )
}

/**
 * Spec §6.3: `ThunderPredictUtility.predictTrajectoryCached`'s contract. Ticks 1..[ticks] (index 0 dropped) of a
 * NATIVE trajectory; empty for any other source or a shorter trajectory, which callers read as "no native forecast".
 */
internal fun nativeStates(t: Trajectory, ticks: Int): List<PlayerPhysicsSnapshot> {
    if (ticks <= 0 || t.source != TrajectorySource.NATIVE || t.ticks < ticks) return emptyList()
    return List(ticks) { t.physicsState(it + 1) }
}

/**
 * Spec §6.4 off-thread read: this epoch's entry for [key] holding [ticks] ticks, else the previous epoch's one
 * shifted by a tick (it then needs `ticks + 1`), each only while the global and the subject generation are those the
 * entry was published under, and only when the entry is NATIVE. Null means the snapshot does not carry the entry:
 * the adapter keeps today's JVM path.
 */
internal fun readLegacySnapshot(snapshot: PredictionSnapshot, epochs: EpochView, key: SnapshotKey, ticks: Int): Trajectory? {
    if (snapshot.globalGeneration != epochs.globalGeneration) return null
    val entry = snapshot.entry(key)?.takeIf { it.subjectGeneration == epochs.subjectGeneration(key.subject) }
        ?: return null
    // Only native entries: a JVM-sourced one is float, where today's JVM path is exact doubles (spec §6.2).
    val t = entry.trajectory.takeIf { it.source == TrajectorySource.NATIVE } ?: return null
    return when (epochs.epoch) {
        snapshot.epoch -> t.takeIf { it.ticks >= ticks }
        snapshot.epoch + 1 -> t.takeIf { it.ticks >= ticks + 1 }?.shifted()
        else -> null
    }
}
