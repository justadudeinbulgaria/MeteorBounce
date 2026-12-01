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

package net.ccbluex.liquidbounce.frankenstein.modules

import kotlin.test.Test
import kotlin.test.assertEquals

class AntiSpamNormalizationTest {

    @Test
    fun `color codes, timestamps and repeat counters do not make messages different`() {
        val plain = normalizeChatMessage("Vote for us at example.org!", stripColors = true, stripTimestamps = true)
        assertEquals(plain, normalizeChatMessage("§6Vote §ffor us at example.org!", true, true))
        assertEquals(plain, normalizeChatMessage("[12:04] Vote for us at example.org!", true, true))
        assertEquals(plain, normalizeChatMessage("[12:04:59] Vote for us at example.org! [x3]", true, true))
        assertEquals(plain, normalizeChatMessage("  Vote for us at example.org! [7]  ", true, true))
    }

    @Test
    fun `stripping can be turned off`() {
        assertEquals("§6Hi", normalizeChatMessage("§6Hi", stripColors = false, stripTimestamps = true))
        assertEquals("[12:04] Hi", normalizeChatMessage("[12:04] Hi", stripColors = true, stripTimestamps = false))
    }
}
