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

/**
 * One 16×16×16 section as the native elytra store wants it: a 512-byte bitmap, bit
 * `y << 8 | z << 4 | x` set for a solid block (the order sections store their blocks in).
 */
object SectionBits {
    const val BYTES = 512
    private const val BLOCKS = 4096

    /** Returned for a section with no air at all: the caller marks it whole instead of copying bits */
    val FULL_SECTION = ByteArray(BYTES) { -1 }

    /** null when nothing in the section is solid */
    fun pack(solid: (index: Int) -> Boolean): ByteArray? {
        var bits: ByteArray? = null
        var count = 0
        for (index in 0 until BLOCKS) {
            if (!solid(index)) continue
            val out = bits ?: ByteArray(BYTES).also { bits = it }
            out[index shr 3] = (out[index shr 3].toInt() or (1 shl (index and 7))).toByte()
            count++
        }
        return if (count == BLOCKS) FULL_SECTION else bits
    }
}
