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

package net.ccbluex.liquidbounce.frankenstein.bridge

import kotlin.test.Test
import kotlin.test.assertEquals

class FailureWindowCounterTest {

    @Test
    fun `counts failures within the window`() {
        val counter = FailureWindowCounter(windowMs = 10_000)
        assertEquals(1, counter.record("Killaura - Wurst", now = 0))
        assertEquals(2, counter.record("Killaura - Wurst", now = 4_000))
        assertEquals(3, counter.record("Killaura - Wurst", now = 9_999))
    }

    @Test
    fun `window restarts after it expires`() {
        val counter = FailureWindowCounter(windowMs = 10_000)
        counter.record("NoFall - Meteor", now = 0)
        counter.record("NoFall - Meteor", now = 1_000)
        // Occasional failures spread over time must never add up to a quarantine
        assertEquals(1, counter.record("NoFall - Meteor", now = 10_001))
    }

    @Test
    fun `keys are independent and reset clears one`() {
        val counter = FailureWindowCounter(windowMs = 10_000)
        counter.record("A", now = 0)
        counter.record("A", now = 1)
        assertEquals(1, counter.record("B", now = 2))
        counter.reset("A")
        assertEquals(1, counter.record("A", now = 3))
    }
}
