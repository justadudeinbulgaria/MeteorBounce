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
import net.ccbluex.liquidbounce.frankenstein.tungsten.BatchJobSpec
import net.ccbluex.liquidbounce.frankenstein.tungsten.BatchResult
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.SimOverridesAbi
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenPredictionNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.simulateBatch
import net.ccbluex.liquidbounce.frankenstein.tungsten.worldChangedSince
import net.ccbluex.liquidbounce.frankenstein.tungsten.worldVersion
import kotlin.math.min

/** Native `model` values of a batch job. */
internal const val NATIVE_MODEL_PLAYER = 0
internal const val NATIVE_MODEL_BALLISTIC = 2

/** Inputs for ticks `from until from + count`; the native side repeats the last one when the list is shorter. */
internal fun interface InputSource {
    fun inputs(from: Int, count: Int): List<NativeControlInput>
}

internal fun inputSourceOf(plan: ControlPlan, observed: NativeControlInput): InputSource = when (plan) {
    ControlPlan.Observed -> InputSource { _, _ -> listOf(observed) }
    is ControlPlan.Constant -> InputSource { _, _ -> listOf(plan.c) }
    is ControlPlan.PerTick -> {
        require(plan.c.isNotEmpty()) { "empty per-tick plan" }
        InputSource { from, count ->
            val last = plan.c.size - 1
            if (from >= last) listOf(plan.c[last]) else plan.c.slice(from until min(plan.c.size, from + count))
        }
    }
    is ControlPlan.Piecewise -> {
        require(plan.segs.isNotEmpty()) { "empty piecewise plan" }
        InputSource { from, count -> piecewiseInputs(plan.segs, from, count) }
    }
}

private fun piecewiseInputs(segs: List<Pair<Int, NativeControlInput>>, from: Int, count: Int): List<NativeControlInput> {
    fun at(tick: Int) = (segs.lastOrNull { it.first <= tick } ?: segs.first()).second
    val lastChange = segs.last().first
    if (from >= lastChange) return listOf(segs.last().second)
    return List(min(count, lastChange - from + 1)) { at(from + it) }
}

/** The memo identity of a plan: observed input hashes the input it resolved to. */
internal fun planKeyOf(plan: ControlPlan, observed: NativeControlInput): Long =
    if (plan === ControlPlan.Observed) ControlPlan.inputHash(observed) else plan.planHash

/** One job for [PredictionBatcher]. */
internal class RolloutRequest(
    val start: PlayerPhysicsSnapshot,
    val inputs: List<NativeControlInput>,
    val ticks: Int,
    val ignoreEntityId: Int,
    val model: Int,
    val overrides: SimOverridesAbi,
    val ballistic: BallisticAbi?,
)

/**
 * The per-job half of the native `batchArgsValid`: one job it rejects fails the whole call, so such a job is never
 * sent and falls back on its own.
 */
internal fun RolloutRequest.isNativeValid(): Boolean = when {
    ticks !in 1..TungstenNative.MAX_FORWARD_SIM_TICKS || inputs.isEmpty() -> false
    model == NATIVE_MODEL_PLAYER -> true
    model == NATIVE_MODEL_BALLISTIC -> ballistic != null && ballistic.halfWidth > 0f && ballistic.height > 0f
    else -> false
}

internal class RolloutOutput(val batch: BatchResult, val job: Int) {
    val ticks: Int get() = batch.ticks[job]
    val lastState: PlayerPhysicsSnapshot get() = batch.lastStates[job]
}

/** Runs requests in as few native calls as the capacity limits allow; a failed call leaves its slots null. */
internal class PredictionBatcher(private val stats: PredictionStats) {

    /** Invalid requests ([isNativeValid]) are left null without a native call; the rest are batched. */
    fun run(ctx: Long, requests: List<RolloutRequest>): Array<RolloutOutput?> {
        val out = arrayOfNulls<RolloutOutput>(requests.size)
        val slots = requests.indices.filter { requests[it].isNativeValid() }
        val valid = slots.map { requests[it] }
        val validOut = arrayOfNulls<RolloutOutput>(valid.size)
        var from = 0
        while (from < valid.size) {
            val to = batchEnd(valid, from)
            runBatch(ctx, valid.subList(from, to), from, validOut)
            from = to
        }
        slots.forEachIndexed { i, slot -> out[slot] = validOut[i] }
        return out
    }

    private fun batchEnd(requests: List<RolloutRequest>, from: Int): Int {
        var states = 0
        var inputs = 0
        var to = from
        while (to < requests.size && to - from < TungstenPredictionNative.MAX_JOBS) {
            val r = requests[to]
            val fits = states + r.ticks <= TungstenPredictionNative.MAX_STATES &&
                inputs + r.inputs.size <= TungstenPredictionNative.MAX_INPUTS
            if (!fits) break
            states += r.ticks
            inputs += r.inputs.size
            to++
        }
        return to
    }

