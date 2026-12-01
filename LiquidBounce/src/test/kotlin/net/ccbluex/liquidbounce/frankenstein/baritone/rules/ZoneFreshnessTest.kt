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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ZoneFreshnessTest {

    private fun found(kind: HazardKind, minX: Int, y: Int, minZ: Int, maxX: Int, maxZ: Int): FoundZone {
        val key = "$kind@$minX,$y,$minZ"
        return FoundZone(kind, Zone.box("eval-$key", kind.label, "minecraft:overworld", minX, y, minZ, maxX, y + 1, maxZ,
            ZoneMode.AVOID, Severity.LOW.cost, ZoneSource.EVALUATED, Severity.LOW), "test", key)
    }

    private fun changes(vararg blocks: Triple<Int, Int, Int>) =
        ChangedTiles().apply { for ((x, y, z) in blocks) add(x, y, z) }.take()!!

    @Test
    fun `a drop zone is dropped when a block changes in or right beside it`() {
        // The edge of a runway along x at z 20; another one far away
        val near = found(HazardKind.DROP, 0, 63, 20, 30, 20)
        val far = found(HazardKind.DROP, 100, 63, 20, 130, 20)
        // A floor block is placed in the edge column
        assertEquals(listOf(far), ZoneFreshness.fresh(listOf(near, far), changes(Triple(12, 63, 20))))
        // The lip beside it is broken (the tile next door, one block from the box)
        assertEquals(listOf(far), ZoneFreshness.fresh(listOf(near, far), changes(Triple(31, 63, 20))))
        // The pit under it is filled in
        assertEquals(listOf(far), ZoneFreshness.fresh(listOf(near, far), changes(Triple(12, 60, 20))))
    }

    @Test
    fun `changes elsewhere, and zones of other kinds, are left alone`() {
        val drop = found(HazardKind.DROP, 0, 63, 20, 30, 20)
        val lava = found(HazardKind.LAVA, 0, 63, 20, 30, 20)
        val zones = listOf(drop, lava)
        assertEquals(zones, ZoneFreshness.fresh(zones, changes(Triple(12, 63, 40), Triple(12, 100, 20), Triple(60, 63, 20))))
        // Lava flows and changes blocks all the time: its zones wait for the next scan
        assertEquals(listOf(lava), ZoneFreshness.fresh(zones, changes(Triple(12, 63, 20))))
    }

    @Test
    fun `changed blocks are kept as tiles, taken once, and too many of them count as everywhere`() {
        val tiles = ChangedTiles()
        assertNull(tiles.take())
        // A filled section is a handful of tiles, not 4096 entries
        for (x in 0..15) for (y in 64..79) for (z in 0..15) tiles.add(x, y, z)
        val taken = tiles.take()!!
        assertEquals(8, taken.tiles.size)
        assertFalse(taken.everywhere)
        assertNull(tiles.take())

        for (i in 0..ChangedTiles.MAX_TILES) tiles.add(i * 8, 64, 0)
        val flood = tiles.take()!!
        assertTrue(flood.everywhere)
        val drop = found(HazardKind.DROP, 0, 63, 5_000, 30, 5_000)
        assertEquals(emptyList(), ZoneFreshness.fresh(listOf(drop), flood))

        tiles.add(0, 64, 0)
        tiles.clear()
        assertNull(tiles.take())
    }

    @Test
    fun `negative coordinates land in their own tiles`() {
        val drop = found(HazardKind.DROP, -30, -40, -20, -1, -20)
        assertEquals(emptyList(), ZoneFreshness.fresh(listOf(drop), changes(Triple(-12, -40, -20))))
        assertEquals(listOf(drop), ZoneFreshness.fresh(listOf(drop), changes(Triple(12, 40, 20))))
        assertEquals(listOf(drop), ZoneFreshness.fresh(listOf(drop), changes(Triple(-12, -40, -40))))
    }

    private fun due(sinceScanMs: Long, moved: Boolean = false, taskStarted: Boolean = false, zonesChanged: Boolean = false) =
        ZoneFreshness.rescanDue(moved, sinceScanMs, taskStarted, zonesChanged)

    @Test
    fun `a scan is due after moving or 30 s, 3 s after the last when a task starts, 10 s when zones changed`() {
        assertTrue(due(100, moved = true))
        assertTrue(due(30_001))
        assertFalse(due(29_000))
        assertTrue(due(3_001, taskStarted = true))
        assertFalse(due(2_000, taskStarted = true))
        // Blocks that keep changing at drop zones (mining, bridging) do not make it scan back to back
        assertFalse(due(3_001, zonesChanged = true))
        assertFalse(due(9_000, zonesChanged = true))
        assertTrue(due(10_001, zonesChanged = true))
        assertTrue(due(3_001, taskStarted = true, zonesChanged = true))
    }

    @Test
    fun `only changes in the scanned volume, a tile around it included, are collected`() {
        val volume = ScanVolume(100, -200, radius = 96, minY = 24, maxY = 104)
        assertTrue(volume.covers(100, 64, -200))
        assertTrue(volume.covers(100 + 104, 64, -200 - 104))
        assertFalse(volume.covers(100 + 105, 64, -200))
        assertFalse(volume.covers(100, 64, -200 - 105))
        assertTrue(volume.covers(100, 16, -200) && volume.covers(100, 112, -200))
        assertFalse(volume.covers(100, 15, -200) || volume.covers(100, 113, -200))
        // A busy farm far away never reaches the cap that would count as "everywhere"
        val tiles = ChangedTiles()
        for (i in 0..2 * ChangedTiles.MAX_TILES) {
            if (volume.covers(1_000 + i * 8, 64, 0)) tiles.add(1_000 + i * 8, 64, 0)
        }
        assertNull(tiles.take())
    }

    @Test
    fun `dropping zones recounts the rating and the breakdown, and stale tells without dropping`() {
        val near = found(HazardKind.DROP, 0, 63, 20, 30, 20)
        val far = found(HazardKind.DROP, 100, 63, 20, 130, 20)
        val lava = found(HazardKind.LAVA, 0, 63, 20, 30, 20)
        val points = listOf(HazardPoint("minecraft:lava", 1, 63, 20))
        val before = ZoneEvaluator.rated(listOf(near, far, lava), points)
        assertEquals(94, before.rating)
        assertEquals(mapOf(HazardKind.DROP to 2, HazardKind.LAVA to 1), before.breakdown)

        val change = changes(Triple(12, 63, 20))
        assertTrue(ZoneFreshness.stale(before.zones, change))
        assertFalse(ZoneFreshness.stale(before.zones, changes(Triple(12, 63, 60))))
        val after = ZoneFreshness.without(before, ZoneFreshness.fresh(before.zones, change))
        assertEquals(listOf(far, lava), after.zones)
        assertEquals(96, after.rating)
        assertEquals(mapOf(HazardKind.DROP to 1, HazardKind.LAVA to 1), after.breakdown)
        assertEquals(points, after.hazardPoints)
    }
}
