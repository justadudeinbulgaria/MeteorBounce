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

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue
import it.unimi.dsi.fastutil.longs.LongOpenHashSet

/** Block ids by position (snapshot or live world on the game thread) */
fun interface BlockView {
    fun block(x: Int, y: Int, z: Int): String
}

/**
 * The order a scan visits columns: square rings around the player, nearest first, trimmed to the
 * scan circle. A ring at a time, so a large scan never builds and sorts every column at once.
 */
object ScanRings {
    /** Calls [visit] with the offsets of ring [k] (Chebyshev distance k) that lie within [radius] */
    inline fun ring(k: Int, radius: Int, visit: (dx: Int, dz: Int) -> Unit) {
        val radiusSq = radius * radius
        if (k == 0) {
            visit(0, 0)
            return
        }
        for (d in -k..k) {
            if (d * d + k * k <= radiusSq) {
                visit(d, -k)
                visit(d, k)
            }
        }
        for (d in -k + 1 until k) {
            if (d * d + k * k <= radiusSq) {
                visit(-k, d)
                visit(k, d)
            }
        }
    }
}

enum class HazardKind(val label: String) {
    LAVA("Lava"), DROP("Drop"), HAZARD_BLOCK("Hazard blocks"), SPAWNER("Spawner"), TRAP("Trap")
}

/**
 * A proposed zone; [key] identifies this box, [group] the hazard it belongs to (a large hazard
 * takes several boxes). Ratings count groups; keeping or dismissing acts on the whole group.
 * A drop is boxed along its lip: the floor columns right at the edge, where the floor goes on behind them.
 * [tiles] are the fixed 8-block cells its blocks occupy: dismissing stores those, so a hazard stays
 * dismissed however a later scan, centred elsewhere, cuts it.
 */
data class FoundZone(
    val kind: HazardKind,
    val zone: Zone,
    val reason: String,
    val key: String,
    val group: String = key,
    val tiles: Set<String> = emptySet(),
)

/** A keep-away block the scan saw (lava, fire, magma, …) */
data class HazardPoint(val block: String, val x: Int, val y: Int, val z: Int)

data class Evaluation(
    val zones: List<FoundZone>,
    val rating: Int,
    val breakdown: Map<HazardKind, Int>,
    /** Keep-away blocks found, for the danger field's distance checks */
    val hazardPoints: List<HazardPoint> = emptyList(),
)

/** [beyondScan]: a drop that runs below the scan floor (at least [depth] deep, but not the void) */
private class Point(val x: Int, val y: Int, val z: Int, val depth: Int = 0, val beyondScan: Boolean = false)

private const val AIR = "minecraft:air"
private const val LAVA = "minecraft:lava"
private const val TRIPWIRE = "minecraft:tripwire"
private val AIRS = setOf(AIR, "minecraft:cave_air", "minecraft:void_air")
private val NOT_SOLID = AIRS + setOf(LAVA, "minecraft:water", TRIPWIRE)

/**
 * Finds the lips of deep drops: the floor columns a player stands on right at the edge. Routes are charged
 * where the player stands, so the keep-away strip lies on the lip and not in the air past it. A lip counts
 * only where the floor goes on behind it: a floor one or two columns wide has no strip (it would lie on the
 * only way there is), and a floor three wide keeps its middle free.
 */
private class Lips(private val maxFall: Int, private val worldBottom: Int?) {
    /** The lowest block the scan reads */
    var minY = 0

    fun walkable(view: BlockView, x: Int, y: Int, z: Int) =
        view.block(x, y, z) !in NOT_SOLID && view.block(x, y + 1, z) in AIRS && view.block(x, y + 2, z) in AIRS

    /** Adds the lip above the floor block ([x], [y], [z]) to [into], at feet height, once per drop beside it */
    fun find(view: BlockView, x: Int, y: Int, z: Int, into: MutableList<Point>) {
        for ((dx, dz) in SIDES) {
            val lip = lip(view, x, y, z, x + dx, z + dz) ?: continue
            if (goesOn(view, x - dx, y, z - dz)) into += lip
        }
    }

