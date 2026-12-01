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

package net.ccbluex.liquidbounce.frankenstein.baritone.elytra

import dev.babbaj.pathfinder.NetherPathfinder
import dev.babbaj.pathfinder.Octree
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import java.lang.foreign.MemorySegment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The dev.babbaj.pathfinder classes as Baritone uses them, backed by MeteorBounce's native elytra
 * pathfinder. Skipped where the native library is not built.
 */
class ElytraPathfinderTest {

    @BeforeEach
    fun requireNative() {
        assumeTrue(NetherPathfinder.isThisSystemSupported(), "native elytra pathfinder not available")
    }

    /** Baritone's BetterBlockPos.deserializeFromLong */
    private fun unpack(v: Long) = Triple(
        (v shl (64 - 38 - 26) shr (64 - 26)).toInt(),
        (v shl (64 - 26 - 12) shr (64 - 12)).toInt(),
        (v shl (64 - 26) shr (64 - 26)).toInt()
    )

    private fun context(): Long =
        NetherPathfinder.newContext(0L, null, NetherPathfinder.DIMENSION_NETHER, 128, true)

    @Test
    fun `blocks round-trip through Octree`() {
        val ctx = context()
        val chunk = NetherPathfinder.allocateAndInsertChunk(ctx, 0, 0)
        assertFalse(Octree.getBlock(chunk, 3, 70, 9))
        Octree.setBlock(chunk, 3, 70, 9, true)
        assertTrue(Octree.getBlock(chunk, 3, 70, 9))
        assertFalse(Octree.getBlock(chunk, 4, 70, 9))
        Octree.setBlock(chunk, 3, 70, 9, false)
        assertFalse(Octree.getBlock(chunk, 3, 70, 9))
        NetherPathfinder.freeContext(ctx)
    }

    @Test
    fun `Baritone's raw section write reads as a solid section`() {
        val ctx = context()
        val chunk = NetherPathfinder.allocateAndInsertChunk(ctx, 0, 0)
        // Baritone: UNSAFE.setMemory(chunkPtr + section * 2, 2, 0xFF)
        MemorySegment.ofAddress(chunk + 2 * 4).reinterpret(2).fill(0xFF.toByte())
        assertTrue(Octree.getBlock(chunk, 0, 64, 0) && Octree.getBlock(chunk, 15, 79, 15))
        assertFalse(Octree.getBlock(chunk, 0, 80, 0))
        NetherPathfinder.freeContext(ctx)
    }

    @Test
    fun `an open flight is found, start and goal included`() {
        val ctx = context()
        for (x in -3..1) for (z in -2..1) NetherPathfinder.allocateAndInsertChunk(ctx, x, z)
        val segment = assertNotNull(
            NetherPathfinder.pathFind(ctx, -10, 64, -5, -40, 70, 12, true, false, 2000, false, 8.0)
        )
        assertTrue(segment.finished)
        assertEquals(Triple(-10, 64, -5), unpack(segment.packed.first()))
        assertEquals(Triple(-40, 70, 12), unpack(segment.packed.last()))
        NetherPathfinder.freeContext(ctx)
    }

    @Test
    fun `visibility follows Baritone's any and all conventions`() {
        val ctx = context()
        val chunk = NetherPathfinder.allocateAndInsertChunk(ctx, 0, 0)
        Octree.setBlock(chunk, 5, 64, 0, true)
        val mode = NetherPathfinder.CACHE_MISS_SOLID
        assertTrue(NetherPathfinder.isVisible(ctx, mode, 0.5, 70.5, 0.5, 10.5, 70.5, 0.5))
        assertFalse(NetherPathfinder.isVisible(ctx, mode, 0.5, 64.5, 0.5, 10.5, 64.5, 0.5))

        val src = doubleArrayOf(0.5, 70.5, 0.5, 0.5, 64.5, 0.5)
        val dst = doubleArrayOf(10.5, 70.5, 0.5, 10.5, 64.5, 0.5)
        assertEquals(0, NetherPathfinder.isVisibleMulti(ctx, mode, 2, src, dst, true))
        assertEquals(1, NetherPathfinder.isVisibleMulti(ctx, mode, 2, src, dst, false))

        val hits = BooleanArray(2)
        val hitPos = DoubleArray(6)
        NetherPathfinder.raytrace(ctx, mode, 2, src, dst, hits, hitPos)
        assertEquals(listOf(false, true), hits.toList())
        assertEquals(5.0, hitPos[3], 1e-9)
        NetherPathfinder.raytrace(ctx, mode, 2, src, dst, hits, null)
        assertEquals(listOf(false, true), hits.toList())
        NetherPathfinder.freeContext(ctx)
    }

