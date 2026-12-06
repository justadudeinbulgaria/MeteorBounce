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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis

import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData

/**
 * Pure Minecraft 26.2 `LevelChunkSection` binary scanner for anti-xray palette leaks (`HIDDEN`)
 * and live target block occurrences (`VISIBLE`).
 *
 * MC 26.2 `LevelChunkSection` wire format:
 * 1. `nonEmptyBlockCount` (unsigned short, 2 bytes)
 * 2. `fluidCount` (unsigned short, 2 bytes — added in MC 26.2)
 * 3. `states` (`PalettedContainer<BlockState>`, 4096 entries, local max 8 bits, min 4 bits, fixed-size `long[]`)
 * 4. `biomes` (`PalettedContainerRO<Holder<Biome>>`, 64 entries, local max 3 bits, min 1 bit, fixed-size `long[]`)
 */
object HiddenDebrisScanner {

    private const val BLOCK_VALUES = 4096
    private const val BIOME_VALUES = 64
    private const val BLOCK_PALETTE_BITS = 8
    private const val BLOCK_MIN_BITS = 4
    private const val BIOME_PALETTE_BITS = 3
    private const val BIOME_MIN_BITS = 1
    private const val MAX_DIRECT_BITS = 30
    private const val HEADER_BYTES = 4

    enum class MatchKind {
        HIDDEN,
        VISIBLE,
    }

    data class SectionHit(val sectionY: Int, val kind: MatchKind)

    private data class PaletteScan(
        val paletteHasTarget: Boolean,
        val visibleCount: Int,
    ) {
        val matchKind: MatchKind?
            get() = when {
                paletteHasTarget && visibleCount == 0 -> MatchKind.HIDDEN
                visibleCount > 0 -> MatchKind.VISIBLE
                else -> null
            }
    }

    /**
     * Scans [chunkData] safely, releasing its internal read buffer before returning.
     *
     * Returns `emptyList()` if the payload is truncated, malformed, or leaves trailing unread bytes.
     */
    fun findSections(
        chunkData: ClientboundLevelChunkPacketData,
        sectionCount: Int,
        minSectionY: Int,
        targetStateId: Int,
        includeVisible: Boolean = true,
    ): List<SectionHit> {
        if (sectionCount < 0 || targetStateId < 0) {
            return emptyList()
        }

        val buf = chunkData.readBuffer
        return try {
            val hits = scanSectionsInternal(buf, sectionCount, minSectionY, targetStateId, includeVisible)
            if (hits != null && buf.readableBytes() == 0) hits else emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        } finally {
            buf.release()
        }
    }

    /**
     * Scans [sectionCount] consecutive MC 26.2 `LevelChunkSection` records from [buf].
     *
     * Does not release [buf] (caller retains buffer ownership). Returns `emptyList()` safely
     * on truncated or malformed section data.
     */
    fun scanSections(
        buf: FriendlyByteBuf,
        sectionCount: Int,
        minSectionY: Int,
        targetStateId: Int,
        includeVisible: Boolean = true,
    ): List<SectionHit> {
        if (sectionCount <= 0 || targetStateId < 0) {
            return emptyList()
        }
        return try {
            scanSectionsInternal(buf, sectionCount, minSectionY, targetStateId, includeVisible) ?: emptyList()
        } catch (_: RuntimeException) {
            emptyList()
        }
    }

    private fun scanSectionsInternal(
        buf: FriendlyByteBuf,
        sectionCount: Int,
        minSectionY: Int,
        targetStateId: Int,
        includeVisible: Boolean,
    ): List<SectionHit>? {
        val hits = ArrayList<SectionHit>()

        for (i in 0 until sectionCount) {
            if (buf.readableBytes() < HEADER_BYTES) {
                return null
            }
            val nonEmptyBlocks = buf.readUnsignedShort()
            buf.readUnsignedShort() // fluidCount (MC 26.2)

            val blocks = readPalette(
                buf = buf,
                valueCount = BLOCK_VALUES,
                maxPaletteBits = BLOCK_PALETTE_BITS,
                minBits = BLOCK_MIN_BITS,
                target = targetStateId,
                scanDirect = includeVisible,
            ) ?: return null

            // Skip biome container (no target lookup needed)
            readPalette(
                buf = buf,
                valueCount = BIOME_VALUES,
                maxPaletteBits = BIOME_PALETTE_BITS,
                minBits = BIOME_MIN_BITS,
                target = -1,
                scanDirect = false,
            ) ?: return null

            if (nonEmptyBlocks > 0) {
                val kind = blocks.matchKind
                if (kind == MatchKind.HIDDEN || (includeVisible && kind == MatchKind.VISIBLE)) {
                    hits.add(SectionHit(minSectionY + i, kind))
                }
            }
        }
        return hits
    }

