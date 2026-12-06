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
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.BlockChangeEvent
import net.ccbluex.liquidbounce.event.events.ChunkDeltaUpdateEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Block
import java.util.IdentityHashMap
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.boss.enderdragon.EndCrystal

/**
 * Runs zone evaluation in slices on the game thread (at most the Planning budget per tick), on
 * request and automatically while Baritone works: after moving half the radius or every 30 s, and
 * sooner when a task starts or blocks changed at a drop zone (which is dropped at once). With
 * AutoEvaluate off nothing is dropped: a manual evaluation stays until the next one.
 * Found zones apply at once through the danger field; keep turns one into a user zone of the
 * active profile, dismiss hides it for good.
 */
internal object EvaluationService : EventListener {

    private const val HEIGHT_RANGE = 40
    private const val ROUTE_MARGIN = 8

    @Volatile
    var latest: Evaluation? = null
        private set

    /** Run automatically while Baritone works (set by ModuleBaritone) */
    @Volatile
    var auto = true

    /** Zones from the last evaluation that apply now */
    val activeZones: List<Zone> get() = latest?.zones?.map { it.zone }.orEmpty()

    private var scan: ZoneScan? = null
    private val columns = ScanQueue()
    private var minY = 0
    private var maxY = 0
    private var radius = 0
    private var lastCentre: BlockPos? = null
    private var lastFinishMs = 0L

    /** Blocks changed since the last look: a drop zone they touch is stale */
    private val changed = ChangedTiles()
    /** What the last scan covered: only changes in there are collected. Read by the block handlers. */
    @Volatile
    private var volume: ScanVolume? = null
    /** A task has started: scan again without waiting out the interval */
    private var taskStarted = false
    /** Blocks changed at drop zones: scan again sooner than the interval, but not back to back */
    private var zonesChanged = false
    private var wasActive = false

    val scanning: Boolean get() = scan != null

    /** Called once when the scan [requestNow] started finishes (for the chat command) */
    private var whenDone: ((Evaluation) -> Unit)? = null

    /** Starts a scan around the player now ([radiusOverride] or the Planning radius); [then] gets its result */
    fun requestNow(radiusOverride: Int? = null, then: ((Evaluation) -> Unit)? = null) {
        val player = mc.player ?: return
        val level = mc.level ?: return
        whenDone = then
        taskStarted = false
        zonesChanged = false
        // What changed before this scan, the scan sees for itself
        changed.clear()
        scanSoFar = ScanStats(0, 0, 0, 0)
        val params = RulesService.planning()
        radius = radiusOverride?.coerceIn(8, 256) ?: params.evaluationRadius
        val feet = player.blockPosition()
        minY = maxOf(level.minY, feet.y - HEIGHT_RANGE)
        maxY = minOf(level.maxY, feet.y + HEIGHT_RANGE)
        val maxFall = BaritoneService.getSetting("maxFallHeightNoWater")?.toIntOrNull() ?: 3
        scan = ZoneScan(RulesService.dimension, maxFall, feet.y, weightDropDepth = params.weightDropDepth, worldBottom = level.minY)
        // Nearest columns first (rings), so the area around the player is covered soonest
        val route = if (params.evaluateRoute) BaritoneService.upcomingPath(Int.MAX_VALUE).map { it.x to it.z } else emptyList()
        columns.start(feet.x, feet.z, radius, route, ROUTE_MARGIN)
        volume = ScanVolume(feet.x, feet.z, radius, minY, maxY)
        lastCentre = feet
    }

    /** Makes an evaluated hazard (every box of its group) a zone of the active profile */
    fun keep(key: String): Boolean {
        val group = groupOf(key) ?: return false
        val boxes = latest?.zones.orEmpty().filter { it.group == group }
        val state = RulesService.state
        val active = RulesService.activeProfile
        val kept = boxes.map { it.zone.copy(id = "kept-${it.key}", source = ZoneSource.USER) }
        val profiles = state.profiles.map { p ->
            if (p.name == active.name) p.copy(rules = p.rules.copy(zones = p.rules.zones + kept)) else p
        }
        drop(group)
        RulesService.update(state.copy(profiles = profiles, dismissed = ZoneEvaluator.dismiss(state.dismissed, tilesOf(boxes))))
        return true
    }

