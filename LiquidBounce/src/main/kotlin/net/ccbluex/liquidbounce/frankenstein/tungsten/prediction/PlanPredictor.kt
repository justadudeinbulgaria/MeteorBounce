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

import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput

/** Ad-hoc candidate and landing queries (spec §4): one batch per call, never memoised. */
internal class PlanPredictor(private val core: PredictionCore) {

    /** A resolved start; [input] is null for snapshot starts, which have no JVM equivalent. */
    private class PlanStart(
        val start: StartState,
        val input: LocalInput?,
        val overrides: SimOverrides,
        val blocker: String?,
    )

    fun candidates(start: StartRef, plans: List<ControlPlan>, horizon: Int, ov: SimOverrides): Array<CandidateSummary> {
        val ticks = Horizons.clamp(horizon)
        return rollouts(start, plans, ticks, ov).map(TrajectorySummaries::summarize).toTypedArray()
    }

    fun landing(start: StartRef, plan: ControlPlan, maxTicks: Int): Landing {
        val ticks = Horizons.clamp(maxTicks)
        val trajectory = rollouts(start, listOf(plan), ticks, SimOverrides.NONE)[0]
        // Off-thread the answer is a held position and the block below may not be read: no landing is known.
        if (!core.world.isGameThread()) return TrajectorySummaries.unknownLanding(trajectory)
        val jumpBoost = (start as? StartRef.Snapshot)?.state?.jumpBoostAmp
            ?: core.world.localStart()?.state?.jumpBoostAmp ?: -1
        return TrajectorySummaries.landing(trajectory, core.world, jumpBoost)
    }

    private fun rollouts(start: StartRef, plans: List<ControlPlan>, ticks: Int, ov: SimOverrides): List<Trajectory> {
        if (!core.world.isGameThread()) return plans.map { offThread(start, ticks) }
        core.sync()
        val resolved = resolve(start, ov) ?: return plans.map { core.constant(Subject.Local, ticks, "no-player") }
        if (ticks == 0) return plans.map { resolved.start.startOnly() }
        if (resolved.blocker != null) return plans.map { fallback(resolved, it, ticks, ov, resolved.blocker) }

        val s = resolved.start
        val observed = resolved.input?.control ?: NEUTRAL_CONTROL
        val requests = plans.map { plan ->
            RolloutRequest(
                s.state, inputSourceOf(plan, observed).inputs(0, ticks), ticks,
                s.ignoreEntityId, NATIVE_MODEL_PLAYER, resolved.overrides.toAbi(), null,
            )
        }
        val outputs = core.batcher.run(core.world.ctx(), requests)
        return plans.mapIndexed { i, plan ->
            outputs[i]?.let { s.rolloutTrajectory(resolved.overrides, it) }
                ?: fallback(resolved, plan, ticks, ov, PredictionCore.NATIVE_FAILED)
        }
    }

    private fun resolve(start: StartRef, ov: SimOverrides): PlanStart? = when (start) {
        is StartRef.Snapshot -> {
            val s = start.state
            val state = StartState(s, s.x.toDouble(), s.y.toDouble(), s.z.toDouble(), start.ignoreEntityId)
            PlanStart(state, null, ov, core.nativeBlocker(state.x, state.z))
        }
        is StartRef.Local -> core.resolveLocal(start.phase)?.let { local ->
            val provided = core.world.localOverrides()
            val blocker = core.nativeBlocker(local.start.x, local.start.z)
                ?: core.world.localNativeBlocker(provided.excused)
            PlanStart(local.start, local.input, provided.overrides.overlaidBy(ov), blocker)
        }
    }

    private fun fallback(from: PlanStart, plan: ControlPlan, ticks: Int, ov: SimOverrides, blocker: String): Trajectory {
        val s = from.start
        val supported = from.input != null && ov.isNone
        val reason = if (supported) blocker else PredictionCore.JVM_UNSUPPORTED
        core.stats.count(reason)
        val simulated = if (supported) core.jvm.local(from.input!!, plan, ticks, reason) else null
        return simulated ?: Trajectory.constant(s.x, s.y, s.z, ticks, reason)
    }

    private fun offThread(start: StartRef, ticks: Int): Trajectory = when (start) {
        is StartRef.Local -> core.constant(Subject.Local, ticks, PredictionCore.OFF_THREAD)
        is StartRef.Snapshot -> {
            core.stats.count(PredictionCore.OFF_THREAD)
            val s = start.state
            Trajectory.constant(s.x.toDouble(), s.y.toDouble(), s.z.toDouble(), ticks, PredictionCore.OFF_THREAD)
        }
    }
}

internal val NEUTRAL_CONTROL = NativeControlInput(0, 0, false, false, false, false, false, false, 0f, 0f)