    private class PaletteMeta(
        val storageBits: Int,
        val palette: IntArray?,
    )

    private fun readPalette(
        buf: FriendlyByteBuf,
        valueCount: Int,
        maxPaletteBits: Int,
        minBits: Int,
        target: Int,
        scanDirect: Boolean,
    ): PaletteScan? {
        val meta = readPaletteMeta(buf, maxPaletteBits, minBits) ?: return null
        val longBytes = computeLongStorageBytes(meta.storageBits, valueCount)
        if (longBytes < 0 || longBytes > buf.readableBytes()) {
            return null
        }

        val paletteHasTarget = meta.palette != null && target >= 0 && meta.palette.contains(target)
        val shouldInspectStorage = paletteHasTarget || (meta.palette == null && target >= 0 && scanDirect)
        if (!shouldInspectStorage) {
            buf.skipBytes(longBytes)
            return PaletteScan(paletteHasTarget = false, visibleCount = 0)
        }

        val visibleCount = countTargetOccurrences(
            buf = buf,
            valueCount = valueCount,
            storageBits = meta.storageBits,
            palette = meta.palette,
            target = target,
        ) ?: return null

        buf.skipBytes(longBytes)
        return PaletteScan(paletteHasTarget = paletteHasTarget, visibleCount = visibleCount)
    }

    private fun readPaletteMeta(
        buf: FriendlyByteBuf,
        maxPaletteBits: Int,
        minBits: Int,
    ): PaletteMeta? {
        if (buf.readableBytes() < 1) {
            return null
        }
        val bits = buf.readUnsignedByte().toInt()
        if (bits == 0) {
            return PaletteMeta(storageBits = 0, palette = intArrayOf(buf.readVarInt()))
        }
        if (bits <= maxPaletteBits) {
            val storageBits = maxOf(minBits, bits)
            val size = buf.readVarInt()
            if (size <= 0 || size > (1 shl storageBits)) {
                return null
            }
            return PaletteMeta(storageBits = storageBits, palette = IntArray(size) { buf.readVarInt() })
        }
        if (bits > MAX_DIRECT_BITS) {
            return null
        }
        return PaletteMeta(storageBits = bits, palette = null)
    }

    private fun computeLongStorageBytes(storageBits: Int, valueCount: Int): Int {
        if (storageBits == 0) {
            return 0
        }
        val valuesPerLong = 64 / storageBits
        if (valuesPerLong <= 0) {
            return -1
        }
        val longs = (valueCount + valuesPerLong - 1) / valuesPerLong
        return longs * Long.SIZE_BYTES
    }

    private fun countTargetOccurrences(
        buf: FriendlyByteBuf,
        valueCount: Int,
        storageBits: Int,
        palette: IntArray?,
        target: Int,
    ): Int? {
        if (storageBits == 0) {
            return if (palette != null && palette[0] == target) valueCount else 0
        }

        val start = buf.readerIndex()
        val valuesPerLong = 64 / storageBits
        val mask = (1L shl storageBits) - 1L
        var count = 0

        for (i in 0 until valueCount) {
            val longIndex = i / valuesPerLong
            val bitIndex = i - longIndex * valuesPerLong
            val raw = ((buf.getLong(start + longIndex * Long.SIZE_BYTES) ushr (bitIndex * storageBits)) and mask).toInt()
            val value = if (palette == null) {
                raw
            } else if (raw in palette.indices) {
                palette[raw]
            } else {
                return null
            }
            if (value == target) {
                count++
            }
        }
        return count
    }
}
