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

class ZoneEvaluatorTest {

    private val overworld = "minecraft:overworld"

    /** Solid ground up to y=63, wider than the scanned square (so its edges are no drops), air above */
    private class World(val floor: Boolean = true) : BlockView {
        val blocks = HashMap<Triple<Int, Int, Int>, String>()
        operator fun set(x: Int, y: Int, z: Int, id: String) {
            blocks[Triple(x, y, z)] = id
        }
        override fun block(x: Int, y: Int, z: Int): String =
            blocks[Triple(x, y, z)] ?: if (floor && y in 0..63 && x in -40..40 && z in -40..40) "minecraft:stone" else "minecraft:air"
    }

    private fun evaluate(world: World, dimension: String = overworld, maxFall: Int = 3, dismissed: Set<String> = emptySet()) =
        ZoneEvaluator.evaluate(world, 0, 0, 20, 0, 80, dimension, maxFall, dismissed, yAround = 64)

    @Test
    fun `a lava lake becomes one high-severity zone covering it with a margin`() {
        val world = World()
        for (x in 0 until 8) for (z in 0 until 5) world[x, 63, z] = "minecraft:lava"
        val lava = evaluate(world).zones.filter { it.kind == HazardKind.LAVA }
        assertEquals(1, lava.size)
        val zone = lava.single().zone
        assertEquals(Severity.HIGH, zone.severity)
        assertTrue(zone.minX <= -2 && zone.maxX >= 9 && zone.minZ <= -2 && zone.maxZ >= 6, "$zone")
    }

    @Test
    fun `a little lava far from walkable ground is low`() {
        val world = World(floor = false)
        for (x in 0 until 3) world[x, 20, 0] = "minecraft:lava"
        world[0, 19, 0] = "minecraft:stone"
        assertEquals(Severity.LOW, evaluate(world).zones.single { it.kind == HazardKind.LAVA }.zone.severity)
    }

    @Test
    fun `a tripwire next to a dispenser is a high trap`() {
        val world = World()
        world[5, 64, 5] = "minecraft:tripwire"
        world[6, 64, 5] = "minecraft:dispenser"
        assertEquals(Severity.HIGH, evaluate(world).zones.single { it.kind == HazardKind.TRAP }.zone.severity)
    }

    @Test
    fun `beds explode in the Nether but not in the Overworld`() {
        val world = World()
        world[5, 64, 5] = "minecraft:red_bed"
        assertTrue(evaluate(world).zones.none { it.kind == HazardKind.TRAP })
        assertTrue(evaluate(world, dimension = "minecraft:the_nether").zones.any { it.kind == HazardKind.TRAP })
    }

    @Test
    fun `a drop deeper than the allowed fall is marked`() {
        val world = World()
        for (x in 5..8) for (z in -40..40) for (y in 54..63) world[x, y, z] = "minecraft:air"
        assertTrue(evaluate(world, maxFall = 3).zones.any { it.kind == HazardKind.DROP })
        assertTrue(evaluate(world, maxFall = 20).zones.none { it.kind == HazardKind.DROP })
    }

    @Test
    fun `the void in the End is high`() {
        val world = World()
        for (x in 5..8) for (z in -40..40) for (y in 0..63) world[x, y, z] = "minecraft:air"
        val drop = evaluate(world, dimension = "minecraft:the_end").zones.first { it.kind == HazardKind.DROP }
        assertEquals(Severity.HIGH, drop.zone.severity)
    }

    @Test
    fun `a spawner gets a medium sphere of radius 8`() {
        val world = World()
        world[0, 70, 0] = "minecraft:spawner"
        val zone = evaluate(world).zones.single { it.kind == HazardKind.SPAWNER }.zone
        assertEquals(Shape.SPHERE, zone.shape)
        assertEquals(8, zone.radius)
        assertEquals(Severity.MEDIUM, zone.severity)
    }

    @Test
    fun `a dismissed zone is not proposed again`() {
        val world = World()
        world[0, 70, 0] = "minecraft:spawner"
        val key = evaluate(world).zones.single { it.kind == HazardKind.SPAWNER }.key
        assertTrue(evaluate(world, dismissed = setOf(key)).zones.none { it.kind == HazardKind.SPAWNER })
    }

