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

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** A declared wish to have [subject] kept predicted and published in the snapshots (spec §3.1, §5.4). */
internal data class PredictionInterest(
    val subject: Subject,
    val horizon: Int,
    val minHorizon: Int = horizon,
    val phase: PredictionPhase = PredictionPhase.PRE_TICK,
    val priority: InterestPriority = InterestPriority.NORMAL,
    val ttlTicks: Int = 20,
) {
    /**
     * Where the interest lives in a snapshot. Remote entities have no input phases (every entity query is PRE_TICK),
     * so their interests are kept under PRE_TICK whatever was declared.
     */
    val key: SnapshotKey
        get() = SnapshotKey(subject, if (subject is Subject.Local) phase else PredictionPhase.PRE_TICK)
}

/**
 * Declared interests, safe to use from any thread. An entry expires when `epoch > declaredEpoch + ttlTicks`.
 * Re-declaring the same subject and phase refreshes the TTL from the current epoch and keeps the larger horizon,
 * the larger minimum horizon and the higher priority. Every stored `minHorizon` is within `1..horizon`.
 *
 * The table holds at most [MAX_INTERESTS] keys. A new key in a full table first prunes the expired entries, then
 * evicts the lowest-priority entry, the one declared longest ago among equals; HIGH entries only go once no LOW or
 * NORMAL entry is left, and never for a newcomer of lower priority than every stored entry (that newcomer is
 * dropped). `horizon` 0 stores `minHorizon` 0 (the entry is only the start position).
 */
internal class PredictionInterests(private val epochs: EpochView) {
    private class Declared(val interest: PredictionInterest, val epoch: Long, val order: Long) {
        fun expiredAt(now: Long) = now > epoch + interest.ttlTicks
    }

    private val declared = ConcurrentHashMap<SnapshotKey, Declared>()
    private val declarations = AtomicLong()

    val size: Int get() = declared.size

    fun declare(interest: PredictionInterest) {
        require(interest.horizon >= 0 && interest.minHorizon >= 0 && interest.ttlTicks >= 0) {
            "negative interest horizon or ttl: $interest"
        }
        val now = epochs.epoch
        val key = interest.key
        if (declared.size >= MAX_INTERESTS && !declared.containsKey(key) && !makeRoom(now, interest.priority)) return
        val order = declarations.incrementAndGet()
        declared.compute(key) { _, old ->
            val merged = if (old == null || old.expiredAt(now)) interest else merge(old.interest, interest)
            Declared(clamped(merged), now, order)
        }
    }

    /** Unexpired interests at the current epoch; expired ones are dropped. */
    fun active(): List<PredictionInterest> {
        val now = epochs.epoch
        prune(now)
        return declared.values.map { it.interest }
    }

    private fun prune(now: Long) {
        declared.values.removeIf { it.expiredAt(now) }
    }

    /** False when the table is full of entries that outrank [incoming]: the newcomer is dropped instead. */
    private fun makeRoom(now: Long, incoming: InterestPriority): Boolean {
        prune(now)
        while (declared.size >= MAX_INTERESTS) {
            val victim = declared.entries.minWithOrNull(EVICTION_ORDER) ?: return true
            if (victim.value.interest.priority > incoming) return false
            declared.remove(victim.key, victim.value)
        }
        return true
    }

    private fun merge(old: PredictionInterest, new: PredictionInterest): PredictionInterest = new.copy(
        horizon = maxOf(old.horizon, new.horizon),
        minHorizon = maxOf(old.minHorizon, new.minHorizon),
        priority = maxOf(old.priority, new.priority),
    )

    private fun clamped(interest: PredictionInterest): PredictionInterest {
        val min = interest.minHorizon.coerceAtLeast(1).coerceAtMost(interest.horizon)
        return if (min == interest.minHorizon) interest else interest.copy(minHorizon = min)
    }

    private companion object {
        /** Bounds memory against a caller declaring ever-new entity ids. */
        const val MAX_INTERESTS = 1024

        val EVICTION_ORDER: Comparator<Map.Entry<SnapshotKey, Declared>> =
            compareBy<Map.Entry<SnapshotKey, Declared>> { it.value.interest.priority }.thenBy { it.value.order }
    }
}
