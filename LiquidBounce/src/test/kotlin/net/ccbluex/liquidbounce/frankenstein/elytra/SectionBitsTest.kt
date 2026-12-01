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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class SectionBitsTest {

    @Test
    fun `an all-air section packs to null`() {
        assertNull(SectionBits.pack { false })
    }

    @Test
    fun `bit order is y, z, x`() {
        val index = 5 shl 8 or (7 shl 4) or 3
        val bits = SectionBits.pack { it == index }!!
        assertEquals(512, bits.size)
        bits.forEachIndexed { i, b -> assertEquals(if (i == index shr 3) 1 shl 3 else 0, b.toInt() and 0xFF, "byte $i") }
    }

    @Test
    fun `a full section packs to the shared full marker`() {
        assertSame(SectionBits.FULL_SECTION, SectionBits.pack { true })
    }
}