    @Test
    fun `the rating counts hazards by severity`() {
        assertEquals(59, ZoneEvaluator.rating(high = 1, medium = 2, low = 0))
        assertEquals(0, ZoneEvaluator.rating(high = 5, medium = 0, low = 0))
        assertEquals(100, ZoneEvaluator.rating(high = 0, medium = 0, low = 0))
    }

    @Test
    fun `the drop ring around a floating platform leaves the platform itself free`() {
        val world = World(floor = false)
        for (x in -12..12) for (z in -6..6) world[x, 63, z] = "minecraft:stone"
        val evaluation = evaluate(world)
        val drops = evaluation.zones.filter { it.kind == HazardKind.DROP }
        assertTrue(drops.isNotEmpty())
        assertTrue(drops.none { it.zone.contains(0, 64, 0) || it.zone.contains(6, 64, 2) }, drops.joinToString { it.zone.toString() })
        assertTrue(drops.any { it.zone.contains(12, 64, 0) }, "the lip itself is still covered")
        // one hazard for the rating and breakdown, however many boxes it takes
        assertEquals(1, drops.map { it.group }.distinct().size)
        assertEquals(1, evaluation.breakdown[HazardKind.DROP])
        val dismissed = evaluate(world, dismissed = setOf(drops.first().group)).zones
        assertTrue(dismissed.none { it.kind == HazardKind.DROP })
    }

    /** Every block of [world] a player can stand on (as x, z of the feet position) that lies in a zone of [zones] */
    private fun coveredFloor(world: World, zones: List<FoundZone>) = world.blocks.keys
        .filter { (x, y, z) -> world.block(x, y, z) == "minecraft:stone" && world.block(x, y + 1, z) == "minecraft:air" }
        .filter { (x, y, z) -> zones.any { it.zone.contains(x, y + 1, z) } }
        .map { (x, _, z) -> x to z }.toSet()

    private fun drops(world: World, dimension: String = overworld) =
        evaluate(world, dimension).zones.filter { it.kind == HazardKind.DROP }

    @Test
    fun `a drop is marked on its lip, one block wide, and not in the air past it`() {
        val world = World(floor = false)
        for (x in -12..12) for (z in -6..6) world[x, 63, z] = "minecraft:stone"
        val drops = drops(world)
        val covered = coveredFloor(world, drops)
        // The rim, without the corners (nothing lies behind a corner), and nothing further in
        val rim = (-11..11).flatMap { listOf(it to -6, it to 6) } + (-5..5).flatMap { listOf(-12 to it, 12 to it) }
        assertEquals(rim.toSet(), covered, drops.joinToString { it.zone.toString() })
        assertTrue(drops.none { it.zone.contains(13, 64, 0) || it.zone.contains(0, 64, -7) }, "the air past the edge")
        // A straight lip is one box however long, and every box has its own key
        assertEquals(4, drops.size, drops.joinToString { it.zone.toString() })
        assertEquals(4, drops.map { it.key }.distinct().size)
        assertEquals(4, drops.map { it.zone.id }.distinct().size)
    }

    @Test
    fun `a floor one or two columns wide gets no drop zone, a floor three wide keeps its middle free`() {
        for (width in 1..2) {
            val narrow = World(floor = false)
            for (x in -15..15) for (z in 0 until width) narrow[x, 63, z] = "minecraft:stone"
            assertEquals(emptyList(), drops(narrow), "a runway $width wide")
        }
        // An L of two runways three wide: both sides of each arm are lips, the middle line and the corner are free
        val world = World(floor = false)
        for (x in -10..10) for (z in 0..2) world[x, 63, z] = "minecraft:stone"
        for (x in 8..10) for (z in 3..15) world[x, 63, z] = "minecraft:stone"
        val covered = coveredFloor(world, drops(world))
        for (cell in listOf(0 to 0, 0 to 2, 10 to 8, 8 to 8, 7 to 2, 8 to 3)) assertTrue(cell in covered, "lip $cell")
        for (x in -9..9) assertTrue((x to 1) !in covered, "middle $x,1")
        for (z in 1..14) assertTrue((9 to z) !in covered, "middle 9,$z")
    }

