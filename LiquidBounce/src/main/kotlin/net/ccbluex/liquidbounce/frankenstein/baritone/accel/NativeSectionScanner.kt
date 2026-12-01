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

import baritone.api.utils.BlockOptionalMetaLookup
import baritone.utils.accessor.IPalettedContainer
import net.ccbluex.liquidbounce.features.module.modules.render.ModulePerformance
import net.ccbluex.liquidbounce.utils.client.logger
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.GlobalPalette
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.Palette
import net.minecraft.world.level.chunk.SingleValuePalette

/**
 * Native replacement for the inner loop of Baritone's `FasterWorldScanner.visitSection`: decodes a
 * section's block storage and returns the indices whose palette entry is wanted, in Baritone's
 * order. Single-value sections and every failure stay with Baritone's own code.
 */
object NativeSectionScanner {

    private const val SECTION_BLOCKS = 4096
    private const val MAX_FAILURES = 20

    @Volatile
    private var failures = 0

    /** Set by the comparison endpoint while it runs Baritone's own scan (scans run on several threads) */
    @Volatile
    @JvmField
    var forceJava = false

    private val hitBuffer = ThreadLocal.withInitial { ShortArray(SECTION_BLOCKS) }

    /** Global-palette filter for the lookup of the scan running on this thread */
    private val globalFilter = ThreadLocal<Pair<BlockOptionalMetaLookup, ByteArray>?>()

    private fun enabled() = ModulePerformance.nativeBaritone && !forceJava

    /** Returns true when the section was handled and Baritone's loop must not run. */
    @JvmStatic
    @Suppress("LongParameterList")
    fun visit(
        lookup: BlockOptionalMetaLookup,
        section: LevelChunkSection?,
        blocks: MutableList<BlockPos>,
        chunkX: Long,
        sectionY: Int,
        chunkZ: Long
    ): Boolean {
        if (!enabled() || !BaritoneNativeCache.scanAvailable || failures >= MAX_FAILURES) return false
        return try {
            visitNatively(lookup, section, blocks, chunkX, sectionY, chunkZ)
        } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
            if (++failures == MAX_FAILURES) {
                logger.warn("[Baritone] Native block scan failed {} times, using Baritone's own scan", failures, e)
            }
            false
        }
    }

    @Suppress("LongParameterList")
    private fun visitNatively(
        lookup: BlockOptionalMetaLookup,
        section: LevelChunkSection?,
        blocks: MutableList<BlockPos>,
        chunkX: Long,
        sectionY: Int,
        chunkZ: Long
    ): Boolean {
        if (section == null || section.hasOnlyAir()) return false

        @Suppress("UNCHECKED_CAST")
        val accessor = section.states as IPalettedContainer<BlockState>
        val storage = accessor.storage ?: return false
        val palette = accessor.palette
        if (palette is SingleValuePalette<*> || storage.bits == 0) return false

        // No palette entry is wanted: Baritone adds nothing either
        val filter = filterFor(lookup, palette) ?: return true
        val hits = hitBuffer.get()
        val count = BaritoneNativeCache.scanSection(storage.raw, storage.bits, storage.size, filter, hits)
        if (count < 0) return false

        (blocks as? ArrayList<BlockPos>)?.ensureCapacity(blocks.size + count)
        val x0 = chunkX.toInt()
        val z0 = chunkZ.toInt()
        for (i in 0 until count) {
            val index = hits[i].toInt()
            blocks += BlockPos(x0 + (index and 15), sectionY + (index shr 8), z0 + ((index shr 4) and 15))
        }
        return true
    }

    /** One byte per palette entry, 1 = wanted; null when nothing in a local palette is wanted. */
    private fun filterFor(lookup: BlockOptionalMetaLookup, palette: Palette<BlockState>): ByteArray? {
        if (palette is GlobalPalette<*>) return globalFilterFor(lookup)
        var any = false
        val filter = ByteArray(palette.size) { i ->
            if (lookup.has(palette.valueFor(i))) {
                any = true
                1
            } else {
                0
            }
        }
        return filter.takeIf { any }
    }

    /** As Baritone's getIncludedFilterIndicesFromRegistry, built once per lookup and thread */
    private fun globalFilterFor(lookup: BlockOptionalMetaLookup): ByteArray {
        globalFilter.get()?.let { (cached, table) -> if (cached === lookup) return table }
        val registry = Block.BLOCK_STATE_REGISTRY
        val table = ByteArray(registry.size())
        for (block in lookup.blocks()) {
            for (state in block.allBlockStates) table[registry.getId(state)] = 1
        }
        globalFilter.set(lookup to table)
        return table
    }

    /**
     * A local palette's states by index, read directly instead of through Baritone's network-buffer
     * round trip; null for the global palette (Baritone handles it) or when acceleration is off.
     */
    @JvmStatic
    fun paletteStates(palette: Palette<BlockState>): Array<BlockState>? {
        if (!enabled() || palette is GlobalPalette<*>) return null
        return Array(palette.size) { palette.valueFor(it) }
    }
}
