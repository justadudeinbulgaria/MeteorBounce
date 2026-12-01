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

import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeLibraryLoader
import net.ccbluex.liquidbounce.utils.client.logger
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle

/**
 * Native helpers for Baritone's chunk cache and block scans (native/src/baritone). Arrays are passed
 * straight from the Java heap (critical downcalls), so there is no copying. Callers fall back to
 * Baritone's own Java code when [available] is false or a call returns -1.
 */
object BaritoneNativeCache {

    private const val SECTION_WORDS = 128

    private val packHandle: MethodHandle? = bind(
        "baritone_pack_section",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS, // data
            ValueLayout.JAVA_INT, // dataLen
            ValueLayout.JAVA_INT, // bits
            ValueLayout.ADDRESS, // entryClass
            ValueLayout.JAVA_INT, // entryCount
            ValueLayout.ADDRESS, // out128
            ValueLayout.ADDRESS // outFlagged
        )
    )

    private val scanHandle: MethodHandle? = bind(
        "baritone_scan_section",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS, // data
            ValueLayout.JAVA_INT, // dataLen
            ValueLayout.JAVA_INT, // bits
            ValueLayout.JAVA_INT, // arraySize
            ValueLayout.ADDRESS, // filter
            ValueLayout.JAVA_INT, // filterLen
            ValueLayout.ADDRESS // outIndices
        )
    )

    val available: Boolean
        get() = packHandle != null

    val scanAvailable: Boolean
        get() = scanHandle != null

    private fun bind(symbol: String, descriptor: FunctionDescriptor): MethodHandle? = runCatching {
        if (!NativeLibraryLoader.isLoaded) return null
        val address = NativeLibraryLoader.findSymbol(symbol) ?: return null
        Linker.nativeLinker().downcallHandle(address, descriptor, Linker.Option.critical(true))
    }.onFailure {
        logger.warn("[Baritone] Native {} unavailable: {}", symbol, it.message)
    }.getOrNull()

    /**
     * Packs one section into [out] starting at word [outOffsetWords] (128 words, OR-ed in). See
     * `baritone_pack_section` for the class byte layout. Returns the number of flagged blocks
     * written to [flagged], or -1 when the input is invalid or the native code is missing.
     */
    fun packSection(
        data: LongArray,
        bits: Int,
        entryClass: ByteArray,
        out: LongArray,
        outOffsetWords: Int,
        flagged: ShortArray
    ): Int {
        val handle = packHandle ?: return -1
        if (outOffsetWords < 0 || outOffsetWords + SECTION_WORDS > out.size || flagged.size < 4096) return -1
        val outSegment = MemorySegment.ofArray(out).asSlice(outOffsetWords * 8L, SECTION_WORDS * 8L)
        return handle.invokeExact(
            MemorySegment.ofArray(data), data.size, bits,
            MemorySegment.ofArray(entryClass), entryClass.size,
            outSegment, MemorySegment.ofArray(flagged)
        ) as Int
    }

    /**
     * Writes to [out], ascending, the index of every entry whose palette index is set in [filter].
     * Returns the number of hits, or -1 when the input is invalid or the native code is missing.
     */
    fun scanSection(data: LongArray, bits: Int, arraySize: Int, filter: ByteArray, out: ShortArray): Int {
        val handle = scanHandle ?: return -1
        if (out.size < arraySize || filter.isEmpty()) return -1
        return handle.invokeExact(
            MemorySegment.ofArray(data), data.size, bits, arraySize,
            MemorySegment.ofArray(filter), filter.size, MemorySegment.ofArray(out)
        ) as Int
    }
}