    @Test
    fun `both sides of a trench are one box each along it`() {
        val world = World()
        for (x in 5..6) for (z in -40..40) for (y in 54..63) world[x, y, z] = "minecraft:air"
        val trench = drops(world)
        assertEquals(2, trench.size, trench.joinToString { it.zone.toString() })
        assertEquals(setOf(4, 7), trench.map { it.zone.minX }.toSet())
        assertTrue(trench.all { it.zone.minX == it.zone.maxX && it.zone.maxZ - it.zone.minZ >= 40 })
    }

    @Test
    fun `drop lips at different heights are boxed apart, so a ledge between them stays free`() {
        val world = World(floor = false)
        // An upper floor at y 70 and, at the foot of its wall, a lower floor at y 63 that ends in the void
        for (x in -10..0) for (z in -3..3) for (y in 60..70) world[x, y, z] = "minecraft:stone"
        for (x in 1..6) for (z in -3..3) world[x, 63, z] = "minecraft:stone"
        val drops = evaluate(world, maxFall = 3).zones.filter { it.kind == HazardKind.DROP }
        assertTrue(drops.any { it.zone.contains(0, 71, 0) }, "the upper lip")
        assertTrue(drops.any { it.zone.contains(6, 64, 0) }, "the lower lip")
        assertTrue(drops.none { it.zone.contains(-1, 71, 0) }, "the upper floor behind its lip")
        for (x in 1..5) assertTrue(drops.none { it.zone.contains(x, 64, 0) }, "the ledge at $x")
    }

    @Test
    fun `a jagged edge takes at most four boxes per 8x8 tile and is still covered`() {
        // A diagonal staircase edge: every lip column is a run of its own
        val world = World(floor = false)
        for (x in -25..25) for (z in -25..25) if (x + z <= 0) world[x, 63, z] = "minecraft:stone"
        val drops = drops(world)
        for (x in -15..15) assertTrue(drops.any { it.zone.contains(x, 64, -x) }, "lip $x,${-x}")
        val perTile = HashMap<Pair<Int, Int>, Int>()
        for (drop in drops) {
            for (tx in (drop.zone.minX shr 3)..(drop.zone.maxX shr 3)) for (tz in (drop.zone.minZ shr 3)..(drop.zone.maxZ shr 3)) {
                perTile.merge(tx to tz, 1, Int::plus)
            }
        }
        assertTrue(perTile.values.all { it <= 4 }, perTile.toString())
        assertTrue(drops.size <= 20, "${drops.size} boxes for 41 lip columns")
        assertEquals(drops.size, drops.map { it.key }.distinct().size)
        assertEquals(1, drops.map { it.group }.distinct().size)
    }

    private fun field(zones: List<FoundZone>, dimension: String): DangerField {
        val nobody = EntityAvoidance(false, 0, 1.0)
        val rules = RuleSet(zones.map { it.zone }, BlockRules(emptyList(), emptyList(), emptyList()), nobody, nobody, emptyList())
        return DangerField(rules, dimension, emptyList(), { _, _, _, _ -> 1.0 }, Planning.params(Planning.DEFAULT))
    }

    @Test
    fun `a route pays on the lip of a deep drop, and may not use the lip over the End void`() {
        val plateau = World(floor = false)
        for (x in -12..12) for (z in -6..6) for (y in 43..63) plateau[x, y, z] = "minecraft:stone"
        for (x in -20..20) for (z in -20..20) plateau[x, 42, z] = "minecraft:stone"
        val overworldField = field(drops(plateau), overworld)
        assertTrue(overworldField.costFactor(12, 64, 0) > 1.0, "the lip")
        assertEquals(1.0, overworldField.costFactor(11, 64, 0), "one block in")

        val island = World(floor = false)
        for (x in -12..12) for (z in -6..6) island[x, 63, z] = "minecraft:end_stone"
        val end = "minecraft:the_end"
        val endField = field(drops(island, end), end)
        assertEquals(FORBID, endField.costFactor(12, 64, 0))
        assertEquals(FORBID, endField.costFactor(0, 64, -6))
        assertEquals(1.0, endField.costFactor(11, 64, 0))
    }