    /** The lip at ([x], [y] + 1, [z]) with the depth of the drop in column ([nx], [nz]), or null without one */
    private fun lip(view: BlockView, x: Int, y: Int, z: Int, nx: Int, nz: Int): Point? {
        if (!dropsOff(view, nx, y, nz)) return null
        var ground = maxOf(minY, y - maxFall) - 1
        while (ground >= minY && view.block(nx, ground, nz) in AIRS) ground--
        return when {
            ground >= minY -> Point(x, y + 1, z, y - ground)
            worldBottom == null || worldBottom >= minY -> Point(x, y + 1, z, Int.MAX_VALUE)
            else -> Point(x, y + 1, z, y - minY + 1, beyondScan = true)
        }
    }

    /** Whether stepping from a floor block at [y] into column ([nx], [nz]) falls further than [maxFall] */
    private fun dropsOff(view: BlockView, nx: Int, y: Int, nz: Int): Boolean {
        if (view.block(nx, y + 1, nz) !in AIRS || view.block(nx, y, nz) !in AIRS) return false
        val lowest = maxOf(minY, y - maxFall)
        for (ground in y - 1 downTo lowest) {
            if (view.block(nx, ground, nz) !in AIRS) return false
        }
        // Air down to the scan floor counts only when that is the void
        return lowest == y - maxFall || worldBottom == null || worldBottom >= minY
    }

    /** The floor goes on in column ([bx], [bz]), within a block of [y], and that column is not a lip itself */
    private fun goesOn(view: BlockView, bx: Int, y: Int, bz: Int): Boolean = (y - 1..y + 1).any { by ->
        walkable(view, bx, by, bz) && SIDES.none { (sx, sz) -> dropsOff(view, bx + sx, by, bz + sz) }
    }

    private companion object {
        val SIDES = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)
    }
}


/** Groups points by touching 4-block cells */
private object Clustering {

    /** Points grouped into 4-block cells; cells that touch (26 neighbours) form one cluster */
    fun clusters(points: List<Point>): List<List<Point>> {
        if (points.isEmpty()) return emptyList()
        val byCell = Long2ObjectOpenHashMap<ArrayList<Point>>()
        for (p in points) byCell.computeIfAbsent(key(p.x shr 2, p.y shr 2, p.z shr 2)) { ArrayList() }.add(p)
        val seen = LongOpenHashSet()
        val result = ArrayList<List<Point>>()
        val starts = byCell.keys.toLongArray()
        for (start in starts) {
            if (seen.add(start)) result += floodCluster(start, byCell, seen)
        }
        return result
    }

    /** Breadth-first walk over touching cells from [start], marking them in [seen] */
    private fun floodCluster(start: Long, byCell: Long2ObjectOpenHashMap<ArrayList<Point>>, seen: LongOpenHashSet): List<Point> {
        val members = ArrayList<Point>()
        val queue = LongArrayFIFOQueue()
        queue.enqueue(start)
        while (!queue.isEmpty) {
            val cell = queue.dequeueLong()
            val cellPoints = byCell.get(cell)
            members += cellPoints
            enqueueNeighbours(cellPoints[0], byCell, seen, queue)
        }
        return members
    }

    /** Queues the unseen occupied cells around the cell of [p] */
    private fun enqueueNeighbours(p: Point, byCell: Long2ObjectOpenHashMap<ArrayList<Point>>, seen: LongOpenHashSet, queue: LongArrayFIFOQueue) {
        val cx = p.x shr 2
        val cy = p.y shr 2
        val cz = p.z shr 2
        for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) {
            val next = key(cx + dx, cy + dy, cz + dz)
            if (byCell.containsKey(next) && seen.add(next)) queue.enqueue(next)
        }
    }

    private fun key(x: Int, y: Int, z: Int): Long =
        (x.toLong() and 0x1FFFFF) or ((y.toLong() and 0xFFFFF) shl 21) or ((z.toLong() and 0x1FFFFF) shl 41)
}

/**
 * Collects hazards column by column (so the runtime can spread a scan over ticks) and turns them
 * into zones: lava lakes, deep drops and the void, hazard blocks, spawners and traps.
 */
