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

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout

/**
 * One chunk packed for the native elytra store in private memory, published whole by [ElytraNative.insertChunk]
 * so a running search never reads it half written. Layout: 24 two-byte "entirely solid" markers, then 24 section
 * bitmaps. Starts all air; one buffer is reused by one thread.
 */
internal class ChunkBuffer {

    val memory: MemorySegment = Arena.ofAuto().allocate(ElytraNative.CHUNK_BYTES)

    fun clear() {
        memory.fill(0)
    }

    /** Section [index] from [bits] as [SectionBits.pack] gives them: [SectionBits.FULL_SECTION] sets the marker */
    fun putSection(index: Int, bits: ByteArray) {
        if (bits === SectionBits.FULL_SECTION) {
            memory.set(ValueLayout.JAVA_BYTE, index * 2L, -1)
            memory.set(ValueLayout.JAVA_BYTE, index * 2L + 1, -1)
        } else {
            MemorySegment.copy(MemorySegment.ofArray(bits), 0, memory, HEADER_BYTES + index * SectionBits.BYTES.toLong(), SectionBits.BYTES.toLong())
        }
    }

    private companion object {
        const val HEADER_BYTES = 48L
    }
}