    private fun runBatch(ctx: Long, batch: List<RolloutRequest>, slotBase: Int, out: Array<RolloutOutput?>) {
        val inputs = ArrayList<NativeControlInput>()
        val jobs = batch.mapIndexed { i, r ->
            val offset = inputs.size
            inputs += r.inputs
            BatchJobSpec(
                startIndex = i, model = r.model, ticks = r.ticks, inputOffset = offset, inputCount = r.inputs.size,
                ignoreEntityId = r.ignoreEntityId, overrides = r.overrides, ballistic = r.ballistic,
            )
        }
        stats.nativeCalls++
        val result = stats.timedNative { TungstenNative.simulateBatch(ctx, batch.map { it.start }, jobs, inputs) } ?: return
        stats.simulatedTicks += batch.sumOf { it.ticks.toLong() }
        batch.indices.forEach { out[slotBase + it] = RolloutOutput(result, it) }
    }
}

/** One memoised rollout to obtain: everything needed to compute it from scratch or to extend it. */
internal class RolloutSpec(
    val key: MemoKey,
    val start: StartState,
    val inputs: InputSource,
    val model: Int,
    val overrides: SimOverrides,
    val ballistic: BallisticAbi?,
)

/** Memo-aware batch assembly: hits are answered, misses and extensions go out in one call (spec §5.2, §5.3). */
internal class MemoRollouts(
    private val memo: PredictionMemo,
    private val batcher: PredictionBatcher,
    private val stats: PredictionStats,
) {

    /** One rollout to run; [aliases] are further slots asking for the same memo key in the same fetch. */
    private class Work(val slot: Int, val spec: RolloutSpec, val base: MemoEntry?, var bucket: Int) {
        val aliases = ArrayList<Int>()

        fun request(): RolloutRequest {
            val from = base?.ticks ?: 0
            // The velocity override belongs to tick 0 only; jump and step overrides hold for the whole rollout.
            val overrides = if (base != null) spec.overrides.copy(velocity = null) else spec.overrides
            return RolloutRequest(
                base?.lastState ?: spec.start.state, spec.inputs.inputs(from, bucket - from), bucket - from,
                spec.start.ignoreEntityId, spec.model, overrides.toAbi(), spec.ballistic,
            )
        }

        fun complete(out: RolloutOutput, version: Long): MemoEntry {
            val trajectory = base?.trajectory?.extendedBy(out) ?: spec.start.rolloutTrajectory(spec.overrides, out)
            return MemoEntry(trajectory, out.lastState, base?.version ?: version, SweptBounds.of(listOf(trajectory)))
        }
    }

    /**
     * A trajectory of `buckets[i]` ticks for each spec, all memo misses in one batcher run (spec §8); a slot is null
     * when the native call failed. Memo hits are counted here; a miss (and the hits of the slots sharing its key)
     * only once the native answer arrived, since a failed slot's fallback counts its own lookup.
     */
    fun fetch(ctx: Long, specs: List<RolloutSpec>, buckets: List<Int>): Array<Trajectory?> {
        val out = arrayOfNulls<Trajectory>(specs.size)
        val work = ArrayList<Work>()
        val byKey = HashMap<MemoKey, Work>()
        specs.forEachIndexed { slot, spec ->
            val bucket = buckets[slot]
            val entry = memo[spec.key]?.takeUnless { isStale(ctx, it) }
            val same = byKey[spec.key]
            when {
                entry != null && entry.ticks >= bucket -> {
                    stats.hit()
                    out[slot] = entry.view(bucket)
                }
                same != null -> {
                    same.aliases += slot
                    same.bucket = maxOf(same.bucket, bucket)
                }
                else -> work += Work(slot, spec, entry?.takeIf { it.lastState != null }, bucket)
                    .also { byKey[spec.key] = it }
            }
        }
        if (work.isEmpty()) return out
        val version = TungstenNative.worldVersion(ctx)
        val outputs = batcher.run(ctx, work.map { it.request() })
        work.forEachIndexed { i, item ->
            // A failed slot is counted by the fallback that answers it instead: one lookup, one count.
            val output = outputs[i] ?: return@forEachIndexed
            stats.miss()
            repeat(item.aliases.size) { stats.hit() }
            val entry = item.complete(output, version)
            memo.put(item.spec.key, entry)
            out[item.slot] = entry.view(buckets[item.slot])
            for (alias in item.aliases) out[alias] = entry.view(buckets[alias])
        }
        return out
    }

    fun isStale(ctx: Long, entry: MemoEntry): Boolean {
        val bounds = entry.bounds ?: return false
        return changedSince(ctx, entry.version, bounds)
    }

    fun changedSince(ctx: Long, version: Long, b: SweptBounds): Boolean =
        TungstenNative.worldChangedSince(ctx, version, b.minX, b.minY, b.minZ, b.maxX, b.maxY, b.maxZ)
}
