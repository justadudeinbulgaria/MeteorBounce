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
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor
import kotlin.math.min

/** Horizon rules (spec §5.2): negative is a caller error, longer than the native limit is clamped. */
internal object Horizons {
    const val MAX = TungstenNative.MAX_FORWARD_SIM_TICKS
    private val BUCKETS = intArrayOf(20, 40, 80, 120, MAX)

    fun clamp(horizon: Int): Int {
        require(horizon >= 0) { "negative prediction horizon: $horizon" }
        return min(horizon, MAX)
    }

    fun bucket(ticks: Int): Int = BUCKETS.first { ticks <= it }
}

/** Spec §5.2 key. There is deliberately no horizon in it: a longer request extends the stored entry. */
internal data class MemoKey(
    val epoch: Long,
    val globalGeneration: Long,
    val subjectGeneration: Long,
    val phase: PredictionPhase,
    val subject: Subject,
    val planHash: Long,
    val ovHash: Long,
    val model: EntityModel,
)

/** Block-space box a trajectory swept, grown so collision and support blocks next to the path are inside. */
internal class SweptBounds private constructor(
    val minX: Int, val minY: Int, val minZ: Int,
    val maxX: Int, val maxY: Int, val maxZ: Int,
) {
    companion object {
        private const val HORIZONTAL_MARGIN = 1.0
        private const val BELOW_MARGIN = 2.0
        private const val ABOVE_MARGIN = 3.0

        fun of(trajectories: List<Trajectory>): SweptBounds {
            var minX = Double.POSITIVE_INFINITY; var minY = minX; var minZ = minX
            var maxX = Double.NEGATIVE_INFINITY; var maxY = maxX; var maxZ = maxX
            for (t in trajectories) {
                for (i in 0..t.ticks) {
                    val p = t.pos(i)
                    minX = min(minX, p.x); minY = min(minY, p.y); minZ = min(minZ, p.z)
                    maxX = maxOf(maxX, p.x); maxY = maxOf(maxY, p.y); maxZ = maxOf(maxZ, p.z)
                }
            }
            return SweptBounds(
                floor(minX - HORIZONTAL_MARGIN).toInt(), floor(minY - BELOW_MARGIN).toInt(),
                floor(minZ - HORIZONTAL_MARGIN).toInt(), floor(maxX + HORIZONTAL_MARGIN).toInt(),
                floor(maxY + ABOVE_MARGIN).toInt(), floor(maxZ + HORIZONTAL_MARGIN).toInt(),
            )
        }
    }
}

/**
 * One memoised rollout. [lastState] and [bounds] are null for fallback results, which can neither be extended nor
 * invalidated by world edits. [version] is the world version read before the simulation that produced the entry.
 */
internal class MemoEntry(
    val trajectory: Trajectory,
    val lastState: PlayerPhysicsSnapshot?,
    val version: Long,
    val bounds: SweptBounds?,
) {
    val ticks: Int get() = trajectory.ticks
    private val views = HashMap<Int, Trajectory>()

    /** The trajectory cut to [count] ticks; the full one is returned as is. */
    fun view(count: Int): Trajectory =
        if (count >= ticks) trajectory else views.getOrPut(count) { trajectory.prefix(count) }
}

internal class EnsembleEntry(val ensemble: Ensemble, val ticks: Int, val version: Long, val bounds: SweptBounds)

/** A subject's live position as the game thread last saw it, in epoch [epoch]. */
internal class PublishedPosition(val epoch: Long, val pos: Vec3)

/**
 * Subject -> latest live position, written on the game thread only and read from any thread. Off-thread queries
 * must never touch the client level or its entities (ClientLevel's entity storage is not thread-safe), so this table
 * is all they know about where a subject is.
 */
internal class PositionTable {
    private val positions = ConcurrentHashMap<Subject, PublishedPosition>()

    /** A null [pos] (the subject is gone) forgets it. */
    fun publish(subject: Subject, epoch: Long, pos: Vec3?) {
        if (pos == null) {
            positions.remove(subject)
            return
        }
        if (positions.size >= MAX_SUBJECTS && !positions.containsKey(subject)) positions.clear()
        positions[subject] = PublishedPosition(epoch, pos)
    }

    operator fun get(subject: Subject): PublishedPosition? = positions[subject]

    fun subjects(): List<Subject> = positions.keys.toList()

    private companion object {
        const val MAX_SUBJECTS = 4096
    }
}

/** Entries of the current and the previous epoch; anything older is dropped, so memory stays bounded. Game thread only. */
internal class PredictionMemo {
    private var currentEpoch = Long.MIN_VALUE
    private var current = HashMap<MemoKey, MemoEntry>()
    private var previous = HashMap<MemoKey, MemoEntry>()
    private val ensembles = HashMap<MemoKey, EnsembleEntry>()

    fun rotate(epoch: Long) {
        if (epoch == currentEpoch) return
        previous = if (epoch == currentEpoch + 1) current else HashMap()
        current = HashMap()
        ensembles.clear()
        currentEpoch = epoch
    }

    fun clear() {
        current.clear()
        previous.clear()
        ensembles.clear()
    }

    operator fun get(key: MemoKey): MemoEntry? = current[key]

    /** Last epoch's entry for [key] (its epoch field names the previous epoch); stale-data paths read this. */
    fun previousEntry(key: MemoKey): MemoEntry? = previous[key]

    fun put(key: MemoKey, entry: MemoEntry) {
        if (current.size >= MAX_ENTRIES) current.clear()
        current[key] = entry
    }

    fun ensemble(key: MemoKey): EnsembleEntry? = ensembles[key]

    fun putEnsemble(key: MemoKey, entry: EnsembleEntry) {
        if (ensembles.size >= MAX_ENTRIES) ensembles.clear()
        ensembles[key] = entry
    }

    private companion object {
        const val MAX_ENTRIES = 4096
    }
}
