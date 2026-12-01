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

import baritone.api.BaritoneAPI
import baritone.api.utils.BlockUtils
import baritone.cache.CachedChunk
import baritone.pathing.movement.MovementHelper
import baritone.utils.BlockStateInterface
import baritone.utils.accessor.IPalettedContainer
import net.ccbluex.liquidbounce.features.module.modules.render.ModulePerformance
import net.ccbluex.liquidbounce.injection.mixins.baritone.CachedChunkInvoker
import net.ccbluex.liquidbounce.injection.mixins.baritone.ChunkPackerInvoker
import net.ccbluex.liquidbounce.utils.client.logger
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.GlobalPalette
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.Palette
import net.minecraft.world.level.chunk.PalettedContainer
import java.util.BitSet

/**
 * Native replacement for Baritone's `ChunkPacker.pack`, which classifies all ~98k blocks of a chunk
 * one by one whenever a chunk loads.
 *
 * Each section's palette entries are classified once with Baritone's own rules
 * ([ChunkPackerInvoker.classify]); the native code then decodes the packed block storage and writes
 * the 2-bit cache. Water, whose class depends on neighbouring blocks, and blocks Baritone keeps track
 * of are finished here with Baritone's code, block by block. Any problem returns null, and Baritone
 * packs the chunk itself.
 */
object NativeChunkPacker {

    private const val SECTION_WORDS = 128
    private const val CLASS_NEEDS_JAVA = 4
    private const val CLASS_TRACKED = 8
    private const val MAX_FAILURES = 20

    /** Set by the comparison endpoint to run Baritone's own packer on this thread */
    @JvmField
    val bypass: ThreadLocal<Boolean> = ThreadLocal.withInitial { false }

    private val flaggedBuffer = ThreadLocal.withInitial { ShortArray(4096) }

    /** Classes for the global palette (every block state), valid for one allowWalkOnMagmaBlocks value */
    @Volatile
    private var globalClasses: Pair<Boolean, ByteArray>? = null

    @Volatile
    private var failures = 0

    /** Chunks Baritone cached through the native path this session */
    val livePacks = java.util.concurrent.atomic.AtomicLong()

    @JvmStatic
    fun countLivePack() {
        livePacks.incrementAndGet()
    }

    @JvmStatic
    fun shouldRun(): Boolean =
        ModulePerformance.nativeBaritone && BaritoneNativeCache.available && failures < MAX_FAILURES && !bypass.get()

