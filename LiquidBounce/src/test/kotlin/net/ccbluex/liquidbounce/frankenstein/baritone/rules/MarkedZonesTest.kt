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

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkedZonesTest {

    private fun zone(name: String, x: Int) = Zone.sphere(name, name, "minecraft:overworld", x, 64, 0, 24, ZoneMode.AVOID, 20.0)

    @Test
    fun `a marked zone lasts a while, one per source, never saved`() {
        val marked = MarkedZones(ttlMs = 120_000)
        marked.mark("Steve", zone("a", 0), 0)
        marked.mark("Steve", zone("b", 50), 10_000)
        marked.mark("Alex", zone("c", 90), 20_000)
        assertEquals(listOf("b", "c"), marked.active(30_000).map { it.name })
        assertEquals(listOf("c"), marked.active(131_000).map { it.name })
        assertTrue(marked.active(200_000).isEmpty())
    }

    @Test
    fun `stuck time counts only while Baritone walks somewhere`() {
        assertTrue(Progress.counts(BaritoneProcess.GOTO, paused = false))
        assertFalse(Progress.counts(BaritoneProcess.GOTO, paused = true))
        assertFalse(Progress.counts(BaritoneProcess.FOLLOW, paused = false))
        assertFalse(Progress.counts(BaritoneProcess.FARM, paused = false))
        assertFalse(Progress.counts(BaritoneProcess.IDLE, paused = false))
    }
}
