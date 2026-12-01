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
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.LegacyJvm
import net.ccbluex.liquidbounce.utils.entity.SimulatedPlayerCache
import net.ccbluex.liquidbounce.utils.entity.TrajectoryProvider
import net.ccbluex.liquidbounce.utils.entity.TrajectorySnapshotSource
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap

/** The part of the prediction service the legacy adapters use; tests bind it to a [PredictionEngine] over fakes. */
internal interface LegacyPredictionPort {
    val epochs: EpochView
    fun isGameThread(): Boolean
    fun local(phase: PredictionPhase, horizon: Int): Trajectory
    /** Game thread: the local input the service resolves for [phase] (control and movement yaw, spec §5.1). */
    fun localInput(phase: PredictionPhase): LocalInput
    /** A player rolled forward with its guessed input (spec §6.1 `entity(id, GUESSED_INPUT)`). */
    fun entity(id: Int, horizon: Int): Trajectory
    fun declareInterest(subject: Subject, horizon: Int, phase: PredictionPhase)
    fun snapshot(): PredictionSnapshot
}

/** [LegacyPredictionPort] over [TungstenPredictionService]. */
internal object GameLegacyPort : LegacyPredictionPort {
    /** Spec §6.4: interest auto-declared by a game-thread adapter call lives this many ticks. */
    private const val LEGACY_INTEREST_TTL = 20

    override val epochs: EpochView get() = PredictionEpoch
    override fun isGameThread(): Boolean = mc.isSameThread
    override fun local(phase: PredictionPhase, horizon: Int): Trajectory = TungstenPredictionService.local(phase, horizon)
    override fun localInput(phase: PredictionPhase): LocalInput = GamePredictionWorld.localInput(phase)
    override fun entity(id: Int, horizon: Int): Trajectory =
        TungstenPredictionService.entity(id, horizon, EntityModel.GUESSED_INPUT)
    override fun declareInterest(subject: Subject, horizon: Int, phase: PredictionPhase) =
        TungstenPredictionService.declareInterest(subject, horizon, phase = phase, ttlTicks = LEGACY_INTEREST_TTL)
    override fun snapshot(): PredictionSnapshot = TungstenPredictionService.snapshot()
}

/** The adapters' predictor over the running service. */
internal val gameLegacyPredictor: LegacyPredictor by lazy { LegacyPredictor(GameLegacyPort) }

/** Per-epoch memo: everything stored in an earlier epoch is dropped on the first access of a new one. Any thread. */
internal class EpochMemo<K : Any, V : Any> {
    private class Table<K : Any, V : Any>(val epoch: Long) {
        val values = ConcurrentHashMap<K, V>()
    }

    @Volatile private var table = Table<K, V>(Long.MIN_VALUE)

    /** The value stored for [key] in epoch [now], computing it when absent; a null result is not stored. */
    fun getOrPut(now: Long, key: K, compute: () -> V?): V? {
        var t = table
        if (t.epoch != now) {
            synchronized(this) {
                t = table.takeIf { it.epoch == now } ?: Table<K, V>(now).also { table = it }
            }
        }
        t.values[key]?.let { return it }
        val value = compute() ?: return null
        return t.values.putIfAbsent(key, value) ?: value
    }
}

/**
 * Legacy adapters over the prediction service (spec §6). On the game thread every call queries the service and
 * declares interest for the subject, horizon and phase asked. Off the game thread it reads the published snapshot;
 * while the snapshot does not carry the entry it keeps today's behaviour, the JVM simulation, memoised per epoch as
 * the old per-tick caches were.
 *
 * Only NATIVE answers back a legacy cache: they are what today's native fast path returned (float positions). Where
 * the service answers from its JVM side (native unavailable, e.g. |x| or |z| > 65536, a local movement mutator or
 * Backend = JVM) the adapters keep today's JVM [SimulatedPlayerCache], whose positions are exact doubles (spec §6.2).
 * On the game thread the local one is bound to the service's resolved input ([LegacyJvm.resolved]): the same control
 * and movement yaw as the service's JVM rollout, keyed on both. That rollout is float and cannot back the double
 * cache, so on this path the local player is simulated twice per (epoch, phase, input) — once by the service, once
 * here, lazily and only as far as the caller reads.
 */
