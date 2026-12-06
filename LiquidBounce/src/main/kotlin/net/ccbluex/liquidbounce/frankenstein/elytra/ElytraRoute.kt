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
package net.ccbluex.liquidbounce.frankenstein.elytra

import net.ccbluex.liquidbounce.LiquidBounce.logger
import net.minecraft.core.BlockPos
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Routes for the pilot from the native search, off the game thread: clearance margin 2, then 1,
 * then today's tight cells, until one reaches the goal (else the partial route that got closest);
 * zones and the Nether's low-flight cost included; pulled tight into straight legs.
 */
internal class ElytraRoute(
    private val feed: ElytraChunkFeed,
    private val minY: Int,
    private val profile: DimensionFlightProfile,
) {

    /** Points for the controller (world coordinates, feet height), empty until the first route */
    @Volatile
    var current: List<V3> = emptyList()
        private set

    @Volatile
    var margin = -1
        private set

    private val generation = AtomicInteger()
    private val pending = AtomicInteger()

    @Volatile
    private var closed = false

    /** A search is queued or running */
    val searching: Boolean get() = pending.get() > 0

    /** Most searches ever queued at once (debug and tests) */
    @Volatile
    var maxPending = 0
        private set
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "MeteorBounce elytra route").apply { isDaemon = true } }

    /** Replans from [from] to [to] (world blocks); [then] runs on the worker with whether a route was found */
    fun request(from: BlockPos, to: BlockPos, zones: DoubleArray, then: (Boolean) -> Unit) {
        if (closed) return
        val mine = generation.incrementAndGet()
        maxPending = maxOf(maxPending, pending.incrementAndGet())
        val submitted = runCatching {
            worker.execute {
                try {
                    // A newer request replaced this one before it started: skip the search
                    if (mine != generation.get() || closed) return@execute
                    val found = runCatching { plan(from, to, zones) { mine != generation.get() || closed } }
                        .onFailure { logger.warn("[Elytra] route failed", it) }.getOrNull()
                    if (mine != generation.get()) return@execute
                    if (found != null) {
                        current = found.first
                        margin = found.second
                    }
                    then(found != null)
                } finally {
                    pending.decrementAndGet()
                }
            }
        }.isSuccess
        if (!submitted) {
            pending.decrementAndGet()
        }
    }

    /** Drops any route still being searched */
    fun cancel() {
        generation.incrementAndGet()
    }

    /** Game-thread half of shutdown: marks closed, cancels active searches, and shuts down the executor without blocking. */
    fun beginClose() {
        closed = true
        cancel()
        ElytraNative.cancel(feed.ctx)
        worker.shutdown()
    }

    /** Background half of shutdown: waits for the worker to finish so the native context can be freed safely. */
    fun awaitClose(): Boolean {
        val stopped = worker.awaitTermination(CLOSE_WAIT_SECONDS, TimeUnit.SECONDS)
        if (!stopped) logger.warn("[Elytra] route search did not stop in time; its native context is left allocated")
        return stopped
    }

    /**
     * Stops searching for good: cancels the context's searches (the native flag is permanent) and
     * waits for the worker, so the context can be freed afterwards without a search still using it.
     * Returns whether the worker stopped: when it did not, the context must not be freed.
     */
    fun close(): Boolean {
        beginClose()
        return awaitClose()
    }

    private fun plan(from: BlockPos, to: BlockPos, zones: DoubleArray, superseded: () -> Boolean): Pair<List<V3>, Int>? {
        val start = BlockPos(from.x, from.y - minY, from.z)
        val goal = BlockPos(to.x, to.y - minY, to.z)
        val lowY = if (profile.lowFactor > 1.0) profile.lowYWorld - minY else Int.MIN_VALUE
        val lowFactor = profile.lowFactor
        var best: Pair<RouteResult, Int>? = null
        for ((margin, timeout) in MARGINS) {
            if (superseded()) return null
            val result = ElytraNative.pathFind(feed.ctx, start, goal, margin, timeout, zones, lowY, lowFactor) ?: continue
            if (result.finished) return smooth(result.cells, margin, superseded)?.let { it to margin }
            if (best == null || closer(result, best.first, goal)) best = result to margin
        }
        return best?.let { (result, margin) -> smooth(result.cells, margin, superseded)?.let { it to margin } }
    }

    private fun closer(a: RouteResult, b: RouteResult, goal: BlockPos) =
        a.cells.last().distSqr(goal) < b.cells.last().distSqr(goal)

    /** Cell corners → feet positions, pulled tight with the hitbox's corners (grown by the margin) */
    private fun smooth(cells: List<BlockPos>, margin: Int, superseded: () -> Boolean): List<V3>? {
        val points = cells.map { V3(it.x + 1.0, it.y + 1.0 - HALF_HITBOX, it.z + 1.0) }
        val grow = HALF_HITBOX + margin
        val corners = listOf(-grow to -grow, -grow to grow, grow to -grow, grow to grow)
        val smoothed = RouteSmoother.smooth(points, MAX_LEG) { a, b ->
            // Never raycast into a context that is being closed
            if (superseded() || (b - a).length() > MAX_LEG) return@smooth false
            val from = corners.flatMap { (dx, dz) -> listOf(V3(a.x + dx, a.y, a.z + dz), V3(a.x + dx, a.y + HITBOX, a.z + dz)) }
            val to = corners.flatMap { (dx, dz) -> listOf(V3(b.x + dx, b.y, b.z + dz), V3(b.x + dx, b.y + HITBOX, b.z + dz)) }
            ElytraNative.visibleAll(feed.ctx, from, to)
        }
        if (superseded()) return null
        return smoothed.map { V3(it.x, it.y + minY, it.z) }
    }

    private companion object {
        const val HITBOX = 0.6
        const val CLOSE_WAIT_SECONDS = 5L
        const val HALF_HITBOX = 0.3
        /** Longest straight leg kept by smoothing; also bounds its raycasts */
        const val MAX_LEG = 128.0
        val MARGINS = listOf(2 to 3_000, 1 to 3_000, 0 to 10_000)
    }
}
