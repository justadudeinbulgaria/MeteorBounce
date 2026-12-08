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
package net.ccbluex.liquidbounce.frankenstein.tungsten

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.BlockChangeEvent
import net.ccbluex.liquidbounce.event.events.ChunkDeltaUpdateEvent
import net.ccbluex.liquidbounce.event.events.ChunkLoadEvent
import net.ccbluex.liquidbounce.event.events.ChunkUnloadEvent
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleSnapshots
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Shape
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.monster.Creeper
import net.minecraft.world.entity.monster.Enemy
import net.minecraft.world.entity.player.Player
import net.minecraft.world.entity.projectile.Projectile
import net.minecraft.world.entity.projectile.arrow.AbstractArrow
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.phys.Vec3
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.ref.SoftReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/**
 * Tracks per-chunk monotonic modification generations so async `ChunkLoadEvent` / `seedNearbyLoadedChunks`
 * packs never overwrite fresher live `BlockChangeEvent` / `ChunkDeltaUpdateEvent` / `syncImmediateNeighborhood`
 * writes in `WorldMirror`.
 */
internal class ChunkGenerationTracker {
    private val generations = ConcurrentHashMap<Long, AtomicLong>()

    fun current(chunkKey: Long): Long = generations[chunkKey]?.get() ?: 0L

    fun bump(chunkKey: Long): Long =
        generations.computeIfAbsent(chunkKey) { AtomicLong(0L) }.incrementAndGet()

    fun isStillCurrent(chunkKey: Long, expectedGeneration: Long): Boolean =
        current(chunkKey) == expectedGeneration

    fun clear() {
        generations.clear()
    }
}

/**
 * Coordinates cache invalidation and chunk reseeding whenever [VoxelArchetypeRegistry.rebuildGeneration]
 * advances (e.g., late tag bind or tool-profile rebuild), ensuring mirrored chunks never retain stale IDs.
 */
internal class ArchetypeRebuildCoordinator {
    @Volatile
    var lastHandledGeneration: Long = 0L
        private set

    fun syncTo(generation: Long) {
        lastHandledGeneration = generation
    }

    fun handleIfRebuilt(
        currentGeneration: Long,
        onClearMirrored: () -> Unit,
        onReseed: () -> Unit,
    ): Boolean {
        if (currentGeneration == lastHandledGeneration) return false
        lastHandledGeneration = currentGeneration
        onClearMirrored()
        onReseed()
        return true
    }
}

private fun fillSectionArchetypes(section: LevelChunkSection, archetypes: VoxelArchetypeRegistry, ids: ShortArray) {
    if (section.hasOnlyAir()) {
        ids.fill(0)
        return
    }
    // idx = ly * 256 + lz * 16 + lx
    for (idx in 0 until 4096) {
        val state = section.getBlockState(idx and 15, idx shr 8, (idx shr 4) and 15)
        ids[idx] = archetypes.registeredArchetypeIdOf(state).toShort()
    }
}

/**
 * Keeps the native Unified Tungsten `WorldMirror`, `SceneSnapshot` and `DangerSnapshot` synchronized with
 * the live [ClientLevel], `RulesService` zones/capsules, and incoming [Projectile] threats.
 *
 * Always on: whenever a level and player exist (Baritone enabled or not) every game tick mirrors the
 * player's chunk neighbourhood and uploads the dynamic [WorldScenePacker] scene, so module tick
 * simulations (`PlayerSimulationCache`, `ThunderPredictUtility`, AutoDodge, HoleSnap, SmartUtility,
 * DeathPredictor) can roll the world forward natively.
 */
@Suppress("MagicNumber", "TooManyFunctions", "LargeClass")
internal object TungstenWorldSync : EventListener {

    private const val HEADER_BYTES = 40L
    private const val ZONE_BYTES = 40L
    private const val ENTITY_BYTES = 56L
    private const val PROJECTILE_BYTES = 32L
    private const val MAX_DANGER_ZONES = 128
    private const val MAX_DANGER_ENTITIES = 64
    private const val MAX_PROJECTILES = 32