@Suppress("LongParameterList")
class ZoneScan(
    private val dimension: String,
    private val maxFall: Int,
    /** Drop edges are looked for within [yWindow] of this height (where the player walks) */
    private val yAround: Int,
    private val yWindow: Int = 16,
    /** Drops deep enough to kill cost more (Planning 4 and 5) */
    private val weightDropDepth: Boolean = false,
    /** The world's lowest block; null when the scan reaches it (a drop past the scan is then the void) */
    private val worldBottom: Int? = null,
) {
    private val lava = ArrayList<Point>()
    private val hazards = ArrayList<Point>()
    private val spawners = ArrayList<Point>()
    private val traps = ArrayList<Point>()
    private val triggers = ArrayList<Point>()
    private val edges = ArrayList<Point>()
    private val hazardPoints = ArrayList<HazardPoint>()
    private val lips = Lips(maxFall, worldBottom)

    private val nether get() = dimension == "minecraft:the_nether"
    private val end get() = dimension == "minecraft:the_end"

    fun scanColumn(view: BlockView, x: Int, z: Int, minY: Int, maxY: Int) {
        lips.minY = minY
        for (y in minY..maxY) {
            val id = view.block(x, y, z)
            when {
                id == AIR -> Unit
                id == LAVA -> {
                    lava += Point(x, y, z)
                    hazardPoints += HazardPoint(id, x, y, z)
                }
                id in HAZARD_BLOCKS -> {
                    hazards += Point(x, y, z)
                    hazardPoints += HazardPoint(id, x, y, z)
                }
                id == SPAWNER -> spawners += Point(x, y, z)
                id == TNT -> traps += Point(x, y, z)
                id.endsWith("_bed") && (nether || end) -> traps += Point(x, y, z)
                id == ANCHOR && !nether -> traps += Point(x, y, z)
                id == TRIPWIRE || id == TRIPWIRE_HOOK || id.endsWith("_pressure_plate") -> triggers += Point(x, y, z)
            }
        }
        for (y in maxOf(minY, yAround - yWindow)..minOf(maxY, yAround + yWindow)) {
            if (lips.walkable(view, x, y, z)) lips.find(view, x, y, z, edges)
        }
    }

    /** End crystals are entities, not blocks: the runtime adds them */
    fun addExplosive(x: Int, y: Int, z: Int) {
        traps += Point(x, y, z)
    }

    private val maker = ZoneMaker(dimension)
    private val finishing = ArrayList<FoundZone>()
    private var finishPhase = 0

    /** Finishing has begun (the scan takes no more columns or explosives) */
    val finishStarted: Boolean get() = finishPhase > 0

    /** Everything at once (tests and one-off evaluations) */
    fun finish(view: BlockView, dismissed: Set<String>): Evaluation {
        while (true) finishStep(view, dismissed)?.let { return it }
    }

    /**
     * One phase of finishing per call (lava, drops, hazard blocks and spawners, then traps and the
     * rating), so the game spreads the work over ticks; returns the evaluation after the last phase.
     */
    fun finishStep(view: BlockView, dismissed: Set<String>): Evaluation? {
        when (finishPhase++) {
            0 -> finishing += lavaZones(view, shown(HazardKind.LAVA, dimension, lava, dismissed))
            1 -> finishing += dropZones(shown(HazardKind.DROP, dimension, edges, dismissed))
            2 -> {
                finishing += Clustering.clusters(shown(HazardKind.HAZARD_BLOCK, dimension, hazards, dismissed)).flatMap { cluster ->
                    maker.boxZones(HazardKind.HAZARD_BLOCK, cluster, 1, if (cluster.size < 6) Severity.LOW else Severity.MEDIUM,
                        "${cluster.size} hazard blocks")
                }
                finishing += shown(HazardKind.SPAWNER, dimension, spawners, dismissed).map(maker::spawnerZone)
            }
            else -> return evaluation(view, dismissed)
        }
        return null
    }


    private fun evaluation(view: BlockView, dismissed: Set<String>): Evaluation {
        val armed = triggers.filter { t -> Nearby.any(view, t, 2) { it == DISPENSER || it == TNT } }
        for (cluster in Clustering.clusters(shown(HazardKind.TRAP, dimension, traps + armed, dismissed))) {
            finishing += maker.boxZone(HazardKind.TRAP, cluster, 3, Severity.HIGH, "explosives or a trap")
        }
        // Keys and groups: what dismissing stored before tiles
        val kept = finishing.filter { it.key !in dismissed && it.group !in dismissed }
        return ZoneEvaluator.rated(kept, hazardPoints.toList())
    }

    private fun lavaZones(view: BlockView, lava: List<Point>): List<FoundZone> = Clustering.clusters(lava).flatMap { cluster ->
        var severity = when {
            cluster.size >= 30 -> Severity.HIGH
            cluster.size >= 6 -> Severity.MEDIUM
            else -> Severity.LOW
        }
        if (severity != Severity.HIGH && nearWalkable(view, cluster)) severity = Severity.entries[severity.ordinal + 1]
        maker.boxZones(HazardKind.LAVA, cluster, 2, severity, "${cluster.size} lava blocks")
    }

    private fun dropZones(edges: List<Point>): List<FoundZone> = Clustering.clusters(edges).flatMap { cluster ->
        val void = cluster.any { it.depth == Int.MAX_VALUE }
        val beyondScan = cluster.any { it.beyondScan }
        val deepest = cluster.maxOf { it.depth }
        val severity = when {
            void && end -> Severity.HIGH
            void -> Severity.MEDIUM
            weightDropDepth && (beyondScan || deepest >= LETHAL_DROP) -> Severity.MEDIUM
            else -> Severity.LOW
        }
        val reason = when {
            void -> "drop into the void"
            beyondScan -> "drop deeper than $deepest blocks"
            else -> "$deepest-block drop"
        }
        maker.runZones(cluster, severity, reason)
    }

    private fun nearWalkable(view: BlockView, cluster: List<Point>) = cluster.take(NEARNESS_SAMPLES).any { p ->
        (-3..3).any { dx -> (-3..3).any { dz -> (-1..1).any { dy -> lips.walkable(view, p.x + dx, p.y + dy, p.z + dz) } } }
    }

    companion object {
        private const val SPAWNER = "minecraft:spawner"
        private const val TNT = "minecraft:tnt"
        private const val ANCHOR = "minecraft:respawn_anchor"
        private const val TRIPWIRE_HOOK = "minecraft:tripwire_hook"
        private const val DISPENSER = "minecraft:dispenser"
        private const val NEARNESS_SAMPLES = 32
        /** A fall this deep kills a player without armour (damage = blocks fallen - 3) */
        private const val LETHAL_DROP = 23
        private val HAZARD_BLOCKS = setOf(
            "minecraft:fire", "minecraft:soul_fire", "minecraft:magma_block", "minecraft:campfire",
            "minecraft:soul_campfire", "minecraft:powder_snow", "minecraft:cactus", "minecraft:sweet_berry_bush",
            "minecraft:wither_rose",
        )

        /** Identifies a found zone for keeping or dismissing (8-block grid) */
        internal fun key(kind: HazardKind, x: Int, y: Int, z: Int) = "$kind@${x shr 3},${y shr 3},${z shr 3}"

        /** The fixed 8-block cell of a hazard block, for dismissing it whatever the scan's centre */
        internal fun tile(kind: HazardKind, dimension: String, x: Int, y: Int, z: Int) =
            "$kind@$dimension@${x shr 3},${y shr 3},${z shr 3}"
    }
}

