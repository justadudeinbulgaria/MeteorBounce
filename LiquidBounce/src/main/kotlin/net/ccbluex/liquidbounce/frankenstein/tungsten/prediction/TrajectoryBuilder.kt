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

import net.ccbluex.liquidbounce.frankenstein.tungsten.BatchResult
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenAbi

/** Fills the per-tick arrays of a [Trajectory]; index 0 is the start state. */
internal class TrajectoryBuilder(ticks: Int, private val startX: Double, private val startY: Double, private val startZ: Double) {
    private val n = ticks + 1
    private val xs = FloatArray(n)
    private val ys = FloatArray(n)
    private val zs = FloatArray(n)
    private val vxs = FloatArray(n)
    private val vys = FloatArray(n)
    private val vzs = FloatArray(n)
    private val falls = FloatArray(n)
    private val eyes = FloatArray(n)
    private val flags = IntArray(n)
    private val hazards = IntArray(n)

    fun set(i: Int, s: PlayerPhysicsSnapshot) {
        xs[i] = s.x; ys[i] = s.y; zs[i] = s.z
        vxs[i] = s.vx; vys[i] = s.vy; vzs[i] = s.vz
        falls[i] = s.fallDistance
        eyes[i] = s.eyeHeight
        flags[i] = TungstenAbi.playerFlagsOf(s) or (if (s.supported) TungstenAbi.PSF_SUPPORTED else 0)
        hazards[i] = s.hazardBits
    }

    fun copy(i: Int, batch: BatchResult, job: Int, tick: Int) {
        xs[i] = batch.x(job, tick); ys[i] = batch.y(job, tick); zs[i] = batch.z(job, tick)
        vxs[i] = batch.vx(job, tick); vys[i] = batch.vy(job, tick); vzs[i] = batch.vz(job, tick)
        falls[i] = batch.fallDistance(job, tick)
        eyes[i] = batch.eyeHeight(job, tick)
        flags[i] = batch.flags(job, tick)
        hazards[i] = batch.hazardBits(job, tick)
    }

    fun copy(i: Int, t: Trajectory, from: Int) {
        val p = t.pos(from)
        val v = t.velocity(from)
        xs[i] = p.x.toFloat(); ys[i] = p.y.toFloat(); zs[i] = p.z.toFloat()
        vxs[i] = v.x.toFloat(); vys[i] = v.y.toFloat(); vzs[i] = v.z.toFloat()
        falls[i] = t.fallDistance(from)
        eyes[i] = t.eyeHeight(from)
        flags[i] = t.flags(from)
        hazards[i] = t.hazardBits(from)
    }

    fun build(source: TrajectorySource, reason: String?): Trajectory = Trajectory.of(
        source, startX, startY, startZ, xs, ys, zs, vxs, vys, vzs, falls, eyes, flags, hazards, reason,
    )
}

/** The state a rollout really starts from: a velocity override replaces the state's velocity before tick 0. */
internal fun StartState.effectiveState(ov: SimOverrides): PlayerPhysicsSnapshot {
    val v = ov.velocity ?: return state
    return state.copy(vx = v.x.toFloat(), vy = v.y.toFloat(), vz = v.z.toFloat())
}

/** Zero-horizon answer: the start state alone, nothing simulated. */
internal fun StartState.startOnly(): Trajectory =
    TrajectoryBuilder(0, x, y, z).also { it.set(0, state) }.build(TrajectorySource.CONSTANT, "zero-horizon")

/** Trajectory of a finished rollout from this start. */
internal fun StartState.rolloutTrajectory(ov: SimOverrides, out: RolloutOutput): Trajectory {
    val builder = TrajectoryBuilder(out.ticks, x, y, z)
    builder.set(0, effectiveState(ov))
    for (t in 0 until out.ticks) builder.copy(t + 1, out.batch, out.job, t)
    return builder.build(TrajectorySource.NATIVE, null)
}

/** This trajectory followed by the ticks of [out], which continued from its last state. */
internal fun Trajectory.extendedBy(out: RolloutOutput): Trajectory {
    val builder = TrajectoryBuilder(ticks + out.ticks, startX, startY, startZ)
    for (i in 0..ticks) builder.copy(i, this, i)
    for (t in 0 until out.ticks) builder.copy(ticks + 1 + t, out.batch, out.job, t)
    return builder.build(source, fallbackReason)
}

/** The first [count] ticks of this trajectory. */
internal fun Trajectory.prefix(count: Int): Trajectory {
    if (count >= ticks) return this
    val builder = TrajectoryBuilder(count, startX, startY, startZ)
    for (i in 0..count) builder.copy(i, this, i)
    return builder.build(source, fallbackReason)
}