    @JvmStatic
    fun pack(chunk: LevelChunk): CachedChunk? = try {
        packOrNull(chunk)
    } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
        // Errors too (a hook that did not apply, a missing symbol): Baritone's packer thread would
        // drop the chunk instead of packing it in Java
        if (++failures == MAX_FAILURES) {
            logger.warn("[Baritone] Native chunk packing failed {} times, using Baritone's own packing", failures, e)
        }
        null
    }

    private fun packOrNull(chunk: LevelChunk): CachedChunk? {
        val height = chunk.level.dimensionType().height()
        val words = LongArray((CachedChunk.size(height) + 63) ushr 6)
        val special = HashMap<String, MutableList<BlockPos>>()
        val flagged = flaggedBuffer.get()
        val sections = chunk.sections

        for (sectionIndex in 0 until height / 16) {
            val section = sections.getOrNull(sectionIndex) ?: continue
            @Suppress("UNCHECKED_CAST")
            val container = section.states as PalettedContainer<BlockState>
            val accessor = container as IPalettedContainer<BlockState>
            val storage = accessor.storage ?: return null
            val classes = classesFor(accessor.palette, chunk) ?: return null

            val count = BaritoneNativeCache.packSection(
                storage.raw, storage.bits, classes, words, sectionIndex * SECTION_WORDS, flagged
            )
            if (count < 0) return null
            for (i in 0 until count) {
                finishBlock(chunk, container, sectionIndex, flagged[i].toInt(), words, special)
            }
        }

        return CachedChunkInvoker.create(
            chunk.pos.x(), chunk.pos.z(), height, BitSet.valueOf(words), overview(chunk, words, height),
            special, System.currentTimeMillis()
        )
    }

    /** Water gets Baritone's neighbour-aware class; tracked blocks are recorded, in Baritone's order. */
    @Suppress("LongParameterList")
    private fun finishBlock(
        chunk: LevelChunk,
        container: PalettedContainer<BlockState>,
        sectionIndex: Int,
        index: Int,
        words: LongArray,
        special: MutableMap<String, MutableList<BlockPos>>
    ) {
        val x = index and 15
        val z = (index shr 4) and 15
        val y1 = index shr 8
        val y = (sectionIndex shl 4) or y1
        val state = container.get(x, y1, z)

        if (MovementHelper.isWater(state)) {
            val bits = ChunkPackerInvoker.classify(state, chunk, x, y + chunk.minY, z).bits
            val position = CachedChunk.getPositionIndex(x, y, z)
            setBit(words, position, bits[0])
            setBit(words, position + 1, bits[1])
        }
        if (state.block in CachedChunk.BLOCKS_TO_KEEP_TRACK_OF) {
            special.computeIfAbsent(BlockUtils.blockToString(state.block)) { ArrayList() }
                .add(BlockPos(x, y + chunk.minY, z))
        }
    }

    private fun setBit(words: LongArray, bit: Int, value: Boolean) {
        val mask = 1L shl (bit and 63)
        words[bit ushr 6] = if (value) words[bit ushr 6] or mask else words[bit ushr 6] and mask.inv()
    }

    private fun bit(words: LongArray, bit: Int) = words[bit ushr 6] and (1L shl (bit and 63)) != 0L

    /** Top non-air block of each column, as in ChunkPacker.pack */
    private fun overview(chunk: LevelChunk, words: LongArray, height: Int): Array<BlockState> =
        Array(256) { column ->
            val x = column and 15
            val z = column shr 4
            var top: BlockState = Blocks.AIR.defaultBlockState()
            for (y in height - 1 downTo 0) {
                val position = CachedChunk.getPositionIndex(x, y, z)
                if (bit(words, position) || bit(words, position + 1)) {
                    top = BlockStateInterface.getFromChunk(chunk, x, y, z)
                    break
                }
            }
            top
        }

    private fun classesFor(palette: Palette<BlockState>, chunk: LevelChunk): ByteArray? {
        if (palette is GlobalPalette<*>) return globalTable(chunk)
        val size = palette.size
        if (size <= 0) return null
        return ByteArray(size) { classify(palette.valueFor(it), chunk) }
    }

    private fun globalTable(chunk: LevelChunk): ByteArray {
        val magma = BaritoneAPI.getSettings().allowWalkOnMagmaBlocks.value
        globalClasses?.let { (key, table) -> if (key == magma) return table }
        val registry = Block.BLOCK_STATE_REGISTRY
        val table = ByteArray(registry.size()) { id -> registry.byId(id)?.let { classify(it, chunk) } ?: 0 }
        globalClasses = magma to table
        return table
    }

    /**
     * Class byte for one block state: Baritone's path type in bits 0-1, [CLASS_NEEDS_JAVA] for water,
     * [CLASS_TRACKED] for blocks Baritone remembers. Apart from water, Baritone's classification does
     * not depend on the position, so it is asked once per palette entry.
     */
    private fun classify(state: BlockState, chunk: LevelChunk): Byte {
        var cls = if (MovementHelper.isWater(state)) {
            CLASS_NEEDS_JAVA
        } else {
            val bits = ChunkPackerInvoker.classify(state, chunk, 0, chunk.minY, 0).bits
            (if (bits[0]) 2 else 0) or (if (bits[1]) 1 else 0)
        }
        if (state.block in CachedChunk.BLOCKS_TO_KEEP_TRACK_OF) cls = cls or CLASS_TRACKED
        return cls.toByte()
    }
}
