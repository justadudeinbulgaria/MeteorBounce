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
import net.ccbluex.liquidbounce.frankenstein.tungsten.isPredictionAvailable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.LongAdder
import kotlin.math.abs

/** Clock and settings the engine reads; tests inject a fake clock. */
internal class PredictionTuning(
    val clock: () -> Long = System::nanoTime,
    val tickBudgetMicros: () -> Int = { PredictionGovernor.DEFAULT_BUDGET_MICROS },
    val compareSampleEvery: () -> Int = { DEFAULT_COMPARE_SAMPLE_EVERY },
) {
    companion object {
        const val DEFAULT_COMPARE_SAMPLE_EVERY = 20
    }
}

/**
 * Counters of the prediction engine. The call, tick and native-time counters are written on the game thread only;
 * memo hits / misses and fallback reasons may be counted from any thread.
 */
internal class PredictionStats(private val clock: () -> Long = System::nanoTime) {
    var nativeCalls = 0
    var hypothesisCalls = 0
    var simulatedTicks = 0L
    /** Wall time spent inside native simulation and hypothesis calls. */
    var nativeNanos = 0L
        private set
    private val hitCount = LongAdder()
    private val missCount = LongAdder()
    private val fallbackCounts = ConcurrentHashMap<String, LongAdder>()
    private val offThreadServedCount = LongAdder()

    val fallbacks: Map<String, Long> get() = fallbackCounts.mapValues { it.value.sum() }
    val hits: Long get() = hitCount.sum()
    val misses: Long get() = missCount.sum()
    /** Off-thread reads answered from a snapshot (fresh or STALE_SHIFTED): misses, but not fallbacks. */
    val offThreadServed: Long get() = offThreadServedCount.sum()

    fun count(reason: String) = fallbackCounts.computeIfAbsent(reason) { LongAdder() }.increment()
    fun hit() = hitCount.increment()
    fun miss() = missCount.increment()
    fun servedOffThread() = offThreadServedCount.increment()

    /** Runs a native call, adding its wall time to [nativeNanos]. */
    fun <T> timedNative(block: () -> T): T {
        val start = clock()
        try {
            return block()
        } finally {
            nativeNanos += clock() - start
        }
    }
}

/** A local query after phase resolution. */
internal class ResolvedLocal(val start: StartState, val input: LocalInput)

/**
 * A query prepared on the game thread: either answered already ([done]) or a native rollout ([spec], [bucket]
 * ticks) with the [fallback] for a failed native call and an optional hook run on the native answer (Compare).
 */
internal class PreparedRollout private constructor(
    val done: Trajectory?,
    val spec: RolloutSpec?,
    val bucket: Int,
    val fallback: ((String) -> Trajectory)?,
    val onNative: ((Trajectory) -> Unit)?,
) {
    companion object {
        fun done(t: Trajectory) = PreparedRollout(t, null, 0, null, null)

        fun native(spec: RolloutSpec, bucket: Int, fallback: (String) -> Trajectory, onNative: ((Trajectory) -> Unit)?) =
            PreparedRollout(null, spec, bucket, fallback, onNative)
    }
}

