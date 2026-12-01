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

package net.ccbluex.liquidbounce.frankenstein.baritone.accel

import baritone.cache.CachedChunk
import baritone.cache.ChunkPacker
import net.ccbluex.liquidbounce.injection.mixins.baritone.CachedChunkInvoker
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.world.level.chunk.LevelChunk

/**
 * Checks native packing against Baritone's own on the chunks around the player, and times both.
 * Behind the bridge API's debug route; runs on the game thread.
 */
object PackComparison {

    data class Result(
        val chunks: Int,
        val mismatches: List<String>,
        val javaMicrosPerChunk: Double?,
        val nativeMicrosPerChunk: Double?,
        /** Chunks Baritone cached natively since the game started */
        val liveNativePacks: Long = NativeChunkPacker.livePacks.get()
    )

    private const val BENCH_ROUNDS = 5

    fun run(radius: Int, bench: Boolean): Result {
        val player = mc.player ?: return Result(0, listOf("not in a world"), null, null)
        val level = mc.level ?: return Result(0, listOf("not in a world"), null, null)
        val chunks = ArrayList<LevelChunk>()
        val (cx, cz) = player.blockX shr 4 to (player.blockZ shr 4)
        for (x in cx - radius..cx + radius) for (z in cz - radius..cz + radius) {
            level.chunkSource.getChunk(x, z, false)?.takeIf { !it.isEmpty }?.let(chunks::add)
        }

        val mismatches = ArrayList<String>()
        for (chunk in chunks) {
            val java = javaPack(chunk)
            val native = NativeChunkPacker.pack(chunk)
            val where = "chunk ${chunk.pos.x()},${chunk.pos.z()}"
            when {
                native == null -> mismatches += "$where: native packing returned nothing"
                data(java) != data(native) -> mismatches += "$where: cache bits differ"
                !java.overview.contentEquals(native.overview) -> mismatches += "$where: overview differs"
                java.relativeBlocks != native.relativeBlocks -> mismatches += "$where: tracked blocks differ"
            }
        }

        if (!bench || chunks.isEmpty()) return Result(chunks.size, mismatches, null, null)
        val javaTime = time(chunks) { javaPack(it) }
        val nativeTime = time(chunks) { NativeChunkPacker.pack(it) }
        return Result(chunks.size, mismatches, javaTime, nativeTime)
    }

    private fun javaPack(chunk: LevelChunk): CachedChunk {
        NativeChunkPacker.bypass.set(true)
        try {
            return ChunkPacker.pack(chunk)
        } finally {
            NativeChunkPacker.bypass.set(false)
        }
    }

    private fun data(chunk: CachedChunk) = (chunk as CachedChunkInvoker).`liquid_bounce$getData`()

    /** Mean microseconds per chunk over [BENCH_ROUNDS] rounds, after one warm-up round */
    private inline fun time(chunks: List<LevelChunk>, pack: (LevelChunk) -> Any?): Double {
        chunks.forEach { pack(it) }
        val start = System.nanoTime()
        repeat(BENCH_ROUNDS) { chunks.forEach { pack(it) } }
        return (System.nanoTime() - start) / 1000.0 / (BENCH_ROUNDS * chunks.size)
    }
}
