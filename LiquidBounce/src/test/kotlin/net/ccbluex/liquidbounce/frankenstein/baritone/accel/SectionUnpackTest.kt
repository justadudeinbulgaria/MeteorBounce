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

import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * The native section packer against a plain Kotlin decoder of the same rules, for every storage
 * width Minecraft uses. Pure data: no Minecraft or Baritone classes.
 */
class SectionUnpackTest {

    @BeforeEach
    fun requireNative() {
        assumeTrue(BaritoneNativeCache.available, "native library not built for this platform")
    }

    /** Packs 4096 entries the way SimpleBitStorage does: values never span two longs. */
    private fun storage(entries: IntArray, bits: Int): LongArray {
        if (bits == 0) return LongArray(0)
        val perLong = 64 / bits
        val data = LongArray((SECTION_BLOCKS + perLong - 1) / perLong)
        for (i in 0 until SECTION_BLOCKS) {
            data[i / perLong] = data[i / perLong] or (entries[i].toLong() shl ((i % perLong) * bits))
        }
        return data
    }

    /** Reference: 2 bits per block in BitSet order (bits[0] at 2i, bits[1] at 2i+1), flagged when class & 0x0C. */
    private fun referencePack(entries: IntArray, entryClass: ByteArray): Pair<LongArray, List<Int>> {
        val words = LongArray(SECTION_WORDS)
        val flagged = ArrayList<Int>()
        for (i in 0 until SECTION_BLOCKS) {
            val c = entryClass[entries[i]].toInt()
            val high = (c shr 1) and 1
            val low = c and 1
            if (high == 1) words[(2 * i) shr 6] = words[(2 * i) shr 6] or (1L shl ((2 * i) and 63))
            if (low == 1) words[(2 * i + 1) shr 6] = words[(2 * i + 1) shr 6] or (1L shl ((2 * i + 1) and 63))
            if (c and 0x0C != 0) flagged += i
        }
        return words to flagged
    }

    private fun randomCase(bits: Int, random: Random): Triple<IntArray, ByteArray, LongArray> {
        val entryCount = if (bits == 0) 1 else minOf(1 shl bits, 300)
        val entryClass = ByteArray(entryCount) { (random.nextInt(4) or (if (random.nextInt(6) == 0) 4 else 0) or
            (if (random.nextInt(8) == 0) 8 else 0)).toByte() }
        val entries = IntArray(SECTION_BLOCKS) { if (bits == 0) 0 else random.nextInt(entryCount) }
        return Triple(entries, entryClass, storage(entries, bits))
    }

    @Test
    fun `native packing matches the reference for every storage width`() {
        val random = Random(42)
        for (bits in listOf(0) + (1..15)) {
            repeat(3) {
                val (entries, entryClass, data) = randomCase(bits, random)
                val out = LongArray(SECTION_WORDS)
                val flagged = ShortArray(SECTION_BLOCKS)
                val count = BaritoneNativeCache.packSection(data, bits, entryClass, out, 0, flagged)
                val (expectedWords, expectedFlagged) = referencePack(entries, entryClass)
                assertContentEquals(expectedWords, out, "words, bits=$bits")
                assertEquals(expectedFlagged, flagged.take(count).map { it.toInt() }, "flagged, bits=$bits")
            }
        }
    }

    @Test
    fun `packing writes at the section's offset in the chunk words`() {
        val (entries, entryClass, data) = randomCase(4, Random(7))
        val chunkWords = LongArray(SECTION_WORDS * 3)
        BaritoneNativeCache.packSection(data, 4, entryClass, chunkWords, 2 * SECTION_WORDS, ShortArray(SECTION_BLOCKS))
        val (expected, _) = referencePack(entries, entryClass)
        assertContentEquals(LongArray(2 * SECTION_WORDS), chunkWords.copyOfRange(0, 2 * SECTION_WORDS))
        assertContentEquals(expected, chunkWords.copyOfRange(2 * SECTION_WORDS, 3 * SECTION_WORDS))
    }

    @Test
    fun `an entry outside the palette is rejected`() {
        val entries = IntArray(SECTION_BLOCKS) { if (it == 100) 9 else 1 }
        val result = BaritoneNativeCache.packSection(
            storage(entries, 4), 4, ByteArray(4) { 3 }, LongArray(SECTION_WORDS), 0, ShortArray(SECTION_BLOCKS)
        )
        assertEquals(-1, result)
    }

    @Test
    fun `truncated storage is rejected`() {
        val result = BaritoneNativeCache.packSection(
            LongArray(10), 4, ByteArray(16) { 3 }, LongArray(SECTION_WORDS), 0, ShortArray(SECTION_BLOCKS)
        )
        assertEquals(-1, result)
    }

    @Test
    fun `native scan finds the filtered entries in order`() {
        val random = Random(11)
        for (bits in 1..15) {
            val entryCount = minOf(1 shl bits, 300)
            val filter = ByteArray(entryCount) { if (random.nextInt(7) == 0) 1 else 0 }
            val entries = IntArray(SECTION_BLOCKS) { random.nextInt(entryCount) }
            val out = ShortArray(SECTION_BLOCKS)
            val count = BaritoneNativeCache.scanSection(storage(entries, bits), bits, SECTION_BLOCKS, filter, out)
            val expected = (0 until SECTION_BLOCKS).filter { filter[entries[it]].toInt() != 0 }
            assertEquals(expected, out.take(count).map { it.toInt() }, "bits=$bits")
        }
    }

    @Test
    fun `scan with an empty filter finds nothing`() {
        val entries = IntArray(SECTION_BLOCKS) { it % 16 }
        assertEquals(0, BaritoneNativeCache.scanSection(storage(entries, 4), 4, SECTION_BLOCKS, ByteArray(16), ShortArray(SECTION_BLOCKS)))
    }

    private companion object {
        const val SECTION_BLOCKS = 4096
        const val SECTION_WORDS = 128
    }
}
