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
import kotlin.test.assertTrue

/**
 * The danger factor is asked for every node Baritone's search expands, so it must stay cheap with a
 * busy field: 20 zones, 12 players and mobs, 300 hazard blocks, Planning 3 and 5.
 */
class DangerFieldCostTest {

    private val overworld = "minecraft:overworld"

    private fun field(level: Int, clustered: Boolean = false): DangerField {
        val zones = (0 until 20).map { i ->
            if (i % 2 == 0) {
                Zone.box("b$i", "b$i", overworld, i * 30, 50, -10, i * 30 + 12, 80, 10, ZoneMode.AVOID, 20.0)
            } else {
                Zone.sphere("s$i", "s$i", overworld, i * 30, 64, 40, 10, ZoneMode.FORBID)
            }
        }
        val rules = Profiles.ANARCHY.rules.copy(zones = zones)
        val entities = (0 until 12).map { i -> EntityPoint(i * 50.0, 64.0, (i % 3) * 20.0, player = i % 2 == 0, friend = false) }
        // Spread over the whole area (worst case) or one lava lake (the usual case)
        val hazards = HazardIndex((0 until 300).map { i ->
            if (clustered) HazardPoint("minecraft:lava", 300 + i % 20, 60, i / 20) else HazardPoint("minecraft:lava", (i * 7) % 600, 60, (i * 13) % 80 - 40)
        })
        return DangerField(rules, overworld, entities, hazards, Planning.params(level))
    }

    private fun nsPerLookup(f: DangerField): Double {
        var sink = 0.0
        repeat(200_000) { i -> sink += f.costFactor(i % 600, 60 + i % 8, i % 80 - 40) } // warm-up
        val n = 2_000_000
        val start = System.nanoTime()
        for (i in 0 until n) sink += f.costFactor(i % 600, 60 + i % 8, (i * 7) % 80 - 40)
        val ns = (System.nanoTime() - start).toDouble() / n
        check(sink > 0)
        return ns
    }

    @Test
    fun `a cost lookup stays well under a microsecond`() {
        for (level in listOf(3, 5)) for (clustered in listOf(false, true)) {
            val ns = nsPerLookup(field(level, clustered))
            val layout = if (clustered) "hazards in one lake" else "hazards everywhere"
            println("DangerField.costFactor at Planning $level, $layout: ${"%.1f".format(java.util.Locale.ROOT, ns)} ns per lookup")
            assertTrue(ns < 1_000.0, "Planning $level: $ns ns per lookup")
        }
    }
}
