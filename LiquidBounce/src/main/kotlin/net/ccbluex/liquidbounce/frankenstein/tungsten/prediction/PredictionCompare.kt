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

import net.minecraft.world.phys.Vec3

/** p50 / p95 / max over the retained samples of one metric; [count] is every sample ever recorded. */
internal data class CompareStats(val p50: Double, val p95: Double, val max: Double, val count: Int)

/** The last [capacity] samples of one error metric. */
internal class ErrorReservoir(private val capacity: Int = DEFAULT_CAPACITY) {
    private val samples = DoubleArray(capacity)
    private var head = 0
    private var total = 0

    @Synchronized
    fun add(value: Double) {
        samples[head] = value
        head = (head + 1) % capacity
        total++
    }

    @Synchronized
    fun stats(): CompareStats {
        val n = total.coerceAtMost(capacity)
        if (n == 0) return CompareStats(0.0, 0.0, 0.0, 0)
        val sorted = samples.copyOf(n).also { it.sort() }
        return CompareStats(percentile(sorted, P50), percentile(sorted, P95), sorted[n - 1], total)
    }

    companion object {
        const val DEFAULT_CAPACITY = 512
        private const val P50 = 0.50
        private const val P95 = 0.95

        /** Nearest-rank percentile of an ascending array. */
        fun percentile(sorted: DoubleArray, q: Double): Double {
            if (sorted.isEmpty()) return 0.0
            val rank = kotlin.math.ceil(q * sorted.size).toInt().coerceIn(1, sorted.size)
            return sorted[rank - 1]
        }
    }
}

/**
 * Compare-mode accuracy metrics (spec §7.5), fed by the service with injected samples so it runs headless.
 *
 * Index h of a trajectory computed in epoch t is the position at the start of epoch t + h.
 * - `local`: |native − actual| and `localJvm`: |jvm − actual| for the local player. The actual position at the
 *   start of epoch t + h is the POST_MOVE sample of epoch t + h − 1.
 * - `remote`: |native − actual| for a remote entity, the actual position being the one the game thread read at the
 *   epoch bump of t + h; `remoteJvm`: |native − jvm| at h, recorded at once.
 *
 * Pending samples are dropped on a global generation change or once the epoch is past t + h + [MAX_LATE].
 * Game thread only, except [stats].
 */
internal class PredictionCompare(private val epochs: EpochView) {
    private class Pending(
        val target: Long,
        val deadline: Long,
        val generation: Long,
        val horizon: Int,
        val native: Vec3,
        val jvm: Vec3?,
        val entityId: Int,
    )

    private val reservoirs = METRICS.associateWith { HORIZONS.associateWith { ErrorReservoir() } }
    private val pendingLocal = ArrayList<Pending>()
    private val pendingRemote = ArrayList<Pending>()
    private var claimedEpoch = Long.MIN_VALUE
    private val claimed = HashSet<MemoKey>()

    /** True the first time [key] is offered in its epoch: each memoised query is duplicated once. */
    fun claim(key: MemoKey): Boolean {
        if (key.epoch != claimedEpoch) {
            claimed.clear()
            claimedEpoch = key.epoch
        }
        return claimed.add(key)
    }

    fun recordLocal(epoch: Long, native: Trajectory, jvm: Trajectory?) {
        for (h in HORIZONS) {
            if (native.ticks < h) continue
            pendingLocal += pending(epoch + h - 1, epoch, h, native, jvm?.takeIf { it.ticks >= h }, LOCAL_ID)
        }
        trim(pendingLocal)
    }

    fun recordRemote(epoch: Long, id: Int, native: Trajectory, jvm: Trajectory?) {
        for (h in HORIZONS) {
            if (native.ticks < h) continue
            if (jvm != null && jvm.ticks >= h) add(REMOTE_JVM, h, native.pos(h).distanceTo(jvm.pos(h)))
            pendingRemote += pending(epoch + h, epoch, h, native, null, id)
        }
        trim(pendingRemote)
    }

    /** The local player's POST_MOVE sample of [epoch]. */
    fun onPostMove(epoch: Long, pos: Vec3) = resolve(pendingLocal, epoch) { p ->
        add(LOCAL, p.horizon, p.native.distanceTo(pos))
        p.jvm?.let { add(LOCAL_JVM, p.horizon, it.distanceTo(pos)) }
    }

    /** At the epoch bump of [epoch]: [positionOf] is each entity's live position, read on the game thread. */
    fun onEpoch(epoch: Long, positionOf: (Int) -> Vec3?) = resolve(pendingRemote, epoch) { p ->
        positionOf(p.entityId)?.let { add(REMOTE, p.horizon, p.native.distanceTo(it)) }
    }

    /** metric -> "t<h>" -> stats; every metric and horizon is present, empty ones are zero. */
    fun stats(): Map<String, Map<String, CompareStats>> =
        reservoirs.mapValues { (_, byH) -> byH.entries.associate { (h, r) -> "t$h" to r.stats() } }

    private fun pending(target: Long, epoch: Long, h: Int, native: Trajectory, jvm: Trajectory?, id: Int) =
        Pending(target, epoch + h + MAX_LATE, epochs.globalGeneration, h, native.pos(h), jvm?.pos(h), id)

    private inline fun resolve(list: MutableList<Pending>, epoch: Long, onDue: (Pending) -> Unit) {
        val generation = epochs.globalGeneration
        val it = list.iterator()
        while (it.hasNext()) {
            val p = it.next()
            val due = p.target == epoch && p.generation == generation
            if (due) onDue(p)
            if (due || p.generation != generation || epoch > p.deadline) it.remove()
        }
    }

    private fun trim(list: MutableList<Pending>) {
        if (list.size > MAX_PENDING) list.subList(0, list.size - MAX_PENDING).clear()
    }

    private fun add(metric: String, h: Int, error: Double) = reservoirs.getValue(metric).getValue(h).add(error)

    companion object {
        val HORIZONS = intArrayOf(1, 5, 10, 20).toList()
        const val LOCAL = "local"
        const val LOCAL_JVM = "localJvm"
        const val REMOTE = "remote"
        const val REMOTE_JVM = "remoteJvm"
        private val METRICS = listOf(LOCAL, LOCAL_JVM, REMOTE, REMOTE_JVM)
        private const val MAX_LATE = 5
        private const val MAX_PENDING = 4096
        private const val LOCAL_ID = -1
    }
}