    /** How far along the plan a crossed avoid zone is looked for; past the controller's horizon */
    private const val ROUTE_WAYPOINTS = 24
    private const val DANGER_BLOB_CAPACITY =
        HEADER_BYTES +
            MAX_DANGER_ZONES * ZONE_BYTES +
            MAX_DANGER_ENTITIES * 2 * ENTITY_BYTES +
            MAX_PROJECTILES * PROJECTILE_BYTES

    val archetypes = VoxelArchetypeRegistry()

    /**
     * A native context plus the generation it was published under. Writer tasks capture the ticket at
     * enqueue time and recheck [isLive] before every native call, so a task queued for one context never
     * touches its successor (or a reused address). Retired contexts are destroyed on the writer thread,
     * after every task already queued for them.
     */
    private class ContextTicket(val ctx: Long, val generation: Long, val sectionCount: Int) {
        fun isLive(): Boolean = live?.generation == generation
    }

    @Volatile
    private var live: ContextTicket? = null

    /** Monotonic; only written under this object's monitor. */
    private var generationCounter = 0L

    val nativeCtx: Long
        get() = live?.ctx ?: 0L

    @Volatile
    private var syncedDimensionKey: String = ""

    @Volatile
    private var syncedMinY: Int = -64

    @Volatile
    private var syncedHeight: Int = 384

    @Volatile
    var activeProjectileCount: Int = 0
        private set

    /** Last always-on scene upload; zeros until the first in-world tick. */
    @Volatile
    var lastSceneTelemetry: SceneTelemetry = SceneTelemetry(alwaysOnSync = false)
        private set

    /** Chunks whose sections have been packed into the current native context. */
    private val mirroredChunks: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** Chunks with any section/block resident in native `WorldMirror` (including in-flight packs). */
    private val nativeResidentChunks: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** Chunks explicitly unloaded in the current context; prevents retried packs from reviving them. */
    private val unloadedChunks: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** Per-chunk generation counter preventing stale async packs from clobbering live block deltas. */
    internal val chunkGenerations = ChunkGenerationTracker()

    /** Serializes short native `putSection`/`setBlock`/`unloadChunk` commits against context retirement. */
    private val nativeWriteLock = Any()

    private const val MAX_ASYNC_PACK_RETRIES = 2

    @Volatile
    private var lastImmediateSyncKey: Long = Long.MIN_VALUE

    @Volatile
    private var pendingArchetypeReseed: Boolean = false

    private val archetypeRebuildCoordinator = ArchetypeRebuildCoordinator()

    init {
        archetypes.onArchetypesRebuilt = { gen ->
            onArchetypesRebuilt(gen)
        }
    }

    private fun onArchetypesRebuilt(generation: Long) {
        synchronized(this) {
            if (generation == archetypeRebuildCoordinator.lastHandledGeneration) return
            clearMirroredChunksLocked(generation)
            pendingArchetypeReseed = true
        }
    }

    private fun clearMirroredChunksLocked(generation: Long) {
        val staleChunks = HashSet<Long>(mirroredChunks.size + nativeResidentChunks.size)
        staleChunks.addAll(mirroredChunks)
        staleChunks.addAll(nativeResidentChunks)
        mirroredChunks.clear()
        nativeResidentChunks.clear()
        lastImmediateSyncKey = Long.MIN_VALUE
        archetypeRebuildCoordinator.syncTo(generation)
        synchronized(nativeWriteLock) {
            chunkGenerations.clear()
            val ticket = live
            if (ticket != null && ticket.isLive()) {
                for (key in staleChunks) {
                    TungstenNative.unloadChunk(ticket.ctx, unpackChunkX(key), unpackChunkZ(key))
                }
            }
        }
    }

    internal fun handleArchetypeRebuildIfNeeded(level: ClientLevel?, ctx: Long): Boolean {
        val didReseed = consumePendingRebuild(level != null)
        if (ctx != 0L) {
            archetypes.uploadIfDirty(ctx)
        }
        if (didReseed && level != null) {
            val ticket = live
            val player = mc.player
            if (ticket != null && ticket.isLive() && player != null) {
                packNeighborhoodSynchronously(
                    level = level,
                    ticket = ticket,
                    centerChunkX = player.blockX shr 4,
                    centerChunkZ = player.blockZ shr 4,
                    radiusChunks = 3,
                )
            }
            seedNearbyLoadedChunks(level, radiusChunks = 6, skipAlreadyMirrored = true)
        }
        return didReseed
    }

