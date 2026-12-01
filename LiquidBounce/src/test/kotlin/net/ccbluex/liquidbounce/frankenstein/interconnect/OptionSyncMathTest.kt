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

package net.ccbluex.liquidbounce.frankenstein.interconnect

import kotlin.test.Test
import kotlin.test.assertEquals

class OptionSyncMathTest {

    @Test
    fun `half-angle FOV doubles into a full cone`() {
        // LiquidBounce's 180 means "everything"; in Wurst that is 360
        assertEquals(360.0, OptionSyncMath.convertFov(180.0, sourceMax = 180.0, targetMax = 360.0))
        assertEquals(180.0, OptionSyncMath.convertFov(90.0, sourceMax = 180.0, targetMax = 360.0))
    }

    @Test
    fun `full cone FOV halves into a half-angle`() {
        assertEquals(90.0, OptionSyncMath.convertFov(180.0, sourceMax = 360.0, targetMax = 180.0))
    }

    @Test
    fun `same convention is copied unchanged`() {
        assertEquals(120.0, OptionSyncMath.convertFov(120.0, sourceMax = 180.0, targetMax = 180.0))
        assertEquals(270.0, OptionSyncMath.convertFov(270.0, sourceMax = 360.0, targetMax = 360.0))
    }
}
