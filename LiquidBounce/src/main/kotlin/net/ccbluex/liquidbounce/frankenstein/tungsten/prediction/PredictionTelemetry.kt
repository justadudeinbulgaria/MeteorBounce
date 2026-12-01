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

/**
 * The service's telemetry (spec §3.1 `PredictionTelemetry`), serialised as the `prediction` object of
 * `/api/v1/client/tungsten/status`; the live suite reads these names. Per-tick values are those of the last finished
 * tick; the percentiles cover the last [PredictionTelemetry.WINDOW] ticks; [fallbacks] are cumulative by reason;
 * [offThreadServed] (cumulative) counts off-thread reads answered from a snapshot, which are misses but not
 * fallbacks; [compare] is metric -> `t<h>` -> stats (`compare.local.t10.p95`).
 */
internal data class PredictionTelemetrySnapshot(
    val epoch: Long,
    val serviceMicros: Long,
    val nativeMicros: Long,
    val serviceMicrosP50: Long,
    val serviceMicrosP99: Long,
    val nativeMicrosP50: Long,
    val nativeMicrosP99: Long,
    val simTicks: Long,
    val nativeCalls: Int,
    val hits: Long,
    val misses: Long,
    val hitRate: Double,
    val fallbacks: Map<String, Int>,
    val offThreadServed: Long,
    val governorLevel: Int,
    val backend: String,
    val finalInputSource: String,
    val snapshotEpoch: Long,
    val interestCount: Int,
    val compare: Map<String, Map<String, CompareStats>>,
)

/** What one finished tick cost. */
internal class TickSample(
    val epoch: Long,
    val serviceMicros: Long,
    val nativeMicros: Long,
    val simTicks: Long,
    val nativeCalls: Int,
    val hits: Long,
    val misses: Long,
)

/** Per-tick ledger history; written on the game thread, read on any thread. */
internal class PredictionTelemetry {
    private val service = LongArray(WINDOW)
    private val native = LongArray(WINDOW)
    private var head = 0
    private var count = 0

    @Volatile var last: TickSample = TickSample(0L, 0L, 0L, 0L, 0, 0L, 0L)
        private set

    @Synchronized
    fun record(sample: TickSample) {
        service[head] = sample.serviceMicros
        native[head] = sample.nativeMicros
        head = (head + 1) % WINDOW
        if (count < WINDOW) count++
        last = sample
    }

    /** (p50, p99) of service and native micros over the window. */
    @Synchronized
    fun percentiles(): LongArray {
        if (count == 0) return LongArray(PERCENTILE_FIELDS)
        val s = service.copyOf(count).also { it.sort() }
        val n = native.copyOf(count).also { it.sort() }
        return longArrayOf(rank(s, P50), rank(s, P99), rank(n, P50), rank(n, P99))
    }

    private fun rank(sorted: LongArray, q: Double): Long =
        sorted[(kotlin.math.ceil(q * sorted.size).toInt().coerceIn(1, sorted.size)) - 1]

    companion object {
        const val WINDOW = 200
        private const val PERCENTILE_FIELDS = 4
        private const val P50 = 0.50
        private const val P99 = 0.99
    }
}

/**
 * Closes ticks: hands the finished tick's service time to the governor (which sets the next tick's level), and
 * records the tick's deltas of the engine counters. Game thread only.
 */
internal class TickLedger(private val stats: PredictionStats, private val governor: PredictionGovernor) {
    val history = PredictionTelemetry()
    private var closedAt = Long.MIN_VALUE
    private var baseCalls = 0
    private var baseTicks = 0L
    private var baseNanos = 0L
    private var baseHits = 0L
    private var baseMisses = 0L

    /** Called once at the start of [epoch]; a second call in the same epoch does nothing. */
    fun close(epoch: Long) {
        if (epoch == closedAt) return
        closedAt = epoch
        val service = governor.tickServiceMicros
        governor.endTick(service)
        val calls = stats.nativeCalls + stats.hypothesisCalls
        val hits = stats.hits
        val misses = stats.misses
        history.record(
            TickSample(
                epoch - 1, service, (stats.nativeNanos - baseNanos) / NANOS_PER_MICRO, stats.simulatedTicks - baseTicks,
                calls - baseCalls, hits - baseHits, misses - baseMisses,
            ),
        )
        baseCalls = calls
        baseTicks = stats.simulatedTicks
        baseNanos = stats.nativeNanos
        baseHits = hits
        baseMisses = misses
        governor.beginTick()
    }

    private companion object {
        const val NANOS_PER_MICRO = 1000L
    }
}
