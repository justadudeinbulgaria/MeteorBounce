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

import dev.babbaj.pathfinder.NetherPathfinder
import net.ccbluex.liquidbounce.LiquidBounce.logger
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.BlockChangeEvent
import net.ccbluex.liquidbounce.event.events.ChunkDeltaUpdateEvent
import net.ccbluex.liquidbounce.event.events.ChunkLoadEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.level.chunk.LevelChunk
import java.lang.ref.SoftReference
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * The pilot's own native world: every loaded chunk of [level] packed into a native elytra context
 * on a writer thread (as Baritone's elytra context does), kept current from chunk loads, block
 * changes and section updates, far chunks culled. Solid = anything but air and mushrooms (Baritone's rule).
 */
internal class ElytraChunkFeed(
    private val level: ClientLevel,
    nativeDimension: Int = NetherPathfinder.DIMENSION_NETHER,
) : EventListener, AutoCloseable {

    private val minY = level.minY
    private val maxHeight = minOf(level.height, ElytraNative.SECTIONS * 16)
    val ctx: Long = ElytraNative.newContext(maxHeight, nativeDimension)

    @Volatile
    private var open = true
    private var ticks = 0
    private val buffer = ChunkBuffer()
    private val retryQueue = ChunkRetryQueue()
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "MeteorBounce elytra chunks").apply { isDaemon = true } }

    override val running: Boolean get() = open

    /** Packs every chunk loaded now */
    fun start(radiusChunks: Int, centreX: Int, centreZ: Int) {
        for (x in centreX - radiusChunks..centreX + radiusChunks) for (z in centreZ - radiusChunks..centreZ + radiusChunks) {
            level.chunkSource.getChunk(x, z, false)?.takeIf { !it.isEmpty }?.let(::queue)
        }
    }

    private fun queue(chunk: LevelChunk) {
        if (!open) return
        val ref = SoftReference(chunk)
        runCatching { writer.execute { ref.get()?.takeIf { open }?.let(::pack) } }
    }

    /** Packs [chunk] off to the side and publishes it whole: a search never sees it half written (writer thread only) */
    private fun pack(chunk: LevelChunk) {
        val cx = chunk.pos.x()
        val cz = chunk.pos.z()
        runCatching {
            buffer.clear()
            val sections = chunk.sections
            for (index in 0 until minOf(sections.size, maxHeight shr 4)) {
                if (!open) return
                val section = sections[index]?.takeIf { !it.hasOnlyAir() } ?: continue
                SectionBits.pack { i -> ElytraBlockWrites.solid(section.getBlockState(i and 15, i shr 8, (i shr 4) and 15)) }
                    ?.let { buffer.putSection(index, it) }
            }
            if (open) {
                ElytraNative.insertChunk(ctx, cx, cz, buffer)
                retryQueue.onSucceeded(cx, cz)
            }
        }.onFailure { err ->
            // Concurrent PalettedContainer mutation on the main thread can throw ReportedException/ThreadingDetector;
            // re-queue for the next game tick so we never leave a permanent air hole in the native octree.
            if (open && retryQueue.enqueue(cx, cz)) {
                logger.debug("[Elytra] queued chunk ({}, {}) for retry after concurrent edit: {}", cx, cz, err.message)
            } else {
                logger.debug("[Elytra] dropped chunk ({}, {}) after retries exhausted: {}", cx, cz, err.message)
            }
        }
    }

    @Suppress("unused")
    private val chunkHandler = handler<ChunkLoadEvent> { event ->
        level.chunkSource.getChunk(event.x, event.z, false)?.let(::queue)
    }

    @Suppress("unused")
    private val blockHandler = handler<BlockChangeEvent> { event ->
        ElytraBlockWrites(minY, maxHeight).apply { add(event.blockPos, event.newState) }.let(::write)
    }

    /** Several blocks of one section at once (a /fill, an explosion, pistons): no BlockChangeEvent fires for these */
    @Suppress("unused")
    private val sectionHandler = handler<ChunkDeltaUpdateEvent> { event ->
        ElytraBlockWrites(minY, maxHeight).also { event.packet.runUpdates(it::add) }.let(::write)
    }

    private fun write(writes: ElytraBlockWrites) {
        if (writes.isEmpty || !open) return
        runCatching { writer.execute { if (open) writes.apply(ctx) } }
    }

    @Suppress("unused")
    private val cullHandler = handler<GameTickEvent> {
        if (!open) return@handler
        drainRetryQueue()
        val player = mc.player ?: return@handler
        if (++ticks % CULL_TICKS != 0) return@handler
        val (cx, cz) = player.blockX shr 4 to (player.blockZ shr 4)
        runCatching { writer.execute { if (open) ElytraNative.cull(ctx, cx, cz, CULL_DISTANCE) } }
    }

    private fun drainRetryQueue() {
        for ((cx, cz) in retryQueue.drainForTick()) {
            val chunk = level.chunkSource.getChunk(cx, cz, false)?.takeIf { !it.isEmpty }
            if (chunk != null) {
                queue(chunk)
            } else {
                retryQueue.onSucceeded(cx, cz)
            }
        }
    }

    override fun close() = close(free = true)

    /** Game-thread half of shutdown: marks closed, unregisters listeners, and signals native cancel immediately. */
    fun beginClose() {
        if (!open) return
        open = false
        retryQueue.clear()
        unregister()
        ElytraNative.cancel(ctx)
    }

    /** Worker-thread half of shutdown: drains the chunk writer and frees the native context if [free] is true. */
    fun finishClose(free: Boolean) {
        if (free) runCatching { writer.execute { ElytraNative.free(ctx) } }
        writer.shutdown()
        if (!writer.awaitTermination(2, TimeUnit.SECONDS)) logger.warn("[Elytra] chunk writer did not stop in time")
    }

    /** Stops the feed and cancels searches on the context; frees it once the writer is done unless [free] is false */
    fun close(free: Boolean) {
        beginClose()
        finishClose(free)
    }

    private companion object {
        const val CULL_TICKS = 200
        const val CULL_DISTANCE = 512
    }
}

