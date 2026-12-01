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

import it.unimi.dsi.fastutil.longs.LongOpenHashSet

/**
 * Where blocks changed since the last [take], as 8-block tiles: a filled section is eight entries, not 4096.
 * Past [MAX_TILES] it only remembers that blocks changed everywhere.
 */
internal class ChangedTiles {

    /** [everywhere]: more tiles changed than are kept, so any zone may be affected */
    class Changes(val tiles: LongArray, val everywhere: Boolean)

    private val tiles = LongOpenHashSet()
    private var everywhere = false

    @Synchronized
    fun add(x: Int, y: Int, z: Int) {
        if (everywhere) return
        tiles.add(pack(x shr SHIFT, y shr SHIFT, z shr SHIFT))
        everywhere = tiles.size > MAX_TILES
    }

    /** The changes since the last call (and forgets them), or null when nothing changed */
    @Synchronized
    fun take(): Changes? {
        if (tiles.isEmpty()) return null
        return Changes(tiles.toLongArray(), everywhere).also { clear() }
    }

    @Synchronized
    fun clear() {
        tiles.clear()
        everywhere = false
    }

    companion object {
        const val MAX_TILES = 512
        const val SHIFT = 3
        private const val BITS = 21
        private const val MASK = (1L shl BITS) - 1

        private fun pack(x: Int, y: Int, z: Int): Long =
            (x.toLong() and MASK) or ((y.toLong() and MASK) shl BITS) or ((z.toLong() and MASK) shl (2 * BITS))

        /** The tile coordinate on [axis] (0 x, 1 y, 2 z), sign restored */
        fun unpack(tile: Long, axis: Int): Int = ((tile shr (axis * BITS)) shl (Long.SIZE_BITS - BITS) shr (Long.SIZE_BITS - BITS)).toInt()
    }
}

/**
 * The blocks a scan around ([x], [z]) covered, widened by a tile. A change outside it cannot touch a zone
 * the scan found, so far-away activity (a farm, flowing water, other players building) is not collected.
 * Zones found along a route outside the circle are not covered: they wait for the next scan.
 */
internal class ScanVolume(private val x: Int, private val z: Int, radius: Int, minY: Int, maxY: Int) {
    private val reach = radius + MARGIN
    private val bottom = minY - MARGIN
    private val top = maxY + MARGIN

    fun covers(bx: Int, by: Int, bz: Int): Boolean =
        bx - x in -reach..reach && bz - z in -reach..reach && by in bottom..top

    private companion object {
        const val MARGIN = 1 shl ChangedTiles.SHIFT
    }
}

/**
 * Keeps found zones from going stale. A drop zone marks air columns beside a floor; a block placed in one
 * (a bridge, a filled pit) makes it floor, and the zone would then sit on walkable ground until the next scan.
 */
internal object ZoneFreshness {

    private const val AUTO_INTERVAL_MS = 30_000L
    /** A scan this recent is trusted even when a task starts */
    private const val TASK_INTERVAL_MS = 3_000L
    /** Blocks changing at drop zones (mining, bridging, a busy server) ask for a scan no more often than this */
    private const val CHANGE_INTERVAL_MS = 10_000L
    /** A change this close beside a drop zone can be its lip */
    private const val BESIDE = 1
    /** A change this far below a drop zone can be the ground that made it a drop */
    private const val BELOW = 4

    /**
     * [zones] without the drop zones that [changes] touched. Other kinds stay until the next scan: they err
     * on the safe side, and lava changes blocks all the time as it flows.
     */
    fun fresh(zones: List<FoundZone>, changes: ChangedTiles.Changes): List<FoundZone> =
        zones.filter { it.kind != HazardKind.DROP || !(changes.everywhere || changes.tiles.any { tile -> touches(it.zone, tile) }) }

    private fun touches(zone: Zone, tile: Long): Boolean =
        overlaps(ChangedTiles.unpack(tile, 0), zone.minX - BESIDE, zone.maxX + BESIDE) &&
            overlaps(ChangedTiles.unpack(tile, 1), zone.minY - BELOW, zone.maxY + BESIDE) &&
            overlaps(ChangedTiles.unpack(tile, 2), zone.minZ - BESIDE, zone.maxZ + BESIDE)

    /** Whether the blocks of tile coordinate [tile] reach into [min]..[max] */
    private fun overlaps(tile: Int, min: Int, max: Int): Boolean {
        val first = tile shl ChangedTiles.SHIFT
        return first <= max && first + (1 shl ChangedTiles.SHIFT) - 1 >= min
    }

    /** Whether [changes] touch a drop zone of [zones] */
    fun stale(zones: List<FoundZone>, changes: ChangedTiles.Changes): Boolean = fresh(zones, changes).size != zones.size

    /** [evaluation] with [zones] only; the rating and the breakdown count what is left */
    fun without(evaluation: Evaluation, zones: List<FoundZone>): Evaluation =
        ZoneEvaluator.rated(zones, evaluation.hazardPoints)

    /**
     * Whether an automatic scan should start: the player [moved] on, the last one is old, a task has just
     * started ([taskStarted]) and the last one is not brand new, or blocks changed at drop zones
     * ([zonesChanged]) and the last one is some time ago.
     */
    fun rescanDue(moved: Boolean, sinceScanMs: Long, taskStarted: Boolean, zonesChanged: Boolean): Boolean =
        moved || sinceScanMs > AUTO_INTERVAL_MS ||
            (taskStarted && sinceScanMs > TASK_INTERVAL_MS) || (zonesChanged && sinceScanMs > CHANGE_INTERVAL_MS)
}