/** Builds the proposed zones of one dimension: boxes around clusters (tiled when wide), spheres around spawners */
private class ZoneMaker(private val dimension: String) {

    /**
     * A cluster wider than a tile is boxed tile by tile (8×8 columns), each box around its own cells:
     * one bounding box around a ring of drops or lava would cover the safe ground inside it.
     */
    fun boxZones(kind: HazardKind, cluster: List<Point>, margin: Int, severity: Severity, reason: String): List<FoundZone> {
        val whole = boxZone(kind, cluster, margin, severity, reason)
        val narrow = cluster.maxOf { it.x } - cluster.minOf { it.x } < TILE && cluster.maxOf { it.z } - cluster.minOf { it.z } < TILE
        if (narrow) return listOf(whole)
        return cluster.groupBy { (it.x shr TILE_SHIFT) to (it.z shr TILE_SHIFT) }.values
            .map { tile -> boxZone(kind, tile, margin, severity, reason).copy(group = whole.key) }
    }

    fun boxZone(kind: HazardKind, cluster: List<Point>, margin: Int, severity: Severity, reason: String): FoundZone {
        val minX = cluster.minOf { it.x } - margin
        val minY = cluster.minOf { it.y } - margin
        val minZ = cluster.minOf { it.z } - margin
        val maxX = cluster.maxOf { it.x } + margin
        val maxY = cluster.maxOf { it.y } + margin
        val maxZ = cluster.maxOf { it.z } + margin
        val key = key(kind, (minX + maxX) / 2, (minY + maxY) / 2, (minZ + maxZ) / 2)
        val mode = if (severity == Severity.HIGH) ZoneMode.FORBID else ZoneMode.AVOID
        return FoundZone(
            kind,
            Zone.box("eval-$key", kind.label, dimension, minX, minY, minZ, maxX, maxY, maxZ, mode, severity.cost,
                ZoneSource.EVALUATED, severity),
            reason, key, tiles = cluster.mapTo(HashSet()) { ZoneScan.tile(kind, dimension, it.x, it.y, it.z) },
        )
    }