    @Test
    fun `chunk bookkeeping`() {
        val ctx = context()
        assertEquals(0L, NetherPathfinder.getChunk(ctx, 9, 9))
        assertFalse(NetherPathfinder.hasChunkFromJava(ctx, 9, 9))
        val solid = NetherPathfinder.getChunkOrDefault(ctx, 9, 9, true)
        assertTrue(Octree.getBlock(solid, 1, 100, 1))
        NetherPathfinder.allocateAndInsertChunk(ctx, 9, 9)
        assertTrue(NetherPathfinder.hasChunkFromJava(ctx, 9, 9))
        NetherPathfinder.cullFarChunks(ctx, 0, 0, 50)
        assertFalse(NetherPathfinder.hasChunkFromJava(ctx, 9, 9))
        assertTrue(NetherPathfinder.cancel(ctx))
        NetherPathfinder.freeContext(ctx)
    }

    @Test
    fun `Baritone reads the constants as fields`() {
        assertEquals(2, NetherPathfinder.CACHE_MISS_SOLID)
        assertEquals(1, NetherPathfinder.DIMENSION_NETHER)
    }

    /**
     * Baritone gives a search up to 10 s. A search must not hold up the JVM meanwhile: a garbage
     * collection during it (which the render thread would otherwise wait for) completes promptly.
     */
    @Test
    @Suppress("ExplicitGarbageCollectionCall") // a collection during the search is what is being tested
    fun `a long search does not block garbage collection`() {
        val ctx = NetherPathfinder.newContext(0L, null, NetherPathfinder.DIMENSION_NETHER, 384, true)
        // A loaded maze of pillars around the start keeps the search busy until its time limit
        for (x in -6..6) for (z in -6..6) {
            val chunk = NetherPathfinder.allocateAndInsertChunk(ctx, x, z)
            for (i in 0 until 16) for (y in 0 until 384 step 3) Octree.setBlock(chunk, i, y, (i * 7) % 16, true)
        }
        var searchMillis = 0L
        val search = Thread {
            val t = System.nanoTime()
            NetherPathfinder.pathFind(ctx, 0, 100, 0, 30_000_000, 100, 0, false, false, 2000, false, 8.0)
            searchMillis = (System.nanoTime() - t) / 1_000_000
        }
        search.start()
        Thread.sleep(300)
        val start = System.nanoTime()
        System.gc()
        val gcMillis = (System.nanoTime() - start) / 1_000_000
        search.join()
        NetherPathfinder.freeContext(ctx)
        assumeTrue(searchMillis > 1000, "the search ended too early ($searchMillis ms) to test anything")
        assertTrue(gcMillis < 1000, "GC waited $gcMillis ms for a $searchMillis ms search")
    }

    /**
     * The pilot's chunk feed inserts chunks while its search runs. The insert waits for the store's write lock,
     * which the search holds (shared) for its whole run: inside a critical call that wait keeps the JVM from a
     * safepoint, so a garbage collection meanwhile (and the game, which waits for it) stops until the search ends.
     */
    @Test
    @Suppress("ExplicitGarbageCollectionCall") // a collection during the waiting insert is what is being tested
    fun `a chunk inserted during a long search does not block garbage collection`() {
        val ctx = NetherPathfinder.newContext(0L, null, NetherPathfinder.DIMENSION_NETHER, 384, true)
        for (x in -6..6) for (z in -6..6) {
            val chunk = NetherPathfinder.allocateAndInsertChunk(ctx, x, z)
            for (i in 0 until 16) for (y in 0 until 384 step 3) Octree.setBlock(chunk, i, y, (i * 7) % 16, true)
        }
        var searchMillis = 0L
        val search = Thread {
            val t = System.nanoTime()
            NetherPathfinder.pathFind(ctx, 0, 100, 0, 30_000_000, 100, 0, false, false, 2000, false, 8.0)
            searchMillis = (System.nanoTime() - t) / 1_000_000
        }
        search.start()
        Thread.sleep(300)
        val insert = Thread { NetherPathfinder.allocateAndInsertChunk(ctx, 40, 40) }
        insert.start()
        Thread.sleep(200)
        val start = System.nanoTime()
        System.gc()
        val gcMillis = (System.nanoTime() - start) / 1_000_000
        search.join()
        insert.join()
        NetherPathfinder.freeContext(ctx)
        assumeTrue(searchMillis > 1000, "the search ended too early ($searchMillis ms) to test anything")
        assertTrue(gcMillis < 1000, "GC waited $gcMillis ms behind a chunk insert during a $searchMillis ms search")
    }
}