/** State and helpers shared by the query classes. */
internal class PredictionCore(
    val world: PredictionWorld,
    val jvm: JvmPrediction,
    val epochs: EpochView,
    private val tuning: PredictionTuning,
    private val backend: () -> PredictionBackend,
) {
    val stats = PredictionStats(tuning.clock)
    val memo = PredictionMemo()
    val batcher = PredictionBatcher(stats)
    val rollouts = MemoRollouts(memo, batcher, stats)
    val positions = PositionTable()
    val governor = PredictionGovernor(tuning.clock, tuning.tickBudgetMicros)
    val compare = PredictionCompare(epochs)
    val snapshots = SnapshotStore()
    val ledger = TickLedger(stats, governor)
    private var lastBackend: PredictionBackend? = null
    private var positionsEpoch = Long.MIN_VALUE

    val backendNow: PredictionBackend get() = backend()

    /** Compare mode samples this epoch (spec §7.5): only its memoised queries are duplicated on the JVM side. */
    val comparing: Boolean
        get() = backend() == PredictionBackend.COMPARE &&
            epochs.epoch % tuning.compareSampleEvery().coerceAtLeast(1) == 0L

    /**
     * Call first on the game thread: moves the memo to this epoch, drops it when the backend was switched, and
     * republishes the live positions once per epoch.
     */
    fun sync() {
        val current = backend()
        if (current != lastBackend) {
            memo.clear()
            lastBackend = current
        }
        memo.rotate(epochs.epoch)
        if (positionsEpoch != epochs.epoch) refreshPositions()
    }

    /** Game thread only: publishes the local player's and every known subject's live position for this epoch. */
    fun refreshPositions() {
        val epoch = epochs.epoch
        positionsEpoch = epoch
        positions.publish(Subject.Local, epoch, world.livePosition(Subject.Local))
        for (subject in positions.subjects()) {
            if (subject is Subject.Entity) positions.publish(subject, epoch, world.livePosition(subject))
        }
    }

    fun key(subject: Subject, phase: PredictionPhase, planHash: Long, ovHash: Long, model: EntityModel) = MemoKey(
        epochs.epoch, epochs.globalGeneration, epochs.subjectGeneration(subject), phase, subject, planHash, ovHash, model,
    )

    /** Spec §7.1 conditions common to every subject; null when native may run at this position. */
    fun nativeBlocker(x: Double, z: Double): String? = when {
        backend() == PredictionBackend.JVM -> "backend-jvm"
        !TungstenNative.isPredictionAvailable || world.ctx() == 0L -> "native-unavailable"
        abs(x) > MAX_NATIVE_ABS_XZ || abs(z) > MAX_NATIVE_ABS_XZ -> "far"
        !world.isMirrored(x, z) -> "not-mirrored"
        else -> null
    }

    fun resolveLocal(phase: PredictionPhase): ResolvedLocal? {
        val start = world.localStart() ?: return null
        val input = world.localInput(phase)
        val state = start.state.copy(yaw = input.yaw)
        return ResolvedLocal(StartState(state, start.x, start.y, start.z, start.ignoreEntityId), input)
    }

    /**
     * The live position held still; [reason] is counted. Off the game thread the live position is the one last
     * published in [positions]. A subject never published there has no position at all: the answer is then a
     * placeholder CONSTANT at the origin with reason [OFF_THREAD_UNKNOWN], which callers must treat as "no data".
     */
    fun constant(subject: Subject, ticks: Int, reason: String): Trajectory {
        val p = if (world.isGameThread()) {
            world.livePosition(subject)?.also { positions.publish(subject, epochs.epoch, it) }
        } else {
            positions[subject]?.pos ?: return Trajectory.constant(0.0, 0.0, 0.0, ticks, OFF_THREAD_UNKNOWN)
                .also { stats.count(OFF_THREAD_UNKNOWN) }
        }
        stats.count(reason)
        return Trajectory.constant(p?.x ?: 0.0, p?.y ?: 0.0, p?.z ?: 0.0, ticks, reason)
    }

    /** Memoised non-native answer; [reason] is counted when it is actually computed. */
    fun fallback(key: MemoKey, bucket: Int, reason: String, compute: () -> Trajectory): Trajectory {
        memo[key]?.takeIf { it.ticks >= bucket }?.let {
            stats.hit()
            return it.view(bucket)
        }
        stats.miss()
        stats.count(reason)
        return compute().also { memo.put(key, MemoEntry(it, null, 0L, null)) }
    }

    /** Answers [prepared] with at most one native batch for every rollout still to run. */
    fun complete(prepared: List<PreparedRollout>): List<Trajectory> {
        val pending = prepared.filter { it.spec != null }
        val fetched = if (pending.isEmpty()) {
            emptyArray()
        } else {
            rollouts.fetch(world.ctx(), pending.map { it.spec!! }, pending.map { it.bucket })
        }
        var next = 0
        return prepared.map { p ->
            p.done ?: run {
                val native = fetched[next++]
                native?.also { p.onNative?.invoke(it) } ?: p.fallback!!(NATIVE_FAILED)
            }
        }
    }

    /**
     * Off-thread answer (spec §5.4, §7.3): never simulates, always counted as a miss. A default-plan query is served
     * from the snapshots ([fromSnapshots], counted in [PredictionStats.offThreadServed]); anything else is CONSTANT
     * at the last published position, counted as the fallback [OFF_THREAD].
     */
    fun offThread(subject: Subject, phase: PredictionPhase, usesDefaultPlan: Boolean, ticks: Int): Trajectory {
        stats.miss()
        val key = SnapshotKey(subject, if (subject is Subject.Local) phase else PredictionPhase.PRE_TICK)
        val served = if (usesDefaultPlan) fromSnapshots(key, ticks) else null
        if (served == null) return constant(subject, ticks, OFF_THREAD)
        stats.servedOffThread()
        return served
    }

    /**
     * This epoch's snapshot entry for [key] with at least [ticks] ticks, else last epoch's one shifted by a tick
     * (STALE_SHIFTED), each only while the global and the subject generation are unchanged. Shifting drops a tick,
     * so last epoch's entry needs `ticks + 1`: either answer has at least the requested horizon.
     */
    fun fromSnapshots(key: SnapshotKey, ticks: Int): Trajectory? {
        val now = epochs.epoch
        val global = epochs.globalGeneration
        val generation = epochs.subjectGeneration(key.subject)
        fun usable(s: PredictionSnapshot?, needed: Int): Trajectory? = s?.takeIf { it.globalGeneration == global }
            ?.entry(key)?.takeIf { it.subjectGeneration == generation && it.trajectory.ticks >= needed }?.trajectory
        usable(snapshots.ofEpoch(now), ticks)?.let { return it }
        return usable(snapshots.ofEpoch(now - 1), ticks + 1)?.shifted()
    }

    companion object {
        const val OFF_THREAD = "off-thread"
        const val OFF_THREAD_UNKNOWN = "off-thread-unknown"
        const val NATIVE_FAILED = "native-failed"
        const val JVM_UNSUPPORTED = "jvm-unsupported"
        const val COMPARE = "compare"
        private const val MAX_NATIVE_ABS_XZ = 65536.0
    }
}