    /**
     * Drop lips are boxed run by run: each box is one straight line of lip columns at one height, two blocks
     * tall, with no margin, so the strip is one block wide and the floor further in stays free. A tile with
     * more runs than [EdgeRuns.MAX_RUNS] (a jagged edge, a canopy) gets one box around its lips instead,
     * which keeps the number of zones bounded.
     */
    fun runZones(cluster: List<Point>, severity: Severity, reason: String): List<FoundZone> {
        val kind = HazardKind.DROP
        val group = boxZone(kind, cluster, 0, severity, reason).key
        val mode = if (severity == Severity.HIGH) ZoneMode.FORBID else ZoneMode.AVOID
        return EdgeRuns.boxes(cluster).map { cells ->
            val from = cells.first()
            // The box's first column, block exact: boxes lie closer together than the 8-block grid of [key]
            val key = "$kind@run:${from.x},${from.y},${from.z}"
            FoundZone(
                kind,
                Zone.box("eval-$key", kind.label, dimension, cells.minOf { it.x }, cells.minOf { it.y }, cells.minOf { it.z },
                    cells.maxOf { it.x }, cells.maxOf { it.y } + 1, cells.maxOf { it.z }, mode, severity.cost,
                    ZoneSource.EVALUATED, severity),
                reason, key, group, cells.mapTo(HashSet()) { ZoneScan.tile(kind, dimension, it.x, it.y, it.z) },
            )
        }
    }

    fun spawnerZone(s: Point): FoundZone {
        val key = key(HazardKind.SPAWNER, s.x, s.y, s.z)
        return FoundZone(
            HazardKind.SPAWNER,
            Zone.sphere("eval-$key", "Spawner", dimension, s.x, s.y, s.z, SPAWNER_RADIUS, ZoneMode.AVOID,
                Severity.MEDIUM.cost, ZoneSource.EVALUATED, Severity.MEDIUM),
            "mob spawner", key, tiles = setOf(ZoneScan.tile(HazardKind.SPAWNER, dimension, s.x, s.y, s.z)),
        )
    }

    private companion object {
        const val SPAWNER_RADIUS = 8
        const val TILE_SHIFT = 3
        const val TILE = 1 shl TILE_SHIFT

        fun key(kind: HazardKind, x: Int, y: Int, z: Int) = ZoneScan.key(kind, x, y, z)
    }
}

/** Splits lip columns into straight runs along x or z, each at one height */
private object EdgeRuns {

    /** The most runs an 8x8 tile is boxed by; with more, the tile's lips share one box */
    const val MAX_RUNS = 4
    private const val TILE_SHIFT = 3

    private class Line(val size: Int)

    /**
     * The cells of each box: the straight runs, and for every tile more than [MAX_RUNS] runs pass through,
     * all of that tile's cells together (the runs are cut where they enter it). So at most [MAX_RUNS]
     * boxes reach into any one tile, however jagged the edge.
     */
    fun boxes(points: List<Point>): List<List<Point>> {
        val runs = of(points)
        val runsIn = HashMap<Long, HashSet<Int>>()
        runs.forEachIndexed { index, run -> for (cell in run) runsIn.getOrPut(tile(cell)) { HashSet() }.add(index) }
        val jagged = runsIn.filterValues { it.size > MAX_RUNS }.keys
        if (jagged.isEmpty()) return runs
        val order = compareBy<Point>({ it.x }, { it.z }, { it.y })
        val tiles = runs.flatten().filter { tile(it) in jagged }.groupBy { tile(it) }.values.map { it.sortedWith(order) }
        return runs.flatMap { pieces(it, jagged) } + tiles
    }

    /** [run] without its cells in [jagged] tiles, cut into the pieces that are left */
    private fun pieces(run: List<Point>, jagged: Set<Long>): List<List<Point>> {
        val pieces = ArrayList<List<Point>>()
        var piece = ArrayList<Point>()
        for (cell in run) {
            if (tile(cell) !in jagged) {
                piece += cell
            } else if (piece.isNotEmpty()) {
                pieces += piece
                piece = ArrayList()
            }
        }
        if (piece.isNotEmpty()) pieces += piece
        return pieces
    }