internal class LegacyPredictor(
    private val port: LegacyPredictionPort,
    private val log: LegacyQueryLog = LegacyQueryLog.GAME,
) {
    /** The memo key of a JVM fallback; [phase] and [input] are null off the game thread. */
    private data class JvmKey(
        val subject: Subject,
        val phase: PredictionPhase?,
        val input: Any?,
        val globalGeneration: Long,
        val subjectGeneration: Long,
    )

    /** The memo key of a Thunder answer (game thread only). */
    private data class ThunderKey(val subject: Subject, val ticks: Int, val globalGeneration: Long, val subjectGeneration: Long)

    private val jvmCaches = EpochMemo<JvmKey, SimulatedPlayerCache>()
    private val thunderStates = EpochMemo<ThunderKey, List<PlayerPhysicsSnapshot>>()
    private val thunderPositions = EpochMemo<ThunderKey, Vec3>()

    /** `PlayerSimulationCache.getSimulationForLocalPlayer` at [phase]. */
    fun localCache(phase: PredictionPhase, jvm: LegacyJvm): SimulatedPlayerCache = cache(Subject.Local, phase, jvm)

    /** `PlayerSimulationCache.getSimulationForOtherPlayers`. */
    fun entityCache(id: Int, jvm: LegacyJvm): SimulatedPlayerCache =
        cache(Subject.Entity(id), PredictionPhase.PRE_TICK, jvm)

    /** The cache `PositionExtrapolation.getBestForEntity` uses for [route]; null for [LegacyRoute.LINEAR]. */
    fun cacheFor(route: LegacyRoute, id: Int, jvm: LegacyJvm): SimulatedPlayerCache? = when (route) {
        LegacyRoute.LOCAL -> localCache(PredictionPhase.PRE_TICK, jvm)
        LegacyRoute.PLAYER -> entityCache(id, jvm)
        LegacyRoute.LINEAR -> null
    }

    /**
     * `ThunderPredictUtility.predictTrajectoryCached` (spec §6.3): see [nativeStates]. On the game thread memoised per
     * epoch and generations: damage searches ask for the same player hundreds of times per tick.
     */
    fun thunderTrajectory(subject: Subject, ticks: Int): List<PlayerPhysicsSnapshot> {
        if (ticks <= 0) return emptyList()
        if (!port.isGameThread()) return queryThunder(subject, ticks)
        return thunderStates.getOrPut(port.epochs.epoch, thunderKey(subject, ticks)) { queryThunder(subject, ticks) }
            ?: emptyList()
    }

    /**
     * `ThunderPredictUtility.predictPositionCached`: the native forecast's last position, else [fallback] (its JVM
     * extrapolation). On the game thread memoised like [thunderTrajectory], the fallback included.
     */
    fun thunderPosition(subject: Subject, ticks: Int, fallback: () -> Vec3): Vec3 {
        val compute = {
            thunderTrajectory(subject, ticks).lastOrNull()?.let { Vec3(it.x.toDouble(), it.y.toDouble(), it.z.toDouble()) }
                ?: fallback()
        }
        if (!port.isGameThread()) return compute()
        return thunderPositions.getOrPut(port.epochs.epoch, thunderKey(subject, ticks), compute) ?: compute()
    }

    private fun thunderKey(subject: Subject, ticks: Int) =
        ThunderKey(subject, ticks, port.epochs.globalGeneration, port.epochs.subjectGeneration(subject))

    private fun queryThunder(subject: Subject, ticks: Int): List<PlayerPhysicsSnapshot> {
        val t = query(subject, PredictionPhase.PRE_TICK, ticks) ?: return emptyList()
        return nativeStates(t, ticks)
    }

    private fun cache(subject: Subject, phase: PredictionPhase, legacyJvm: LegacyJvm): SimulatedPlayerCache {
        val epoch = port.epochs.epoch
        val raw = query(subject, phase, INITIAL_TICKS)
        val gameThread = port.isGameThread()
        log.record(subject, phase, gameThread, raw, epoch)
        // Spec §2 defect 3: on the game thread the local JVM simulates the service's resolved input and movement yaw.
        val jvm = if (gameThread && subject == Subject.Local) legacyJvm.resolved(port.localInput(phase)) else legacyJvm
        if (raw != null && raw.source == TrajectorySource.NATIVE) {
            // Longer horizons come from the same epoch only, natively; anything else continues on the JVM.
            val provider = TrajectoryProvider { ticks ->
                query(subject, phase, ticks).takeIf { port.epochs.epoch == epoch }
                    ?.takeIf { it.source == TrajectorySource.NATIVE }
            }
            return SimulatedPlayerCache(TrajectorySnapshotSource(raw, provider, jvm))
        }
        // A service JVM answer means no native path: today's JVM simulation only. CONSTANT (no data) keeps the gate.
        val allowNative = gameThread && raw?.source == TrajectorySource.CONSTANT
        val key = JvmKey(
            subject, phase.takeIf { gameThread }, if (gameThread) jvm.memoKey else null,
            port.epochs.globalGeneration, port.epochs.subjectGeneration(subject),
        )
        val fallback = jvmCaches.getOrPut(epoch, key) { jvm.cache(allowNative) }
        return fallback ?: SimulatedPlayerCache(raw ?: Trajectory.constant(0.0, 0.0, 0.0, 0, NO_DATA))
    }

    /** Game thread: the service, after declaring interest. Elsewhere: the snapshot entry, or null. */
    private fun query(subject: Subject, phase: PredictionPhase, ticks: Int): Trajectory? {
        if (!port.isGameThread()) return fromSnapshot(subject, phase, ticks)
        port.declareInterest(subject, ticks, phase)
        return when (subject) {
            Subject.Local -> port.local(phase, ticks)
            is Subject.Entity -> port.entity(subject.id, ticks)
        }
    }

    /**
     * Remote entities live under PRE_TICK. The local player is read at [phase], then FINAL_INPUT (what off-thread
     * callers such as CrystalAura declare), then PRE_TICK: IN_INPUT entries are never published.
     */
    private fun fromSnapshot(subject: Subject, phase: PredictionPhase, ticks: Int): Trajectory? {
        val snapshot = port.snapshot()
        val phases = if (subject is Subject.Local) {
            listOf(phase, PredictionPhase.FINAL_INPUT, PredictionPhase.PRE_TICK).distinct()
        } else {
            listOf(PredictionPhase.PRE_TICK)
        }
        return phases.firstNotNullOfOrNull { readLegacySnapshot(snapshot, port.epochs, SnapshotKey(subject, it), ticks) }
    }

    private companion object {
        /** The first query; the service answers a whole memo bucket (20 ticks) anyway. */
        const val INITIAL_TICKS = 1
        const val NO_DATA = "no-data"
    }
}