/** Runs [block] on the governor's service ledger when on the game thread (off-thread reads are not service time). */
internal inline fun <T> PredictionCore.timed(block: () -> T): T =
    if (world.isGameThread()) governor.service(block) else block()

internal fun SimOverrides.overlaidBy(explicit: SimOverrides): SimOverrides = SimOverrides(
    jumpImpulse = explicit.jumpImpulse ?: jumpImpulse,
    stepHeight = explicit.stepHeight ?: stepHeight,
    velocity = explicit.velocity ?: velocity,
)

/** Local-player queries (spec §4, §5.1). */
internal class LocalPredictor(private val core: PredictionCore) {

    fun query(phase: PredictionPhase, horizon: Int, plan: ControlPlan, ov: SimOverrides): Trajectory {
        val ticks = Horizons.clamp(horizon)
        val isDefault = plan === ControlPlan.Observed && ov.isNone
        if (!core.world.isGameThread()) return core.offThread(Subject.Local, phase, isDefault, ticks)
        core.sync()
        return core.complete(listOf(prepare(phase, ticks, plan, ov)))[0]
    }

    /**
     * Game thread, after [PredictionCore.sync]; [ticks] is already clamped. [bucket] (at least [ticks]) is the length
     * simulated and memoised.
     */
    fun prepare(
        phase: PredictionPhase,
        ticks: Int,
        plan: ControlPlan,
        ov: SimOverrides,
        bucket: Int = Horizons.bucket(ticks),
    ): PreparedRollout {
        val local = core.resolveLocal(phase)
            ?: return PreparedRollout.done(core.constant(Subject.Local, ticks, "no-player"))
        if (ticks == 0) return PreparedRollout.done(local.start.startOnly())

        val provided = core.world.localOverrides()
        val overrides = provided.overrides.overlaidBy(ov)
        val control = local.input.control
        // The yaw is part of the input: the same keys along another movement yaw are another rollout.
        val planKey = ControlPlan.mix(planKeyOf(plan, control), local.input.yaw.toRawBits().toLong())
        val key = core.key(Subject.Local, local.input.phase, planKey, overrides.ovHash, EntityModel.GUESSED_INPUT)
        val start = local.start
        val blocker = core.nativeBlocker(start.x, start.z) ?: core.world.localNativeBlocker(provided.excused)
        if (blocker != null) return PreparedRollout.done(jvm(key, local, plan, ov, bucket, blocker))
        val spec = RolloutSpec(key, start, inputSourceOf(plan, control), NATIVE_MODEL_PLAYER, overrides, null)
        val compared = plan === ControlPlan.Observed && ov.isNone && local.input.phase == PredictionPhase.FINAL_INPUT
        return PreparedRollout.native(
            spec, bucket, { reason -> jvm(key, local, plan, ov, bucket, reason) },
            if (compared && core.comparing) { native -> compare(key, local, bucket, native) } else null,
        )
    }

    /** Provider overrides are already in effect on the JVM path; explicit ones have no equivalent there. */
    private fun jvm(
        key: MemoKey, local: ResolvedLocal, plan: ControlPlan, ov: SimOverrides, bucket: Int, blocker: String,
    ): Trajectory {
        val start = local.start
        val reason = if (ov.isNone) blocker else PredictionCore.JVM_UNSUPPORTED
        return core.fallback(key, bucket, reason) {
            val simulated = if (ov.isNone) core.jvm.local(local.input, plan, bucket, reason) else null
            simulated ?: Trajectory.constant(start.x, start.y, start.z, bucket, reason)
        }
    }