    /** A trench at x 5..8 from y 63 down to [bottom] (exclusive), all along z */
    private fun trench(world: World, bottom: Int) {
        for (x in 5..8) for (z in -40..40) for (y in bottom..63) world[x, y, z] = "minecraft:air"
    }

    @Test
    fun `a drop that runs below the scan floor is not called the void`() {
        val world = World()
        trench(world, 0)
        val drop = ZoneEvaluator.evaluate(world, 0, 0, 20, 24, 80, overworld, 3, emptySet(), yAround = 64, worldBottom = -64)
            .zones.first { it.kind == HazardKind.DROP }
        assertTrue("void" !in drop.reason && "deeper than" in drop.reason, drop.reason)
        assertEquals(Severity.LOW, drop.zone.severity)
    }

    @Test
    fun `deep drops cost more when Planning weighs drop depth`() {
        val deep = World().also { trench(it, 34) }
        val shallow = World().also { trench(it, 58) }
        fun dropSeverity(world: World, weigh: Boolean) = ZoneEvaluator.evaluate(
            world, 0, 0, 20, 0, 80, overworld, 3, emptySet(), yAround = 64, weightDropDepth = weigh,
        ).zones.first { it.kind == HazardKind.DROP }.zone.severity
        assertEquals(Severity.MEDIUM, dropSeverity(deep, weigh = true))
        assertEquals(Severity.LOW, dropSeverity(deep, weigh = false))
        assertEquals(Severity.LOW, dropSeverity(shallow, weigh = true))
    }

    @Test
    fun `a dismissed hazard stays dismissed when the scan moves and cuts it differently`() {
        val world = World()
        for (x in 10..30) for (z in 0..4) world[x, 63, z] = "minecraft:lava"
        val first = ZoneEvaluator.evaluate(world, 0, 0, 20, 0, 80, overworld, 3, emptySet(), yAround = 64)
        val tiles = first.zones.filter { it.kind == HazardKind.LAVA }.flatMap { it.tiles }.toSet()
        assertTrue(tiles.isNotEmpty())
        // Centred 5 blocks further on, the scan sees a different part of the lake
        val moved = ZoneEvaluator.evaluate(world, 5, 0, 20, 0, 80, overworld, 3, tiles, yAround = 64)
        val lava = moved.zones.filter { it.kind == HazardKind.LAVA }
        assertTrue(lava.all { zone -> zone.zone.minX > 20 }, "only lava the first scan never saw: ${lava.map { it.zone }}")
    }

    @Test
    fun `dismissing in one dimension does not hide the same place in another`() {
        val world = World()
        world[0, 70, 0] = "minecraft:spawner"
        val tiles = evaluate(world).zones.single { it.kind == HazardKind.SPAWNER }.tiles
        assertTrue(evaluate(world, dismissed = tiles).zones.none { it.kind == HazardKind.SPAWNER })
        assertTrue(evaluate(world, dimension = "minecraft:the_nether", dismissed = tiles).zones.any { it.kind == HazardKind.SPAWNER })
    }

    @Test
    fun `the dismissed list keeps the newest entries`() {
        val many = ZoneEvaluator.dismiss((0 until 10).map { "t$it" }.toSet(), listOf("t3", "new"), max = 5)
        assertEquals(listOf("t6", "t7", "t8", "t9", "t3", "new").takeLast(5), many.toList())
    }

    @Test
    fun `scan rings cover the circle once each, nearest first`() {
        val radius = 37
        val seen = ArrayList<Pair<Int, Int>>()
        for (k in 0..radius) ScanRings.ring(k, radius) { dx, dz -> seen += dx to dz }
        val circle = (-radius..radius).flatMap { dx -> (-radius..radius).map { dz -> dx to dz } }
            .filter { (dx, dz) -> dx * dx + dz * dz <= radius * radius }
        assertEquals(circle.toSet(), seen.toSet())
        assertEquals(seen.size, seen.toSet().size)
        val rings = seen.map { (dx, dz) -> maxOf(kotlin.math.abs(dx), kotlin.math.abs(dz)) }
        assertEquals(rings.sorted(), rings)
    }
}
