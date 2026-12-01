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

/** A snapshot slot: a subject at a phase (remote entities only ever use PRE_TICK). */
internal data class SnapshotKey(val subject: Subject, val phase: PredictionPhase)

/** One published trajectory and the subject generation it was computed under (STALE_SHIFTED needs it). */
internal class SnapshotEntry(val trajectory: Trajectory, val subjectGeneration: Long)

/**
 * Immutable per-publish view of the declared interest set (spec §5.4), handed to any thread. [consistencyHash]
 * covers the epoch, the global generation and every entry's key, generation, length and start position, so a
 * reader can check with [recomputeHash] that what it holds is one whole snapshot.
 */
internal class PredictionSnapshot(
    val epoch: Long,
    val globalGeneration: Long,
    val consistencyHash: Long,
    private val entries: Map<SnapshotKey, SnapshotEntry>,
) {
    val size: Int get() = entries.size
    val keys: Set<SnapshotKey> get() = entries.keys

    fun entry(key: SnapshotKey): SnapshotEntry? = entries[key]

    fun trajectory(subject: Subject, phase: PredictionPhase): Trajectory? = entries[SnapshotKey(subject, phase)]?.trajectory

    /**
     * The local player's PRE_TICK entry (what a phase-less reader of the local player expects); for a remote entity
     * its only entry, kept under PRE_TICK.
     */
    fun trajectory(subject: Subject): Trajectory? = trajectory(subject, PredictionPhase.PRE_TICK)

    fun recomputeHash(): Long = hashOf(epoch, globalGeneration, entries)

    companion object {
        val EMPTY = of(Long.MIN_VALUE, Long.MIN_VALUE, emptyMap())

        fun of(epoch: Long, globalGeneration: Long, entries: Map<SnapshotKey, SnapshotEntry>): PredictionSnapshot =
            PredictionSnapshot(epoch, globalGeneration, hashOf(epoch, globalGeneration, entries), entries)

        /** Order-independent (a sum of per-entry hashes), so map iteration order never matters. */
        fun hashOf(epoch: Long, globalGeneration: Long, entries: Map<SnapshotKey, SnapshotEntry>): Long {
            var sum = 0L
            for ((key, entry) in entries) sum += entryHash(key, entry)
            return ControlPlan.mix(ControlPlan.mix(ControlPlan.mix(SEED, epoch), globalGeneration), sum)
        }

        private fun entryHash(key: SnapshotKey, entry: SnapshotEntry): Long {
            val subject = when (val s = key.subject) {
                Subject.Local -> LOCAL_CODE
                is Subject.Entity -> s.id.toLong()
            }
            val t = entry.trajectory
            var h = ControlPlan.mix(subject, key.phase.ordinal.toLong())
            h = ControlPlan.mix(h, entry.subjectGeneration)
            h = ControlPlan.mix(h, t.ticks.toLong())
            h = ControlPlan.mix(h, t.startX.toRawBits())
            h = ControlPlan.mix(h, t.startY.toRawBits())
            return ControlPlan.mix(h, t.startZ.toRawBits())
        }

        private const val SEED = 0x5A4D_5348_4F54L
        private const val LOCAL_CODE = Long.MIN_VALUE
    }
}

/**
 * The newest snapshot plus the last one of an earlier epoch, each behind its own volatile reference. Written on the
 * game thread only; a reader takes each reference once and works on that immutable object.
 */
internal class SnapshotStore {
    @Volatile var latest: PredictionSnapshot = PredictionSnapshot.EMPTY
        private set
    @Volatile var previousEpoch: PredictionSnapshot = PredictionSnapshot.EMPTY
        private set

    fun publish(snapshot: PredictionSnapshot) {
        val old = latest
        if (old.epoch != snapshot.epoch) previousEpoch = old
        latest = snapshot
    }

    /** The newest snapshot published in [epoch], or null. */
    fun ofEpoch(epoch: Long): PredictionSnapshot? {
        val l = latest
        if (l.epoch == epoch) return l
        val p = previousEpoch
        return p.takeIf { it.epoch == epoch }
    }
}