    /** Hides an evaluated hazard (every box of its group) and never proposes it again */
    fun dismiss(key: String): Boolean {
        val group = groupOf(key) ?: return false
        val boxes = latest?.zones.orEmpty().filter { it.group == group }
        drop(group)
        val state = RulesService.state
        RulesService.update(state.copy(dismissed = ZoneEvaluator.dismiss(state.dismissed, tilesOf(boxes))))
        return true
    }

    /** The fixed tiles a hazard's boxes cover, which dismissing stores */
    private fun tilesOf(boxes: List<FoundZone>): List<String> = boxes.flatMap { it.tiles }.distinct()

    /** The group of the box [key] (or [key] itself when it names a group) */
    private fun groupOf(key: String): String? = latest?.zones?.firstOrNull { it.key == key || it.group == key }?.group

    private fun drop(group: String) {
        latest = latest?.let { e -> e.copy(zones = e.zones.filter { it.group != group }) }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player ?: return@handler
        val current = scan
        if (current != null) {
            advance(current)
            return@handler
        }
        dropStale()
        val active = BaritoneService.status.isActive || TungstenEngine.ownsGroundMovement
        if (active && !wasActive) taskStarted = true
        wasActive = active
        if (!auto || !active) return@handler
        val moved = lastCentre?.let { player.blockPosition().distManhattan(it) >= radius / 2 } ?: true
        val sinceScan = System.currentTimeMillis() - lastFinishMs
        if (ZoneFreshness.rescanDue(moved, sinceScan, taskStarted, zonesChanged)) requestNow()
    }

    /**
     * Drops the drop zones that blocks changed at since the last tick, and asks for a new scan to find what
     * is there now. Only with AutoEvaluate on: without it no scan would find them again, so a manual
     * evaluation stays as it is until the next one.
     */
    private fun dropStale() {
        val changes = changed.take() ?: return
        val before = latest ?: return
        if (!auto) return
        val zones = ZoneFreshness.fresh(before.zones, changes)
        if (zones.size == before.zones.size) return
        latest = ZoneFreshness.without(before, zones)
        zonesChanged = true
        RulesService.rebuildField()
    }

    @Suppress("unused")
    private val blockHandler = handler<BlockChangeEvent> { event ->
        val pos = event.blockPos
        if (volume?.covers(pos.x, pos.y, pos.z) == true) changed.add(pos.x, pos.y, pos.z)
    }

    /** Several blocks of one section at once (a /fill, an explosion): no BlockChangeEvent fires for these */
    @Suppress("unused")
    private val sectionHandler = handler<ChunkDeltaUpdateEvent> { event ->
        val volume = volume ?: return@handler
        event.packet.runUpdates { pos, _ -> if (volume.covers(pos.x, pos.y, pos.z)) changed.add(pos.x, pos.y, pos.z) }
    }

    @Suppress("unused")
    private val worldHandler = handler<WorldChangeEvent> {
        scan = null
        columns.clear()
        whenDone = null
        latest = null
        lastCentre = null
        volume = null
        changed.clear()
        taskStarted = false
        zonesChanged = false
        RulesService.hazards = HazardLookup { _, _, _, _ -> 1.0 }
    }

    /** What the last finished scan cost: game ticks it spread over, total and worst-tick CPU time */
    data class ScanStats(
        val ticks: Int,
        val cpuMicros: Long,
        val maxTickMicros: Long,
        val columns: Int,
        /** The slowest finishing phase and the danger field rebuild after it */
        val finishMicros: Long = 0,
        val fieldMicros: Long = 0,
    )

    @Volatile
    var lastStats: ScanStats? = null
        private set
    private var scanSoFar = ScanStats(0, 0, 0, 0)

    private fun advance(current: ZoneScan) {
        val started = System.nanoTime()
        val scannedColumns = advanceSlice(current)
        val micros = (System.nanoTime() - started) / 1_000
        scanSoFar = scanSoFar.copy(
            ticks = scanSoFar.ticks + 1, cpuMicros = scanSoFar.cpuMicros + micros,
            maxTickMicros = maxOf(scanSoFar.maxTickMicros, micros), columns = scanSoFar.columns + scannedColumns,
        )
        if (scan == null) {
            lastStats = scanSoFar
            scanSoFar = ScanStats(0, 0, 0, 0)
        }
    }

    /** Block ids by block (the registry would build a new string for every block scanned) */
    private val ids = IdentityHashMap<Block, String>()