/**
 * Thread-safe retry queue for chunk packs interrupted by concurrent `PalettedContainer` edits.
 * Bounds per-chunk retry attempts and per-tick drain rate so failed reads recover on the next
 * game tick without leaving permanent air holes in the native octree.
 */
internal class ChunkRetryQueue(
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val maxPending: Int = DEFAULT_MAX_PENDING,
) {
    private val lock = Any()
    private val pending = LinkedHashSet<Long>()
    private val attempts = HashMap<Long, Int>()

    val pendingCount: Int
        get() = synchronized(lock) { pending.size }

    fun enqueue(cx: Int, cz: Int): Boolean = synchronized(lock) {
        val key = packCoord(cx, cz)
        val nextAttempt = (attempts[key] ?: 0) + 1
        if (nextAttempt > maxRetries) {
            attempts.remove(key)
            pending.remove(key)
            return@synchronized false
        }
        if (key !in pending && pending.size >= maxPending) {
            return@synchronized false
        }
        attempts[key] = nextAttempt
        pending.add(key)
        true
    }

    fun onSucceeded(cx: Int, cz: Int) {
        val key = packCoord(cx, cz)
        synchronized(lock) {
            attempts.remove(key)
            pending.remove(key)
        }
    }

    fun drainForTick(maxItems: Int = DEFAULT_MAX_DRAIN_PER_TICK): List<Pair<Int, Int>> = synchronized(lock) {
        if (pending.isEmpty() || maxItems <= 0) return@synchronized emptyList()
        val out = ArrayList<Pair<Int, Int>>(minOf(pending.size, maxItems))
        val it = pending.iterator()
        while (it.hasNext() && out.size < maxItems) {
            val key = it.next()
            it.remove()
            out.add(unpackX(key) to unpackZ(key))
        }
        out
    }

    fun clear() {
        synchronized(lock) {
            pending.clear()
            attempts.clear()
        }
    }

    companion object {
        const val DEFAULT_MAX_RETRIES = 5
        const val DEFAULT_MAX_PENDING = 256
        const val DEFAULT_MAX_DRAIN_PER_TICK = 16

        private fun packCoord(cx: Int, cz: Int): Long =
            (cx.toLong() shl 32) or (cz.toLong() and 0xffffffffL)

        private fun unpackX(key: Long): Int = (key shr 32).toInt()

        private fun unpackZ(key: Long): Int = key.toInt()
    }
}