    private fun tile(p: Point): Long =
        ((p.x shr TILE_SHIFT).toLong() shl Int.SIZE_BITS) or ((p.z shr TILE_SHIFT).toLong() and 0xFFFFFFFFL)

    /**
     * Every column joins the longer of the two lines through it (so both sides of a two-wide trench run
     * along it, not across); each run comes sorted from its lowest corner to its highest.
     */
    fun of(points: List<Point>): List<List<Point>> {
        val cells = points.distinctBy { Triple(it.x, it.y, it.z) }
        val alongX = lines(cells, { it.z }, { it.x })
        val alongZ = lines(cells, { it.x }, { it.z })
        return cells.groupBy { cell ->
            val x = alongX.getValue(cell)
            val z = alongZ.getValue(cell)
            if (x.size >= z.size) x else z
        }.values.map { run -> run.sortedWith(compareBy({ it.x }, { it.z })) }
    }

    /** The line of touching cells each cell lies on, [along] one axis at a fixed height and [across] */
    private inline fun lines(cells: List<Point>, across: (Point) -> Int, crossinline along: (Point) -> Int): Map<Point, Line> {
        val lineOf = HashMap<Point, Line>(cells.size * 2)
        for (row in cells.groupBy { it.y to across(it) }.values) {
            val sorted = row.sortedBy { along(it) }
            var start = 0
            for (end in 1..sorted.size) {
                if (end < sorted.size && along(sorted[end]) == along(sorted[end - 1]) + 1) continue
                val line = Line(end - start)
                for (i in start until end) lineOf[sorted[i]] = line
                start = end
            }
        }
        return lineOf
    }
}

/** [points] outside the tiles dismissed for [kind] in [dimension] */
private fun shown(kind: HazardKind, dimension: String, points: List<Point>, dismissed: Set<String>): List<Point> =
    if (dismissed.isEmpty()) points else points.filter { ZoneScan.tile(kind, dimension, it.x, it.y, it.z) !in dismissed }

private object Nearby {
    fun any(view: BlockView, p: Point, radius: Int, match: (String) -> Boolean) =
        (-radius..radius).any { dx -> (-radius..radius).any { dy -> (-radius..radius).any { dz -> match(view.block(p.x + dx, p.y + dy, p.z + dz)) } } }
}

object ZoneEvaluator {

    /** Most dismissed tiles kept; the oldest go first */
    const val MAX_DISMISSED = 4_096

    /** Scans the square of [radius] around ([cx], [cz]) at once (tests, small scans) */
    @Suppress("LongParameterList")
    fun evaluate(
        view: BlockView, cx: Int, cz: Int, radius: Int, minY: Int, maxY: Int,
        dimension: String, maxFall: Int, dismissed: Set<String>, yAround: Int,
        weightDropDepth: Boolean = false, worldBottom: Int = minY,
    ): Evaluation {
        val scan = ZoneScan(dimension, maxFall, yAround, weightDropDepth = weightDropDepth, worldBottom = worldBottom)
        for (x in cx - radius..cx + radius) {
            for (z in cz - radius..cz + radius) scan.scanColumn(view, x, z, minY, maxY)
        }
        return scan.finish(view, dismissed)
    }

    /** [existing] plus [added], newest last, at most [max] (re-adding moves an entry to the end) */
    fun dismiss(existing: Set<String>, added: Collection<String>, max: Int = MAX_DISMISSED): Set<String> {
        val all = LinkedHashSet(existing)
        all.removeAll(added.toSet())
        all.addAll(added)
        return all.toList().takeLast(max).toCollection(LinkedHashSet())
    }

    /** The evaluation of [zones]: rating and breakdown count hazards (groups), not boxes */
    internal fun rated(zones: List<FoundZone>, hazardPoints: List<HazardPoint>): Evaluation {
        val hazards = zones.distinctBy { it.group }
        val bySeverity = hazards.groupingBy { it.zone.severity }.eachCount()
        return Evaluation(
            zones,
            rating(bySeverity[Severity.HIGH] ?: 0, bySeverity[Severity.MEDIUM] ?: 0, bySeverity[Severity.LOW] ?: 0),
            hazards.groupingBy { it.kind }.eachCount(),
            hazardPoints,
        )
    }

    /** 100 is clear; each high hazard takes 25, medium 8, low 2 */
    fun rating(high: Int, medium: Int, low: Int): Int = maxOf(0, 100 - 25 * high - 8 * medium - 2 * low)
}