    private fun idOf(block: Block): String = ids.getOrPut(block) { BuiltInRegistries.BLOCK.getKey(block).toString() }

    /** Scans columns for one tick's budget, or runs one finishing phase; returns the columns scanned */
    private fun advanceSlice(current: ZoneScan): Int {
        val level = mc.level ?: return 0
        val pos = BlockPos.MutableBlockPos()
        val view = BlockView { x, y, z -> idOf(level.getBlockState(pos.set(x, y, z)).block) }
        val deadline = System.nanoTime() + RulesService.planning().evaluationSliceMicros * 1_000L
        var scanned = 0
        while (System.nanoTime() < deadline) {
            val key = columns.next() ?: break
            val x = (key shr 32).toInt()
            val z = key.toInt()
            if (level.hasChunk(x shr 4, z shr 4)) current.scanColumn(view, x, z, minY, maxY)
            scanned++
        }
        // Finishing (clustering, rating) gets a tick of its own
        if (scanned > 0 || !columns.isEmpty) return scanned

        val centre = lastCentre ?: return 0
        if (!current.finishStarted) {
            val radiusSq = radius.toDouble() * radius
            level.entitiesForRendering().filterIsInstance<EndCrystal>()
                .filter { it.distanceToSqr(centre.x + 0.5, it.y, centre.z + 0.5) <= radiusSq }
                .forEach { current.addExplosive(it.blockX, it.blockY, it.blockZ) }
        }
        val t0 = System.nanoTime()
        // One finishing phase per tick; the last one returns the evaluation
        val evaluation = current.finishStep(view, RulesService.state.dismissed)
        val t1 = System.nanoTime()
        scanSoFar = scanSoFar.copy(finishMicros = maxOf(scanSoFar.finishMicros, (t1 - t0) / 1_000))
        if (evaluation == null) return 0
        latest = evaluation
        scan = null
        // Blocks that changed while the scan ran: what it found stays, and a later scan looks again
        zonesChanged = changed.take()?.let { ZoneFreshness.stale(evaluation.zones, it) } ?: false
        lastFinishMs = System.currentTimeMillis()
        RulesService.hazards = HazardIndex(evaluation.hazardPoints)
        RulesService.rebuildField()
        scanSoFar = scanSoFar.copy(fieldMicros = (System.nanoTime() - t1) / 1_000)
        whenDone?.invoke(evaluation)
        whenDone = null
        return 0
    }

}

/**
 * The columns a scan still has to visit, packed as x (high 32 bits) and z: the circle ring by ring,
 * nearest first, then the columns along the planned route that lie outside it. Rings are queued one
 * at a time, so a large scan never builds and sorts every column at once.
 */
internal class ScanQueue {
    private val ready = ArrayDeque<Long>()
    private val route = ArrayDeque<Long>()
    private var nextRing = 0
    private var radius = -1
    private var centreX = 0
    private var centreZ = 0

    /** Starts over around ([x], [z]); [path] positions are widened by [margin] blocks */
    fun start(x: Int, z: Int, radius: Int, path: List<Pair<Int, Int>>, margin: Int) {
        clear()
        centreX = x
        centreZ = z
        this.radius = radius
        val seen = LongOpenHashSet()
        val radiusSq = radius.toLong() * radius
        for ((px, pz) in path) {
            for (dx in -margin..margin) for (dz in -margin..margin) {
                val ox = (px + dx - x).toLong()
                val oz = (pz + dz - z).toLong()
                val key = column(px + dx, pz + dz)
                if (ox * ox + oz * oz > radiusSq && seen.add(key)) route += key
            }
        }
    }

    fun clear() {
        ready.clear()
        route.clear()
        nextRing = 0
        radius = -1
    }

    val isEmpty: Boolean get() = ready.isEmpty() && nextRing > radius && route.isEmpty()

    /** The next column, or null when the scan has visited them all */
    fun next(): Long? {
        while (ready.isEmpty() && nextRing <= radius) {
            ScanRings.ring(nextRing++, radius) { dx, dz -> ready += column(centreX + dx, centreZ + dz) }
        }
        if (ready.isEmpty() && route.isNotEmpty()) {
            ready.addAll(route)
            route.clear()
        }
        return ready.removeFirstOrNull()
    }

    companion object {
        fun column(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)
    }
}
