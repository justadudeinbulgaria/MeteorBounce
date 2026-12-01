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

import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ModuleCostTrackerTest {

    private var now = 0L

    @BeforeTest
    fun setUp() {
        ModuleCostTracker.clock = { now }
        ModuleCostTracker.reset()
    }

    @AfterTest
    fun tearDown() {
        ModuleCostTracker.clock = System::nanoTime
        ModuleCostTracker.reset()
    }

    @Test
    fun `reports milliseconds per second over the window, most expensive first`() {
        repeat(10) { ModuleCostTracker.record("Cheap - Meteor", 100_000) }    // 1 ms total
        repeat(4) { ModuleCostTracker.record("Costly - Wurst", 5_000_000) }   // 20 ms total

        now = 5_000_000_000L // a 5 s window
        val costs = ModuleCostTracker.snapshot()

        assertEquals(listOf("Costly - Wurst", "Cheap - Meteor"), costs.map { it.module })
        assertEquals(4.0, costs[0].msPerSecond, 1e-9)
        assertEquals(0.2, costs[1].msPerSecond, 1e-9)
        assertEquals(10, costs[1].calls)
    }

    @Test
    fun `keeps the last completed window until the next one ends`() {
        ModuleCostTracker.record("Module - Meteor", 1_000_000)
        assertTrue(ModuleCostTracker.snapshot().isEmpty(), "no window completed yet")

        now = 5_000_000_000L
        assertEquals(1, ModuleCostTracker.snapshot().size)

        now = 6_000_000_000L
        assertEquals(1, ModuleCostTracker.snapshot().size, "previous window still reported")
    }
}