    /** Compare: the same FINAL_INPUT rollout on the JVM side, off the governor's ledger. */
    private fun compare(key: MemoKey, local: ResolvedLocal, bucket: Int, native: Trajectory) {
        if (native.source != TrajectorySource.NATIVE || !core.compare.claim(key)) return
        val jvm = core.governor.excluded {
            core.jvm.local(local.input, ControlPlan.Observed, bucket, PredictionCore.COMPARE)
        }
        core.compare.recordLocal(core.epochs.epoch, native, jvm)
    }
}

/** The public query surface; every method is safe to call from any thread and never simulates off-thread. */
internal class PredictionEngine(
    world: PredictionWorld,
    jvm: JvmPrediction,
    epochs: EpochView,
    tuning: PredictionTuning = PredictionTuning(),
    backend: () -> PredictionBackend,
) {
    private val core = PredictionCore(world, jvm, epochs, tuning, backend)
    private val locals = LocalPredictor(core)
    private val entityQueries = EntityPredictor(core)
    private val plans = PlanPredictor(core)
    private val interests = PredictionInterests(epochs)
    private val publisher = SnapshotPublisher(core, locals, entityQueries, interests)

    val stats: PredictionStats get() = core.stats
    val governor: PredictionGovernor get() = core.governor
    val compare: PredictionCompare get() = core.compare

    fun local(
        phase: PredictionPhase,
        horizon: Int,
        plan: ControlPlan = ControlPlan.Observed,
        ov: SimOverrides = SimOverrides.NONE,
    ): Trajectory = core.timed { locals.query(phase, horizon, plan, ov) }

    fun entity(id: Int, horizon: Int, model: EntityModel = EntityModel.AUTO): Trajectory =
        core.timed { entityQueries.query(intArrayOf(id), horizon, model)[0] }

    fun entities(ids: IntArray, horizon: Int): Array<Trajectory> =
        core.timed { entityQueries.query(ids, horizon, EntityModel.AUTO) }

    /** The governor may lower [k] (spec §7.6); it never shortens the horizon. */
    fun ensemble(id: Int, horizon: Int, k: Int = TungstenPredictionNative.MAX_HYP_K): Ensemble =
        core.timed { entityQueries.ensemble(id, horizon, core.governor.ensembleK(k)) }

    fun candidates(
        start: StartRef,
        plans: List<ControlPlan>,
        horizon: Int,
        ov: SimOverrides = SimOverrides.NONE,
    ): Array<CandidateSummary> = core.timed { this.plans.candidates(start, plans, horizon, ov) }

    fun landing(start: StartRef, plan: ControlPlan, maxTicks: Int): Landing =
        core.timed { plans.landing(start, plan, maxTicks) }

    /** Any thread. */
    fun declareInterest(interest: PredictionInterest) = interests.declare(interest)

    /**
     * Game thread, right after the epoch bump (a no-op elsewhere): closes the previous tick's ledger (the governor
     * decides this tick's level from it), republishes the live positions off-thread queries read, and resolves
     * Compare's remote samples against them.
     */
    fun publishPositions() {
        if (!core.world.isGameThread()) return
        val epoch = core.epochs.epoch
        core.ledger.close(epoch)
        core.refreshPositions()
        core.compare.onEpoch(epoch) { id -> core.positions[Subject.Entity(id)]?.pos }
    }

    /** Any thread: the newest published snapshot. */
    fun snapshot(): PredictionSnapshot = core.snapshots.latest

    /** Game thread: computes and publishes a snapshot of the declared interest set (snapshot A / B, spec §5.4). */
    fun publishSnapshot(): PredictionSnapshot =
        if (core.world.isGameThread()) core.timed { publisher.publish() } else snapshot()

    fun telemetry(finalInputSource: String): PredictionTelemetrySnapshot {
        val last = core.ledger.history.last
        val p = core.ledger.history.percentiles()
        val lookups = last.hits + last.misses
        val latest = core.snapshots.latest
        return PredictionTelemetrySnapshot(
            epoch = core.epochs.epoch,
            serviceMicros = last.serviceMicros,
            nativeMicros = last.nativeMicros,
            serviceMicrosP50 = p[0],
            serviceMicrosP99 = p[1],
            nativeMicrosP50 = p[2],
            nativeMicrosP99 = p[3],
            simTicks = last.simTicks,
            nativeCalls = last.nativeCalls,
            hits = last.hits,
            misses = last.misses,
            hitRate = if (lookups == 0L) 0.0 else last.hits.toDouble() / lookups,
            fallbacks = core.stats.fallbacks.mapValues { it.value.toInt() }.toSortedMap(),
            offThreadServed = core.stats.offThreadServed,
            governorLevel = core.governor.level,
            backend = core.backendNow.tag,
            finalInputSource = finalInputSource,
            snapshotEpoch = if (latest === PredictionSnapshot.EMPTY) -1L else latest.epoch,
            interestCount = interests.size,
            compare = core.compare.stats(),
        )
    }
}