    private fun packNeighborhoodSynchronously(
        level: ClientLevel,
        ticket: ContextTicket,
        centerChunkX: Int,
        centerChunkZ: Int,
        radiusChunks: Int,
    ) {
        for (cx in (centerChunkX - radiusChunks)..(centerChunkX + radiusChunks)) {
            for (cz in (centerChunkZ - radiusChunks)..(centerChunkZ + radiusChunks)) {
                val chunk = level.chunkSource.getChunk(cx, cz, false) ?: continue
                if (!chunk.isEmpty) {
                    val key = chunkKey(cx, cz)
                    unloadedChunks.remove(key)
                    chunkGenerations.bump(key)
                    packChunkToNative(ticket, chunk, expectedGen = null)
                }
            }
        }
    }

    private fun consumePendingRebuild(canReseed: Boolean): Boolean {
        val gen = archetypes.rebuildGeneration
        if (gen == archetypeRebuildCoordinator.lastHandledGeneration && !pendingArchetypeReseed) {
            return false
        }
        return synchronized(this) {
            val latestGen = archetypes.rebuildGeneration
            val changed = latestGen != archetypeRebuildCoordinator.lastHandledGeneration
            if (changed) {
                clearMirroredChunksLocked(latestGen)
            }
            if ((changed || pendingArchetypeReseed) && canReseed) {
                pendingArchetypeReseed = false
                true
            } else {
                false
            }
        }
    }

    internal fun applyBreakRefusal(ctx: Long, pos: BlockPos) {
        val ticket = live ?: return
        if (ctx == 0L || ticket.ctx != ctx) return
        val cx = pos.x shr 4
        val cz = pos.z shr 4
        if (!isChunkMirrored(cx, cz)) return
        archetypes.ensureAllRegistered()
        archetypes.uploadIfDirty(ctx)
        val key = chunkKey(cx, cz)
        val refusedId = archetypes.unbreakableRefusedArchetypeId()
        synchronized(nativeWriteLock) {
            if (!ticket.isLive() || key !in mirroredChunks) return
            chunkGenerations.bump(key)
            TungstenNative.setBlock(ctx = ticket.ctx, x = pos.x, y = pos.y, z = pos.z, archetypeId = refusedId)
        }
    }

    internal fun restoreBlocksFromLevel(level: ClientLevel, ctx: Long, positions: List<BlockPos>) {
        if (positions.isEmpty()) return
        val ticket = live ?: return
        if (ctx == 0L || ticket.ctx != ctx) return
        archetypes.ensureAllRegistered()
        archetypes.uploadIfDirty(ctx)
        synchronized(nativeWriteLock) {
            if (!ticket.isLive()) return
            for (pos in positions) {
                val key = chunkKey(pos.x shr 4, pos.z shr 4)
                if (key !in mirroredChunks) continue
                val state = level.getBlockState(pos)
                val id = archetypes.registeredArchetypeIdOf(state)
                chunkGenerations.bump(key)
                TungstenNative.setBlock(ctx = ticket.ctx, x = pos.x, y = pos.y, z = pos.z, archetypeId = id)
            }
        }
    }

