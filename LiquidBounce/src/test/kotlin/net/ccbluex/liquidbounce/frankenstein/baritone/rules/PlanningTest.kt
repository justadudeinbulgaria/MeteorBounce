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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PlanningTest {

    @Test
    fun `fast planning only watches players and uses Baritone's own budget`() {
        val p = Planning.params(1)
        assertEquals(2, p.rebuildsPerSecond)
        assertEquals(false, p.includeMobs)
        assertEquals(2, p.hazardDetailRadius)
        assertEquals(48, p.evaluationRadius)
        assertEquals(1.0, p.searchTimeFactor)
        assertEquals(false, p.replanPlayers)
        assertEquals(8, p.noFallHeight)
    }

    @Test
    fun `balanced planning is the default middle`() {
        val p = Planning.params(3)
        assertEquals(4, p.rebuildsPerSecond)
        assertEquals(true, p.includeMobs)
        assertEquals(4, p.hazardDetailRadius)
        assertEquals(96, p.evaluationRadius)
        assertEquals(2.0, p.searchTimeFactor)
        assertEquals(true, p.replanPlayers)
        assertEquals(false, p.replanMobs)
        assertEquals(20, p.noFallHeight)
    }

    @Test
    fun `thorough planning does everything`() {
        val p = Planning.params(5)
        assertEquals(10, p.rebuildsPerSecond)
        assertEquals(8, p.hazardDetailRadius)
        assertEquals(true, p.weightDropDepth)
        assertEquals(160, p.evaluationRadius)
        assertEquals(true, p.evaluateRoute)
        assertEquals(4.0, p.searchTimeFactor)
        assertEquals(true, p.exactHeuristic)
        assertEquals(true, p.replanMobs)
        assertEquals(40, p.noFallHeight)
    }

    @Test
    fun `levels 2 and 4 sit between their neighbours`() {
        for ((low, mid, high) in listOf(Triple(1, 2, 3), Triple(3, 4, 5))) {
            val a = Planning.params(low)
            val b = Planning.params(mid)
            val c = Planning.params(high)
            for (field in listOf<(PlanningParams) -> Double>(
                { it.rebuildsPerSecond.toDouble() }, { it.hazardDetailRadius.toDouble() },
                { it.evaluationRadius.toDouble() }, { it.searchTimeFactor }, { it.evaluationSliceMicros.toDouble() },
                { it.noFallHeight.toDouble() },
            )) {
                assertTrue(field(a) < field(b) && field(b) < field(c), "level $mid between $low and $high")
            }
        }
    }

    @Test
    fun `out of range levels are clamped`() {
        assertEquals(Planning.params(1), Planning.params(0))
        assertEquals(Planning.params(5), Planning.params(9))
    }
}
