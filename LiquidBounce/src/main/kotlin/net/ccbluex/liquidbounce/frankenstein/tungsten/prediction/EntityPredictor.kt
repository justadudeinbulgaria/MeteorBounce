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

import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenPredictionNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.queryHypotheses
import net.ccbluex.liquidbounce.frankenstein.tungsten.worldVersion
import net.minecraft.world.phys.Vec3

/** Remote-entity queries (spec §4): AUTO resolution, batching of memo misses, and hypothesis ensembles. */
internal class EntityPredictor(private val core: PredictionCore) {

    fun query(ids: IntArray, horizon: Int, model: EntityModel): Array<Trajectory> {
        val ticks = Horizons.clamp(horizon)
        if (!core.world.isGameThread()) {
            return Array(ids.size) {
                core.offThread(Subject.Entity(ids[it]), PredictionPhase.PRE_TICK, model == EntityModel.AUTO, ticks)
            }
        }
        core.sync()
        return core.complete(ids.map { prepare(it, ticks, model) }).toTypedArray()
    }

    /**
     * Game thread, after [PredictionCore.sync]; [ticks] is already clamped. [bucket] (at least [ticks]) is the length
     * simulated and memoised.
     */
    fun prepare(id: Int, ticks: Int, requested: EntityModel, bucket: Int = Horizons.bucket(ticks)): PreparedRollout {
        val subject = Subject.Entity(id)
        val obs = core.world.entity(id) ?: return PreparedRollout.done(core.constant(subject, ticks, "unknown-entity"))
        val s = obs.start
        core.positions.publish(subject, core.epochs.epoch, Vec3(s.x, s.y, s.z))
        if (ticks == 0) return PreparedRollout.done(s.startOnly())
        val model = resolve(requested, obs)
        if (model == EntityModel.LINEAR) return PreparedRollout.done(linear(obs, bucket))

        val control = obs.control
        val guessed = model == EntityModel.GUESSED_INPUT && control != null
        val planHash = if (guessed) ControlPlan.inputHash(control!!) else 0L
        val key = core.key(subject, PredictionPhase.PRE_TICK, planHash, SimOverrides.NONE.ovHash, model)
        val spec = RolloutSpec(
            key, obs.start,
            InputSource { _, _ -> listOf(control ?: NEUTRAL_CONTROL) },
            if (guessed) NATIVE_MODEL_PLAYER else NATIVE_MODEL_BALLISTIC,
            SimOverrides.NONE,
            if (guessed) null else obs.ballistic,
        )
        val blocker = core.nativeBlocker(obs.start.x, obs.start.z) ?: obs.nativeBlocker
        if (blocker != null) return PreparedRollout.done(jvm(key, obs, model, bucket, blocker))
        val compared = requested == EntityModel.AUTO && core.comparing
        return PreparedRollout.native(
            spec, bucket, { reason -> jvm(key, obs, model, bucket, reason) },
            if (compared) { native -> compare(key, obs, model, bucket, native) } else null,
        )
    }

    private fun resolve(requested: EntityModel, obs: EntityObservation): EntityModel = when (requested) {
        EntityModel.AUTO -> obs.model
        EntityModel.GUESSED_INPUT -> if (obs.control != null) requested else obs.model
        else -> requested
    }

    private fun jvm(key: MemoKey, obs: EntityObservation, model: EntityModel, bucket: Int, reason: String) =
        core.fallback(key, bucket, reason) {
            core.jvm.entity(obs, model, bucket, reason)
                ?: Trajectory.constant(obs.start.x, obs.start.y, obs.start.z, bucket, reason)
        }

    /** Compare: the same rollout on the JVM side, off the governor's ledger; the actual position resolves later. */
    private fun compare(key: MemoKey, obs: EntityObservation, model: EntityModel, bucket: Int, native: Trajectory) {
        if (native.source != TrajectorySource.NATIVE || !core.compare.claim(key)) return
        val jvm = core.governor.excluded { core.jvm.entity(obs, model, bucket, PredictionCore.COMPARE) }
        core.compare.recordRemote(core.epochs.epoch, obs.start.ignoreEntityId, native, jvm)
    }

    /** `pos + k * (pos - lastPos)`: today's behaviour for walking mobs, never native. */
    private fun linear(obs: EntityObservation, ticks: Int): Trajectory {
        val s = obs.start
        val dx = s.x - obs.lastPos.x
        val dy = s.y - obs.lastPos.y
        val dz = s.z - obs.lastPos.z
        val n = ticks + 1
        return Trajectory.of(
            TrajectorySource.LINEAR, s.x, s.y, s.z,
            FloatArray(n) { (s.x + it * dx).toFloat() },
            FloatArray(n) { (s.y + it * dy).toFloat() },
            FloatArray(n) { (s.z + it * dz).toFloat() },
            vxs = FloatArray(n) { dx.toFloat() },
            vys = FloatArray(n) { dy.toFloat() },
            vzs = FloatArray(n) { dz.toFloat() },
            fallbackReason = "linear",
        )
    }

    fun ensemble(id: Int, horizon: Int, k: Int): Ensemble {
        val ticks = Horizons.clamp(horizon)
        val count = k.coerceIn(1, TungstenPredictionNative.MAX_HYP_K)
        fun single() = Ensemble.single(query(intArrayOf(id), ticks, EntityModel.AUTO)[0])
        if (count == 1 || ticks == 0 || !core.world.isGameThread()) return single()
        core.sync()
        val obs = core.world.entity(id) ?: return single()
        val eligible = obs.model == EntityModel.GUESSED_INPUT && obs.nativeBlocker == null &&
            core.nativeBlocker(obs.start.x, obs.start.z) == null
        if (!eligible) return single()
        return hypotheses(id, count, Horizons.bucket(ticks)) ?: single()
    }

    private fun hypotheses(id: Int, k: Int, bucket: Int): Ensemble? {
        val ctx = core.world.ctx()
        val key = core.key(
            Subject.Entity(id), PredictionPhase.PRE_TICK, k.toLong(), SimOverrides.NONE.ovHash, EntityModel.GUESSED_INPUT,
        )
        core.memo.ensemble(key)
            ?.takeIf { it.ticks >= bucket && !core.rollouts.changedSince(ctx, it.version, it.bounds) }
            ?.let { return it.ensemble }

        val version = TungstenNative.worldVersion(ctx)
        val ensemble = simulateHypotheses(ctx, id, k, bucket) ?: return null
        val entry = EnsembleEntry(ensemble, bucket, version, SweptBounds.of(ensemble.trajectories))
        core.memo.putEnsemble(key, entry)
        return ensemble
    }

    /** One hypothesis query plus one batch; null when there are none or the native call failed. */
    private fun simulateHypotheses(ctx: Long, id: Int, k: Int, bucket: Int): Ensemble? {
        core.stats.hypothesisCalls++
        val set = core.stats.timedNative { TungstenNative.queryHypotheses(ctx, intArrayOf(id), k) }?.firstOrNull()
            ?: return null
        if (set.controls.isEmpty()) return null
        val s = set.start
        val start = StartState(s, s.x.toDouble(), s.y.toDouble(), s.z.toDouble(), id)
        val requests = set.controls.map { control ->
            RolloutRequest(s, listOf(control), bucket, id, NATIVE_MODEL_PLAYER, SimOverrides.NONE.toAbi(), null)
        }
        val outputs = core.batcher.run(ctx, requests)
        val trajectories = outputs.map { out -> start.rolloutTrajectory(SimOverrides.NONE, out ?: return null) }
        return Ensemble(trajectories, set.weights, set.kinds)
    }
}
