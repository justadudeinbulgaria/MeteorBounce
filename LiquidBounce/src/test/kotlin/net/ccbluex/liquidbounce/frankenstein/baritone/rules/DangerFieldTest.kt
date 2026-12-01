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

class DangerFieldTest {

    private val overworld = "minecraft:overworld"
    private val noHazards = HazardLookup { _, _, _, _ -> 1.0 }

    private fun rules(
        zones: List<Zone> = emptyList(),
        players: EntityAvoidance = EntityAvoidance(true, 10, 8.0),
        mobs: EntityAvoidance = EntityAvoidance(true, 6, 3.0),
        keepAway: List<KeepAway> = emptyList(),
    ) = RuleSet(zones, BlockRules(emptyList(), emptyList(), keepAway), players, mobs, emptyList())

    private fun field(rules: RuleSet, entities: List<EntityPoint> = emptyList(), level: Int = 3, hazards: HazardLookup = noHazards) =
        DangerField(rules, overworld, entities, hazards, Planning.params(level))

    @Test
    fun `many small zones and a very wide one give the same costs as checking every zone`() {
        val small = (0 until 400).map { i ->
            val x = -200 + (i % 20) * 21
            val z = -200 + (i / 20) * 21
            Zone.box("s$i", "S", overworld, x, 60, z, x + i % 11, 66, z + i % 7, ZoneMode.AVOID, 2.0 + i % 5)
        }
        val wide = Zone.box("w", "W", overworld, -1000, 62, -1000, 1000, 63, 1000, ZoneMode.AVOID, 3.0)
        val sphere = Zone.sphere("o", "O", overworld, -37, 64, -91, 9, ZoneMode.AVOID, 30.0)
        val off = Zone.box("off", "Off", overworld, -5, 60, -5, 5, 66, 5, ZoneMode.FORBID).copy(enabled = false)
        val zones = small + wide + sphere + off
        val f = field(rules(zones, players = EntityAvoidance(false, 0, 1.0), mobs = EntityAvoidance(false, 0, 1.0)))
        for (x in -230..230 step 3) for (z in -230..230 step 3) for (y in listOf(59, 62, 64, 67)) {
            val expected = zones.filter { it.enabled && it.contains(x, y, z) }.maxOfOrNull { it.factor } ?: 1.0
            assertEquals(expected, f.costFactor(x, y, z), "$x,$y,$z")
        }
    }

    @Test
    fun `a forbidden zone is forbidden inside and neutral outside`() {
        val f = field(rules(listOf(Zone.box("a", "A", overworld, 0, 0, 0, 10, 10, 10, ZoneMode.FORBID))))
        assertEquals(FORBID, f.costFactor(5, 5, 5))
        assertEquals(1.0, f.costFactor(20, 5, 5))
    }

    @Test
    fun `a forbidden zone the player stands in only costs medium, so the way out can be found`() {
        val zone = Zone.box("a", "A", overworld, 0, 0, 0, 10, 10, 10, ZoneMode.FORBID)
        val inside = DangerField(rules(listOf(zone)), overworld, emptyList(), noHazards, Planning.params(3), self = Triple(5, 5, 5))
        val outside = DangerField(rules(listOf(zone)), overworld, emptyList(), noHazards, Planning.params(3), self = Triple(50, 5, 5))
        assertEquals(Severity.MEDIUM.cost, inside.costFactor(6, 5, 5))
        assertEquals(FORBID, outside.costFactor(6, 5, 5))
    }

    @Test
    fun `overlapping avoid zones count the larger, a forbidden one still forbids`() {
        val a = Zone.box("a", "A", overworld, 0, 0, 0, 10, 10, 10, ZoneMode.AVOID, 4.0)
        val b = Zone.box("b", "B", overworld, 5, 0, 0, 15, 10, 10, ZoneMode.AVOID, 20.0)
        val c = Zone.box("c", "C", overworld, 0, 0, 0, 15, 10, 10, ZoneMode.FORBID)
        assertEquals(20.0, field(rules(listOf(a, b))).costFactor(7, 5, 5))
        assertEquals(FORBID, field(rules(listOf(a, b, c))).costFactor(7, 5, 5))
    }

    @Test
    fun `zones elsewhere or switched off do nothing`() {
        val nether = Zone.box("a", "A", "minecraft:the_nether", 0, 0, 0, 10, 10, 10, ZoneMode.FORBID)
        val off = Zone.box("b", "B", overworld, 0, 0, 0, 10, 10, 10, ZoneMode.FORBID).copy(enabled = false)
        assertEquals(1.0, field(rules(listOf(nether, off))).costFactor(5, 5, 5))
    }

    @Test
    fun `players cost near them but friends never do`() {
        val stranger = EntityPoint(0.5, 64.0, 0.5, player = true, friend = false)
        val friend = EntityPoint(100.5, 64.0, 0.5, player = true, friend = true)
        val f = field(rules(), listOf(stranger, friend))
        assertEquals(8.0, f.costFactor(5, 64, 0))
        assertEquals(1.0, f.costFactor(20, 64, 0))
        assertEquals(1.0, f.costFactor(100, 64, 0))
    }

    @Test
    fun `mobs only count from Balanced planning up`() {
        val zombie = EntityPoint(0.5, 64.0, 0.5, player = false, friend = false)
        assertEquals(1.0, field(rules(), listOf(zombie), level = 1).costFactor(2, 64, 0))
        assertEquals(3.0, field(rules(), listOf(zombie), level = 3).costFactor(2, 64, 0))
    }