    internal fun chunkKey(cx: Int, cz: Int): Long = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)

    internal fun unpackChunkX(key: Long): Int = (key shr 32).toInt()

    internal fun unpackChunkZ(key: Long): Int = key.toInt()

    fun isChunkMirrored(chunkX: Int, chunkZ: Int): Boolean = chunkKey(chunkX, chunkZ) in mirroredChunks

    /** Context usable by module tick simulations: scene ABI present and the player's chunk mirrored. */
    fun simulationContext(): Long {
        val ctx = nativeCtx
        if (ctx == 0L || !TungstenNative.isSceneAvailable) return 0L
        val player = mc.player ?: return 0L
        return if (isChunkMirrored(player.blockX shr 4, player.blockZ shr 4)) ctx else 0L
    }

    private val arena: Arena = Arena.ofAuto()
    private val dangerBuf: MemorySegment = arena.allocate(DANGER_BLOB_CAPACITY, 8L)

    private val writer = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "MeteorBounce-TungstenWorldSync").apply { isDaemon = true }
    }

    @Synchronized
    fun ensureContextForLevel(level: ClientLevel): Long {
        if (!TungstenNative.isAvailable) return 0L
        val dimKey = level.dimension().identifier().toString()
        val h = ((level.height + 15) / 16) * 16
        val current = live
        if (current != null && syncedDimensionKey == dimKey && syncedMinY == level.minY && syncedHeight == h) {
            handleArchetypeRebuildIfNeeded(level, current.ctx)
            return current.ctx
        }

        resetContext()
        val created = TungstenNative.createContext(level.minY, h)
        if (created == 0L) return 0L
        syncedDimensionKey = dimKey
        syncedMinY = level.minY
        syncedHeight = h
        archetypes.uploadToNative(created)
        archetypeRebuildCoordinator.syncTo(archetypes.rebuildGeneration)
        pendingArchetypeReseed = false
        live = ContextTicket(created, ++generationCounter, h shr 4)
        seedNearbyLoadedChunks(level, radiusChunks = 6)
        return created
    }

    /**
     * Retires the current context. Never destroys it here: the writer thread may be packing into it, so
     * the destroy is queued behind every task already submitted for it (single-thread executor order).
     */
    @Synchronized
    fun resetContext() {
        val old: ContextTicket?
        synchronized(nativeWriteLock) {
            old = live
            live = null
            chunkGenerations.clear()
        }
        syncedDimensionKey = ""
        activeProjectileCount = 0
        mirroredChunks.clear()
        nativeResidentChunks.clear()
        unloadedChunks.clear()
        lastImmediateSyncKey = Long.MIN_VALUE
        pendingArchetypeReseed = false
        lastSceneTelemetry = SceneTelemetry(alwaysOnSync = false)
        if (old != null) {
            writer.execute { TungstenNative.destroyContext(old.ctx) }
        }
    }

    fun seedNearbyLoadedChunks(level: ClientLevel, radiusChunks: Int = 6, skipAlreadyMirrored: Boolean = false) {
        val player = mc.player ?: return
        val cx0 = player.blockX shr 4
        val cz0 = player.blockZ shr 4
        for (cx in (cx0 - radiusChunks)..(cx0 + radiusChunks)) {
            for (cz in (cz0 - radiusChunks)..(cz0 + radiusChunks)) {
                if (skipAlreadyMirrored && isChunkMirrored(cx, cz)) continue
                level.chunkSource.getChunk(cx, cz, false)?.takeIf { !it.isEmpty }?.let(::queueChunk)
            }
        }
    }

    /**
     * Synchronously packs the immediate `(2 * radiusChunks + 1)^2` neighborhood around
     * `(centerChunkX, centerChunkZ)` directly into `WorldMirror` so `planMacro` and projectile
     * dodge rollouts always see 100% up-to-date blocks after teleports or arena edits.
     */
    fun syncImmediateNeighborhood(
        level: ClientLevel,
        centerChunkX: Int,
        centerChunkZ: Int,
        radiusChunks: Int = 2,
    ) {
        val ctx = ensureContextForLevel(level)
        if (ctx == 0L) return
        // Game thread, like every retire: the ticket cannot go stale during this loop
        val ticket = live ?: return
        archetypes.ensureAllRegistered()
        handleArchetypeRebuildIfNeeded(level, ctx)
        packNeighborhoodSynchronously(
            level = level,
            ticket = ticket,
            centerChunkX = centerChunkX,
            centerChunkZ = centerChunkZ,
            radiusChunks = radiusChunks,
        )
    }

    private fun queueChunk(chunk: LevelChunk) {
        val ticket = live ?: return
        val key = chunkKey(chunk.pos.x(), chunk.pos.z())
        unloadedChunks.remove(key)
        val expectedGen = chunkGenerations.current(key)
        val ref = SoftReference(chunk)
        writer.execute {
            val c = ref.get() ?: return@execute
            if (!ticket.isLive()) return@execute
            var targetGen = expectedGen
            repeat(MAX_ASYNC_PACK_RETRIES + 1) {
                if (packChunkToNative(ticket, c, targetGen)) return@execute
                // Already mirrored or unloaded: never overwrite live edits with an older async pack
                if (!ticket.isLive() || key in unloadedChunks || key in mirroredChunks) return@execute
                // Un-mirrored initial chunk load raced with a live edit: repack from the updated chunk
                targetGen = chunkGenerations.current(key)
            }
        }
    }

    @Suppress("CognitiveComplexMethod", "ReturnCount")
    private fun packChunkToNative(ticket: ContextTicket, chunk: LevelChunk, expectedGen: Long?): Boolean {
        // Once per chunk; the per-block lookup below is lock-free
        archetypes.ensureAllRegistered()
        val startArchetypeGen = archetypes.rebuildGeneration
        val sections = chunk.sections
        val ids = ShortArray(4096)
        val chunkX = chunk.pos.x()
        val chunkZ = chunk.pos.z()
        val key = chunkKey(chunkX, chunkZ)
        val maxSec = ticket.sectionCount.coerceAtMost(sections.size)
        for (secIdx in 0 until maxSec) {
            if (archetypes.rebuildGeneration != startArchetypeGen) return false
            if (expectedGen != null && !chunkGenerations.isStillCurrent(key, expectedGen)) return false
            val section = sections[secIdx]
            if (section != null) {
                fillSectionArchetypes(section, archetypes, ids)
                synchronized(nativeWriteLock) {
                    val stale = !ticket.isLive() ||
                        archetypes.rebuildGeneration != startArchetypeGen ||
                        (expectedGen != null && !chunkGenerations.isStillCurrent(key, expectedGen))
                    if (stale) return false
                    nativeResidentChunks.add(key)
                    TungstenNative.putSection(ticket.ctx, chunkX, chunkZ, secIdx, ids)
                }
            }
        }
        reapplyChunkBreakRefusals(ticket, chunkX, chunkZ, startArchetypeGen)
        // Same monitor as resetContext: a retire cannot clear between the check and the add
        synchronized(this) {
            if (!ticket.isLive() || archetypes.rebuildGeneration != startArchetypeGen) return false
            if (expectedGen != null && !chunkGenerations.isStillCurrent(key, expectedGen)) return false
            mirroredChunks.add(key)
        }
        return true
    }

    private fun reapplyChunkBreakRefusals(ticket: ContextTicket, chunkX: Int, chunkZ: Int, startArchetypeGen: Long) {
        val activeRefusals = TungstenEngine.breakRefusals.activePositions()
        if (activeRefusals.isEmpty()) return
        val refusedId = archetypes.unbreakableRefusedArchetypeId()
        synchronized(nativeWriteLock) {
            if (!ticket.isLive() || archetypes.rebuildGeneration != startArchetypeGen) return
            for (pos in activeRefusals) {
                if ((pos.x shr 4) == chunkX && (pos.z shr 4) == chunkZ) {
                    TungstenNative.setBlock(ctx = ticket.ctx, x = pos.x, y = pos.y, z = pos.z, archetypeId = refusedId)
                }
            }
        }
    }

    /**
     * Publishes active `RulesService` zones, hostile player/mob capsules, and live [Projectile] threats
     * into `DangerSnapshot` in a single off-heap blob call.
     *
     * [route] softens the avoid zones it crosses and is the controller's view: the plan's next waypoints.
     * The macro planner reads the same snapshot, so a plan is made after a sync with an empty route.
     */
    @Suppress("CyclomaticComplexMethod", "CognitiveComplexMethod", "LongMethod")
    fun syncLiveDangerAndProjectiles(
        level: ClientLevel,
        route: List<BlockPos> = TungstenEngine.upcomingWaypoints(ROUTE_WAYPOINTS),
    ) {
        val ctx = ensureContextForLevel(level)
        if (ctx == 0L) return
        val self = mc.player ?: return

        val dimName = level.dimension().identifier().toString()
        // The same rules Baritone's danger field uses: evaluated, marked and awareness zones included
        val activeRules = RulesService.effectiveRules ?: RulesService.groups.apply(RulesService.activeProfile.rules)
        val includeMobs = RulesService.planning().includeMobs
        val sx = self.blockX
        val sy = self.blockY
        val sz = self.blockZ
        val zones = DangerZoneSelection.select(activeRules.zones, dimName, sx, sy, sz, MAX_DANGER_ZONES)

        val players = ArrayList<Player>(8)
        val mobs = ArrayList<net.minecraft.world.entity.Entity>(16)
        val projectiles = ArrayList<Projectile>(8)

        for (entity in level.entitiesForRendering()) {
            if (entity === self || !entity.isAlive) continue
            val dSq = entity.distanceToSqr(self)
            if (dSq > 64.0 * 64.0) continue

            when {
                entity is Player && activeRules.players.enabled && !FriendManager.isFriend(entity) -> {
                    players.add(entity)
                }
                entity is Enemy && activeRules.mobs.enabled && includeMobs -> {
                    mobs.add(entity)
                }
                entity is Projectile -> {
                    val v = entity.deltaMovement
                    val speedSq = v.x * v.x + v.y * v.y + v.z * v.z
                    val inGroundArrow = (entity as? AbstractArrow)?.isInGround == true
                    if (!inGroundArrow && speedSq > 0.04) {
                        val toSelfX = self.x - entity.x
                        val toSelfY = (self.y + 0.9) - entity.y
                        val toSelfZ = self.z - entity.z
                        if (toSelfX * v.x + toSelfY * v.y + toSelfZ * v.z > -0.5) {
                            projectiles.add(entity)
                        }
                    }
                }
            }
        }

        WorldScenePacker.capByDistanceSq(players, MAX_DANGER_ENTITIES) { it.distanceToSqr(self) }
        WorldScenePacker.capByDistanceSq(mobs, MAX_DANGER_ENTITIES) { it.distanceToSqr(self) }
        WorldScenePacker.capByDistanceSq(projectiles, MAX_PROJECTILES) { it.distanceToSqr(self) }

        activeProjectileCount = projectiles.size

        dangerBuf.asSlice(0L, HEADER_BYTES).fill(0)
        dangerBuf.set(ValueLayout.JAVA_INT, 0L, zones.size)
        dangerBuf.set(ValueLayout.JAVA_INT, 4L, players.size)
        dangerBuf.set(ValueLayout.JAVA_INT, 8L, mobs.size)
        dangerBuf.set(ValueLayout.JAVA_INT, 12L, 0)
        dangerBuf.set(ValueLayout.JAVA_INT, 16L, projectiles.size)
        dangerBuf.set(ValueLayout.JAVA_INT, 20L, activeRules.players.radius)
        dangerBuf.set(ValueLayout.JAVA_INT, 24L, activeRules.mobs.radius)
        dangerBuf.set(ValueLayout.JAVA_FLOAT, 28L, activeRules.players.cost.toFloat())
        dangerBuf.set(ValueLayout.JAVA_FLOAT, 32L, activeRules.mobs.cost.toFloat())

        var cursor = HEADER_BYTES
        for (z in zones) {
            val isSphere = z.shape == Shape.SPHERE
            val factor = DangerZoneSelection.nativeFactor(z, sx, sy, sz, route)
            dangerBuf.asSlice(cursor, ZONE_BYTES).fill(0)
            DangerZoneSelection.nativeBounds(z).forEachIndexed { i, v ->
                dangerBuf.set(ValueLayout.JAVA_INT, cursor + i * 4L, v)
            }
            dangerBuf.set(ValueLayout.JAVA_BYTE, cursor + 24L, if (isSphere) 1 else 0)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 32L, factor)
            cursor += ZONE_BYTES
        }

        for (p in players) {
            // Remote player deltaMovement is zero on multiplayer; derive observed velocity from position delta
            val v = Vec3(p.x - p.xo, p.y - p.yo, p.z - p.zo)
            val threat = RuleSnapshots.quickThreatLevel(p, self, friend = false)
            dangerBuf.asSlice(cursor, ENTITY_BYTES).fill(0)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 0L, p.x)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 8L, p.y)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 16L, p.z)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 24L, v.x)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 32L, v.y)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 40L, v.z)
            dangerBuf.set(ValueLayout.JAVA_INT, cursor + 48L, threat)
            dangerBuf.set(ValueLayout.JAVA_BYTE, cursor + 52L, 1)
            dangerBuf.set(ValueLayout.JAVA_BYTE, cursor + 53L, 0)
            cursor += ENTITY_BYTES
        }

        for (m in mobs) {
            val v = Vec3(m.x - m.xo, m.y - m.yo, m.z - m.zo)
            dangerBuf.asSlice(cursor, ENTITY_BYTES).fill(0)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 0L, m.x)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 8L, m.y)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 16L, m.z)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 24L, v.x)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 32L, v.y)
            dangerBuf.set(ValueLayout.JAVA_DOUBLE, cursor + 40L, v.z)
            dangerBuf.set(ValueLayout.JAVA_INT, cursor + 48L, if (m is Creeper) 3 else 1)
            dangerBuf.set(ValueLayout.JAVA_BYTE, cursor + 52L, 0)
            dangerBuf.set(ValueLayout.JAVA_BYTE, cursor + 53L, if (m is Creeper) 1 else 0)
            cursor += ENTITY_BYTES
        }

        for (proj in projectiles) {
            val v = proj.deltaMovement
            val gravity = if (proj.isNoGravity) 0.0f else 0.05f
            dangerBuf.asSlice(cursor, PROJECTILE_BYTES).fill(0)
            dangerBuf.set(ValueLayout.JAVA_FLOAT, cursor + 0L, proj.x.toFloat())
            dangerBuf.set(ValueLayout.JAVA_FLOAT, cursor + 4L, proj.y.toFloat())
            dangerBuf.set(ValueLayout.JAVA_FLOAT, cursor + 8L, proj.z.toFloat())
            dangerBuf.set(ValueLayout.JAVA_FLOAT, cursor + 12L, v.x.toFloat())
            dangerBuf.set(ValueLayout.JAVA_FLOAT, cursor + 16L, v.y.toFloat())
            dangerBuf.set(ValueLayout.JAVA_FLOAT, cursor + 20L, v.z.toFloat())
            dangerBuf.set(ValueLayout.JAVA_FLOAT, cursor + 24L, gravity)
            cursor += PROJECTILE_BYTES
        }

        TungstenNative.updateDanger(ctx, dangerBuf, cursor.toInt())
    }

    /**
     * Always-on scene sync. Runs before the Tungsten engine and executor (`FIRST_PRIORITY + 10`) so their
     * rollouts and every module's tick simulation see this tick's scene. Never touches render throttling.
     */
    @Suppress("unused")
    private val gameTickHandler = handler<GameTickEvent>(
        priority = (EventPriorityConvention.FIRST_PRIORITY + 30).toShort(),
    ) {
        val level = mc.level ?: return@handler
        val player = mc.player ?: return@handler
        if (!TungstenNative.isSceneAvailable) return@handler
        val ctx = ensureContextForLevel(level)
        if (ctx == 0L) return@handler

        val cx = player.blockX shr 4
        val cz = player.blockZ shr 4
        val key = chunkKey(cx, cz)
        if (!isChunkMirrored(cx, cz) && key != lastImmediateSyncKey) {
            // Entered a chunk the writer thread has not packed yet (join / teleport): mirror 3x3 now
            lastImmediateSyncKey = key
            syncImmediateNeighborhood(level, cx, cz, radiusChunks = 1)
        }

        val telemetry = WorldScenePacker.packAndUpload(ctx, level, player, mirroredChunks.size)
        lastSceneTelemetry = telemetry
        activeProjectileCount = telemetry.approachingProjectiles
    }

    @Suppress("unused")
    private val chunkLoadHandler = handler<ChunkLoadEvent> { event ->
        val level = mc.level ?: return@handler
        if (nativeCtx == 0L) return@handler
        level.chunkSource.getChunk(event.x, event.z, false)?.takeIf { !it.isEmpty }?.let(::queueChunk)
    }

    @Suppress("unused")
    private val chunkUnloadHandler = handler<ChunkUnloadEvent> { event ->
        val ticket = live ?: return@handler
        val cx = event.pos.x()
        val cz = event.pos.z()
        val key = chunkKey(cx, cz)
        unloadedChunks.add(key)
        val unloadGen = chunkGenerations.bump(key)
        writer.execute {
            synchronized(nativeWriteLock) {
                if (!ticket.isLive() || !chunkGenerations.isStillCurrent(key, unloadGen)) return@execute
                // Same thread as queued packs, so a pack queued before this unload cannot re-mark it afterwards
                TungstenNative.unloadChunk(ticket.ctx, cx, cz)
            }
            synchronized(this@TungstenWorldSync) {
                if (ticket.isLive() && chunkGenerations.isStillCurrent(key, unloadGen)) {
                    mirroredChunks.remove(key)
                    nativeResidentChunks.remove(key)
                }
            }
        }
    }

    @Suppress("unused")
    private val blockChangeHandler = handler<BlockChangeEvent> { event ->
        val ticket = live ?: return@handler
        val pos = event.blockPos
        val key = chunkKey(pos.x shr 4, pos.z shr 4)
        archetypes.ensureAllRegistered()
        handleArchetypeRebuildIfNeeded(mc.level, ticket.ctx)
        val isNowAir = event.newState.isAir
        val isOpenOpenable = TungstenEngine.isOpenHandOpenable(event.newState)
        val canonicalOpen = if (isOpenOpenable) TungstenEngine.canonicalDoorPos(pos, event.newState) else pos
        val id = if (!isNowAir && TungstenEngine.breakRefusals.isRefused(pos)) {
            archetypes.unbreakableRefusedArchetypeId()
        } else {
            archetypes.registeredArchetypeIdOf(event.newState)
        }
        synchronized(nativeWriteLock) {
            if (!ticket.isLive()) return@handler
            chunkGenerations.bump(key)
            nativeResidentChunks.add(key)
            TungstenNative.setBlock(ctx = ticket.ctx, x = pos.x, y = pos.y, z = pos.z, archetypeId = id)
        }
        TungstenEngine.onWorldBlockChanged(
            pos = pos,
            isNowAir = isNowAir,
            isOpenOpenable = isOpenOpenable,
            canonicalOpenPos = canonicalOpen,
        )
    }

    private data class SectionBlockDelta(
        val packedPos: Long,
        val archetypeId: Int,
        val isNowAir: Boolean,
        val isOpenOpenable: Boolean,
        val canonicalOpenPos: BlockPos,
    )

    @Suppress("unused")
    private val sectionDeltaHandler = handler<ChunkDeltaUpdateEvent> { event ->
        val ticket = live ?: return@handler
        val updates = ArrayList<SectionBlockDelta>(16)
        archetypes.ensureAllRegistered()
        handleArchetypeRebuildIfNeeded(mc.level, ticket.ctx)
        event.packet.runUpdates { pos, state ->
            val isNowAir = state.isAir
            val isOpenOpenable = TungstenEngine.isOpenHandOpenable(state)
            val canonicalOpen = if (isOpenOpenable) TungstenEngine.canonicalDoorPos(pos, state) else pos.immutable()
            val id = if (!isNowAir && TungstenEngine.breakRefusals.isRefused(pos)) {
                archetypes.unbreakableRefusedArchetypeId()
            } else {
                archetypes.registeredArchetypeIdOf(state)
            }
            updates.add(
                SectionBlockDelta(
                    packedPos = pos.asLong(),
                    archetypeId = id,
                    isNowAir = isNowAir,
                    isOpenOpenable = isOpenOpenable,
                    canonicalOpenPos = canonicalOpen,
                ),
            )
        }
        if (updates.isEmpty()) return@handler
        synchronized(nativeWriteLock) {
            if (!ticket.isLive()) return@handler
            for (u in updates) {
                val bx = BlockPos.getX(u.packedPos)
                val by = BlockPos.getY(u.packedPos)
                val bz = BlockPos.getZ(u.packedPos)
                val key = chunkKey(bx shr 4, bz shr 4)
                chunkGenerations.bump(key)
                nativeResidentChunks.add(key)
                TungstenNative.setBlock(ctx = ticket.ctx, x = bx, y = by, z = bz, archetypeId = u.archetypeId)
            }
        }
        for (u in updates) {
            TungstenEngine.onWorldBlockChanged(
                pos = BlockPos.of(u.packedPos),
                isNowAir = u.isNowAir,
                isOpenOpenable = u.isOpenOpenable,
                canonicalOpenPos = u.canonicalOpenPos,
            )
        }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetContext()
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        resetContext()
    }
}
