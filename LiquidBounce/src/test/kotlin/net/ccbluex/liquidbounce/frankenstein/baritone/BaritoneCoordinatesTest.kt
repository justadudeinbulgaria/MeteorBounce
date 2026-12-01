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

package net.ccbluex.liquidbounce.frankenstein.baritone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BaritoneCoordinatesTest {

    @Test
    fun `absolute coordinates`() {
        assertEquals(100, parseCoordinate("100", base = 7))
        assertEquals(-200, parseCoordinate("-200", base = 7))
    }

    @Test
    fun `relative coordinates`() {
        assertEquals(7, parseCoordinate("~", base = 7))
        assertEquals(17, parseCoordinate("~10", base = 7))
        assertEquals(-3, parseCoordinate("~-10", base = 7))
    }

    @Test
    fun `garbage is rejected`() {
        assertFailsWith<IllegalArgumentException> { parseCoordinate("ten", base = 0) }
        assertFailsWith<IllegalArgumentException> { parseCoordinate("~x", base = 0) }
    }
}