    @Test
    fun `keep-away blocks cost within their radius`() {
        val lava = HazardLookup { x, _, _, rules -> if (x <= rules.radius("minecraft:lava")) rules.cost("minecraft:lava") else 1.0 }
        val f = field(rules(keepAway = listOf(KeepAway("minecraft:lava", 3, 6.0))), hazards = lava)
        assertEquals(6.0, f.costFactor(2, 64, 0))
        assertEquals(1.0, f.costFactor(4, 64, 0))
    }

    @Test
    fun `more planning never checks keep-away blocks less far`() {
        val radii = (1..5).map { Planning.params(it).hazardDetailRadius }
        assertEquals(radii.sorted(), radii)
        assertTrue(radii.first() > 0, "level 1 checks keep-away blocks too: $radii")
    }

    @Test
    fun `Off with nobody around is neutral`() {
        assertTrue(field(Profiles.OFF.rules).isNeutral)
        assertTrue(!field(rules(), listOf(EntityPoint(0.0, 0.0, 0.0, true, false))).isNeutral)
    }

    @Test
    fun `a million lookups stay fast`() {
        val zones = (0 until 20).map { Zone.box("z$it", "Z", overworld, it * 50, 0, 0, it * 50 + 10, 100, 10, ZoneMode.AVOID, 4.0) }
        val players = (0 until 10).map { EntityPoint(it * 30.0, 64.0, 200.0, player = true, friend = false) }
        val f = field(rules(zones), players)
        var sink = 0.0
        val start = System.nanoTime()
        for (i in 0 until 1_000_000) sink += f.costFactor(i % 1000, 64, i % 300)
        val ms = (System.nanoTime() - start) / 1_000_000
        assertTrue(ms < 100, "$ms ms (sink $sink)")
    }

    @Test
    fun `overlapping zones count the largest, and nothing short of forbidden gets near impassable`() {
        val a = Zone.box("a", "A", overworld, 0, 0, 0, 10, 10, 10, ZoneMode.AVOID, 20.0)
        val b = Zone.box("b", "B", overworld, 5, 0, 0, 15, 10, 10, ZoneMode.AVOID, 20.0)
        val c = Zone.box("c", "C", overworld, 5, 0, 0, 15, 10, 10, ZoneMode.AVOID, 4.0)
        assertEquals(20.0, field(rules(listOf(a, b, c))).costFactor(7, 5, 5))
        val crowd = (0 until 3).map { EntityPoint(7.5, 5.0, 5.5, player = true, friend = false) }
        val busy = field(rules(listOf(a), players = EntityAvoidance(true, 10, 80.0)), crowd)
        assertEquals(DangerField.MAX_COST, busy.costFactor(7, 5, 5))
        val forbid = Zone.box("f", "F", overworld, 0, 0, 0, 10, 10, 10, ZoneMode.FORBID)
        assertEquals(FORBID, field(rules(listOf(a, forbid))).costFactor(7, 5, 5))
    }

    @Test
    fun `player cost and radius scale with threat level 0 to 3`() {
        val r = rules(players = EntityAvoidance(true, 10, 9.0)) // extra cost = 8.0
        val harmless = field(r, listOf(EntityPoint(0.5, 64.0, 0.5, player = true, friend = false, threatLevel = 0)))
        val armed = field(r, listOf(EntityPoint(0.5, 64.0, 0.5, player = true, friend = false, threatLevel = 3)))
        // Level 0: cost = 1 + 8 * 0.5 = 5.0, radius = 7.5 (at x=8 -> outside -> 1.0)
        assertEquals(5.0, harmless.costFactor(5, 64, 0), 1e-6)
        assertEquals(1.0, harmless.costFactor(8, 64, 0), 1e-6)
        // Level 3: cost = 1 + 8 * 2.5 = 21.0, radius = 15.0 (at x=14 -> inside -> 21.0)
        assertEquals(21.0, armed.costFactor(14, 64, 0), 1e-6)
    }

    @Test
    fun `moving player projects hazard capsule ahead along velocity and clamps teleport spikes`() {
        val sprinter = EntityPoint(0.5, 64.0, 0.5, player = true, friend = false, threatLevel = 1, vx = 0.3, vz = 0.0)
        val f = field(rules(players = EntityAvoidance(true, 4, 8.0)), listOf(sprinter))
        // Current x=0.5 (radius 4 covers up to 4.5), projected 30 ticks * 0.3 = +9.0 -> x1=9.5 (covers x=12)
        assertEquals(8.0, f.costFactor(12, 64, 0), 1e-6)
        assertEquals(1.0, f.costFactor(-6, 64, 0), 1e-6)

        // Teleport velocity spike (vx = 50.0 blocks/tick) clamps projection at 12.0 blocks
        val teleporter = EntityPoint(0.5, 64.0, 0.5, player = true, friend = false, threatLevel = 1, vx = 50.0, vz = 0.0)
        val clamped = field(rules(players = EntityAvoidance(true, 4, 8.0)), listOf(teleporter))
        assertEquals(8.0, clamped.costFactor(15, 64, 0), 1e-6)
        assertEquals(1.0, clamped.costFactor(20, 64, 0), 1e-6)
    }

    @Test
    fun `creepers widen mob avoidance radius by 1_5x`() {
        val creeper = EntityPoint(0.5, 64.0, 0.5, player = false, friend = false, creeper = true)
        val f = field(rules(mobs = EntityAvoidance(true, 6, 3.0)), listOf(creeper), level = 3)
        assertEquals(3.0, f.costFactor(8, 64, 0), 1e-6) // 6 * 1.5 = 9
        assertEquals(1.0, f.costFactor(10, 64, 0), 1e-6)
    }

}
