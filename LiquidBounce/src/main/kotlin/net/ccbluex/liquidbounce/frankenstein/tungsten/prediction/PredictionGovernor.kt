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

import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenPredictionNative

/**
 * Tick budget governor (spec §7.6) and the service-time ledger it decides on. Game thread only.
 *
 * Levels, one step per over-budget tick and back one step after [CALM_TICKS] consecutive ticks under 80 % of the
 * budget:
 * - 0: nothing degraded;
 * - 1: LOW interest entries run at their `minHorizon`;
 * - 2: ensemble k 6 -> 3;
 * - 3: ensemble k 3 -> 1;
 * - 4: NORMAL interest entries run at their `minHorizon`;
 * - 5: LOW interest entries are served STALE_SHIFTED (carried over from the previous snapshot).
 *
 * HIGH entries and direct `local` / `entity` / `candidates` / `landing` queries are never touched.
 *
 * The ledger is the wall time spent inside [service] blocks since [beginTick], minus the time spent inside
 * [excluded] blocks (Compare mode's JVM duplicates).
 */
internal class PredictionGovernor(
    private val clock: () -> Long,
    private val budgetMicros: () -> Int = { DEFAULT_BUDGET_MICROS },
) {
    var level: Int = 0
        private set

    private var calmTicks = 0
    private var serviceNanos = 0L
    private var excludedNanos = 0L
    private var depth = 0

    /** Service time accumulated in the current tick. */
    val tickServiceMicros: Long get() = ((serviceNanos - excludedNanos) / NANOS_PER_MICRO).coerceAtLeast(0L)

    fun beginTick() {
        serviceNanos = 0L
        excludedNanos = 0L
    }

    /** Decides the level of the next tick from this tick's measured service time. */
    fun endTick(serviceMicros: Long) {
        val budget = budgetMicros().toLong()
        when {
            serviceMicros > budget -> {
                level = (level + 1).coerceAtMost(MAX_LEVEL)
                calmTicks = 0
            }
            serviceMicros * CALM_DENOMINATOR < budget * CALM_NUMERATOR -> {
                if (level > 0 && ++calmTicks >= CALM_TICKS) {
                    level--
                    calmTicks = 0
                }
            }
            else -> calmTicks = 0
        }
    }

    /** Runs [block] on the ledger; nested blocks are counted once. */
    inline fun <T> service(block: () -> T): T {
        val start = enter()
        try {
            return block()
        } finally {
            exit(start)
        }
    }

    /** Runs [block] inside a [service] block without charging its time (Compare's JVM duplicates). */
    inline fun <T> excluded(block: () -> T): T {
        val start = now()
        try {
            return block()
        } finally {
            exclude(now() - start)
        }
    }

    /** The ensemble size the current level allows for a request of [requested]. */
    fun ensembleK(requested: Int): Int = when {
        level >= ENSEMBLE_SINGLE_LEVEL -> 1
        level >= ENSEMBLE_HALF_LEVEL -> requested.coerceAtMost(HALF_K)
        else -> requested
    }

    /** The horizon an interest entry is computed at this tick, or [STALE] when it is only carried over. */
    fun interestTicks(interest: PredictionInterest): Int = when (interest.priority) {
        InterestPriority.HIGH -> interest.horizon
        InterestPriority.NORMAL -> if (level >= NORMAL_MIN_LEVEL) interest.minHorizon else interest.horizon
        InterestPriority.LOW -> when {
            level >= LOW_STALE_LEVEL -> STALE
            level >= LOW_MIN_LEVEL -> interest.minHorizon
            else -> interest.horizon
        }
    }

    @PublishedApi internal fun now(): Long = clock()

    @PublishedApi internal fun enter(): Long = if (depth++ == 0) clock() else Long.MIN_VALUE

    @PublishedApi internal fun exit(start: Long) {
        depth--
        if (start != Long.MIN_VALUE) serviceNanos += clock() - start
    }

    @PublishedApi internal fun exclude(nanos: Long) {
        if (depth > 0) excludedNanos += nanos
    }

    companion object {
        const val STALE = -1
        const val MAX_LEVEL = 5
        const val CALM_TICKS = 20
        const val DEFAULT_BUDGET_MICROS = 1500
        private const val LOW_MIN_LEVEL = 1
        private const val ENSEMBLE_HALF_LEVEL = 2
        private const val ENSEMBLE_SINGLE_LEVEL = 3
        private const val NORMAL_MIN_LEVEL = 4
        private const val LOW_STALE_LEVEL = 5
        private const val HALF_K = TungstenPredictionNative.MAX_HYP_K / 2
        private const val CALM_NUMERATOR = 8L
        private const val CALM_DENOMINATOR = 10L
        private const val NANOS_PER_MICRO = 1000L
    }
}
