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
import kotlin.test.assertNull

class HazardIndexTest {

    private val defaults = KeepAwayRules(
        listOf(KeepAway("minecraft:lava", 3, 6.0), KeepAway("minecraft:magma_block", 1, 3.0), KeepAway("minecraft:fire", 2, 3.0)),
        detailRadius = 8,
    )

    @Test
    fun `a block counts within its own radius only`() {
        val index = HazardIndex(listOf(HazardPoint("minecraft:fire", 3, 64, 0)))
        assertEquals(3.0, index.keepAwayCost(1, 64, 0, defaults))
        assertEquals(1.0, index.keepAwayCost(0, 64, 0, defaults))
    }

    @Test
    fun `magma next to you does not hide lava a little further away`() {
        val index = HazardIndex(listOf(HazardPoint("minecraft:magma_block", 1, 64, 0), HazardPoint("minecraft:lava", 3, 64, 0)))
        assertEquals(6.0, index.keepAwayCost(0, 64, 0, defaults))
    }

    @Test
    fun `nothing near costs nothing`() {
        assertEquals(1.0, HazardIndex(listOf(HazardPoint("minecraft:lava", 10, 64, 0))).keepAwayCost(0, 64, 0, defaults))
        assertEquals(1.0, HazardIndex(emptyList()).keepAwayCost(0, 0, 0, defaults))
        assertEquals(1.0, HazardIndex(listOf(HazardPoint("minecraft:cactus", 1, 64, 0))).keepAwayCost(0, 64, 0, defaults))
    }

    @Test
    fun `Planning caps how far a keep-away radius is checked`() {
        val lava = HazardIndex(listOf(HazardPoint("minecraft:lava", 3, 64, 0)))
        val rule = listOf(KeepAway("minecraft:lava", 3, 6.0))
        assertEquals(1.0, lava.keepAwayCost(0, 64, 0, KeepAwayRules(rule, detailRadius = 2)))
        assertEquals(6.0, lava.keepAwayCost(0, 64, 0, KeepAwayRules(rule, detailRadius = 3)))
    }

    @Test
    fun `the scan reports the keep-away blocks it saw`() {
        val view = BlockView { x, y, z -> if (x == 2 && y == 64 && z == 2) "minecraft:magma_block" else "minecraft:air" }
        val evaluation = ZoneEvaluator.evaluate(view, 0, 0, 4, 60, 70, "minecraft:overworld", 3, emptySet(), yAround = 64)
        assertEquals(listOf(HazardPoint("minecraft:magma_block", 2, 64, 2)), evaluation.hazardPoints)
    }
}
