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

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Zone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneMode
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class ZoneRecordsTest {

    private val nether = "minecraft:the_nether"

    @Test
    fun `a box zone becomes one record with its factor`() {
        val zone = Zone.box("a", "A", nether, 10, 40, -5, 20, 60, 5, ZoneMode.AVOID, 20.0)
        assertContentEquals(doubleArrayOf(0.0, 10.0, 40.0, -5.0, 20.0, 60.0, 5.0, 0.0, 20.0), ZoneRecords.of(listOf(zone), nether, 0))
    }

    @Test
    fun `a forbidden zone gets factor 1e6`() {
        val zone = Zone.sphere("s", "S", nether, 0, 64, 0, 8, ZoneMode.FORBID)
        val record = ZoneRecords.of(listOf(zone), nether, 0)
        assertEquals(1.0, record[0])
        assertEquals(8.0, record[7])
        assertEquals(1e6, record[8])
    }

    @Test
    fun `zones of other dimensions and switched-off zones are left out`() {
        val elsewhere = Zone.box("o", "O", "minecraft:overworld", 0, 0, 0, 1, 1, 1, ZoneMode.FORBID)
        val off = Zone.box("f", "F", nether, 0, 0, 0, 1, 1, 1, ZoneMode.FORBID).copy(enabled = false)
        assertEquals(0, ZoneRecords.of(listOf(elsewhere, off), nether, 0).size)
    }

    @Test
    fun `y is counted from the dimension's lowest block`() {
        val zone = Zone.box("a", "A", "minecraft:overworld", 0, -10, 0, 1, 70, 1, ZoneMode.AVOID, 4.0)
        val record = ZoneRecords.of(listOf(zone), "minecraft:overworld", -64)
        assertEquals(54.0, record[2])
        assertEquals(134.0, record[5])
    }
}
