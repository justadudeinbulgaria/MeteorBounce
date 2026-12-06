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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis.modules

import net.ccbluex.liquidbounce.event.events.BlockChangeEvent
import net.ccbluex.liquidbounce.event.events.ChunkDeltaUpdateEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.drawLine3D
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.frankenstein.anubis.HiddenDebrisScanner
import net.ccbluex.liquidbounce.frankenstein.anubis.HiddenDebrisScanner.MatchKind
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironment
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.notification
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ClientboundRespawnPacket
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Port of Anubis `NetheriteFinderModule` — scans Nether `LevelChunkSection` payloads via
 * [HiddenDebrisScanner] (MC 26.2 `fluidCount`-aware) for hidden anti-xray palette leaks and
 * optionally visible Ancient Debris sections, rendering distance-lerped `#ff7a00` -> `#a855f7`
 * 16x16x16 section boxes and nearest-section tracers in [WorldRenderEvent].
 */
@Suppress("detekt:TooManyFunctions")
object ModuleNetheriteFinder : ClientModule(
    name = "NetheriteFinder",
    category = ModuleCategories.RENDER,
), AnubisModule {

    const val MAX_CANDIDATE_SECTIONS = 512
    private const val MAX_RENDERED_SECTIONS = 128
    private const val SECTION_SIZE = 16
    private const val LOADED_SCAN_CHUNK_RADIUS = 16
    private const val NOTIFY_COOLDOWN_MS = 2_000L
    private const val BOX_FACE_ALPHA = 38
    private const val BOX_OUTLINE_ALPHA = 175
    private val UNIT_SECTION_BOX = AABB(0.0, 0.0, 0.0, 16.0, 16.0, 16.0)

    private val nearColor by color("NearColor", Color4b(0xFF, 0x7A, 0x00, 0xFF))
    private val farColor by color("FarColor", Color4b(0xA8, 0x55, 0xF7, 0xFF))
    private val fadeDistance by float("FadeDistance", 192.0f, 32.0f..512.0f, "blocks")
    private val range by float("Range", 512.0f, 64.0f..1024.0f, "blocks")
    private val tracers by boolean("Tracers", true)
    private val tracerCount by int("TracerCount", 3, 1..8).visibleWhen { tracers }
    private val detectVisible by boolean("DetectVisible", true).onChanged { enabledVisible ->
        mc.execute {
            if (!enabledVisible) {
                candidates.entries.removeIf { it.value == MatchKind.VISIBLE }
            } else if (running) {
                val currentWorld = mc.level
                if (currentWorld != null && isNetherWorld(currentWorld)) {
                    scanLoadedVisibleSections(currentWorld)
                }
            }
        }
    }
    private val notifications by boolean("Notifications", true)

    data class SectionCandidate(val chunkX: Int, val chunkZ: Int, val sectionY: Int)

    private data class RenderSection(
        val candidate: SectionCandidate,
        val distance: Double,
    )

    private val candidates = LinkedHashMap<SectionCandidate, MatchKind>()
    private var lastLevel: ClientLevel? = null
    private var lastDimension: ResourceKey<Level>? = null
    private var pendingCount = 0
    private var nearestPending: BlockPos? = null
    private var nearestPendingDistSq = Double.MAX_VALUE
    private var lastNotifyAtMs = 0L

    override fun onEnabled() {
        resetState()
        val currentWorld = mc.level ?: return
        if (isNetherWorld(currentWorld)) {
            trackWorld(currentWorld)
            if (detectVisible) {
                scanLoadedVisibleSections(currentWorld)
            }
        }
    }

    override fun onDisabled() {
        resetState()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetState()
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (event.origin != TransferOrigin.INCOMING || event.isCancelled) return@handler
        when (val packet = event.packet) {
            is ClientboundLoginPacket, is ClientboundRespawnPacket -> mc.execute {
                if (running) resetState()
            }
            is ClientboundLevelChunkWithLightPacket -> mc.execute {
                if (running) scanChunkPacket(packet)
            }
        }
    }

    @Suppress("unused")
    private val blockChangeHandler = handler<BlockChangeEvent> { event ->
        handleBlockUpdate(event.blockPos, event.newState)
    }

    @Suppress("unused")
    private val chunkDeltaHandler = handler<ChunkDeltaUpdateEvent> { event ->
        event.packet.runUpdates { pos, state ->
            handleBlockUpdate(pos, state)
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val currentWorld = mc.level
        if (currentWorld == null || !isNetherWorld(currentWorld)) {
            if (lastLevel != null) {
                resetState()
            }
            return@handler
        }

        trackWorld(currentWorld)
        flushPendingNotifications()
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        val currentWorld = mc.level ?: return@handler
        val currentPlayer = mc.player ?: return@handler
        if (!isNetherWorld(currentWorld) || candidates.isEmpty()) return@handler

        val eye = currentPlayer.getEyePosition(event.partialTicks)
        val maxDist = range.toDouble()
        val visibleSections = ArrayList<RenderSection>()

        for (candidate in candidates.keys) {
            val minX = (candidate.chunkX * SECTION_SIZE).toDouble()
            val minY = (candidate.sectionY * SECTION_SIZE).toDouble()
            val minZ = (candidate.chunkZ * SECTION_SIZE).toDouble()
            val distSq = distanceSqToBox(
                minX,
                minY,
                minZ,
                minX + SECTION_SIZE,
                minY + SECTION_SIZE,
                minZ + SECTION_SIZE,
                eye.x,
                eye.y,
                eye.z,
            )
            val dist = sqrt(distSq)
            if (dist <= maxDist) {
                visibleSections.add(RenderSection(candidate, dist))
            }
        }

        if (visibleSections.isEmpty()) return@handler
        visibleSections.sortBy { it.distance }
        val toRender = if (visibleSections.size > MAX_RENDERED_SECTIONS) {
            visibleSections.subList(0, MAX_RENDERED_SECTIONS)
        } else {
            visibleSections
        }

        val fadeDist = fadeDistance.coerceAtLeast(1.0f)
        event.renderEnvironment {
            val tracerOrigin = camera.position().add(Vec3.directionFromRotation(camera.xRot(), camera.yRot()))

            for ((index, section) in toRender.withIndex()) {
                val c = section.candidate
                val t = (section.distance.toFloat() / fadeDist).coerceIn(0f, 1f)
                val lerped = Color4b(AnubisGlyphRenderer.lerpArgb(nearColor.argb, farColor.argb, t))
                val minCorner = Vec3(
                    (c.chunkX * SECTION_SIZE).toDouble(),
                    (c.sectionY * SECTION_SIZE).toDouble(),
                    (c.chunkZ * SECTION_SIZE).toDouble(),
                )

                withPositionRelativeToCamera(minCorner) {
                    drawBox(
                        UNIT_SECTION_BOX,
                        faceColor = lerped.with(a = BOX_FACE_ALPHA),
                        outlineColor = lerped.with(a = BOX_OUTLINE_ALPHA),
                        noDepthTest = true,
                    )
                }

                if (tracers && index < tracerCount) {
                    val center = minCorner.add(8.0, 8.0, 8.0)
                    drawLine3D(tracerOrigin, center, lerped.argb, noDepthTest = true)
                }
            }
        }
    }

    private fun scanChunkPacket(packet: ClientboundLevelChunkWithLightPacket) {
        val currentWorld = mc.level ?: return
        if (!isNetherWorld(currentWorld)) return
        trackWorld(currentWorld)

        val targetStateId = Block.getId(Blocks.ANCIENT_DEBRIS.defaultBlockState())
        val hits = HiddenDebrisScanner.findSections(
            chunkData = packet.chunkData,
            sectionCount = currentWorld.sectionsCount,
            minSectionY = currentWorld.minSectionY,
            targetStateId = targetStateId,
            includeVisible = detectVisible,
        )

        for (hit in hits) {
            addCandidate(SectionCandidate(packet.x, packet.z, hit.sectionY), hit.kind)
        }
    }

    private fun scanLoadedVisibleSections(world: ClientLevel) {
        val currentPlayer = mc.player ?: return
        val centerX = currentPlayer.chunkPosition().x
        val centerZ = currentPlayer.chunkPosition().z
        val chunkSource = world.chunkSource

        for (cx in centerX - LOADED_SCAN_CHUNK_RADIUS..centerX + LOADED_SCAN_CHUNK_RADIUS) {
            for (cz in centerZ - LOADED_SCAN_CHUNK_RADIUS..centerZ + LOADED_SCAN_CHUNK_RADIUS) {
                val chunk = chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) ?: continue
                val sections = chunk.sections
                for (index in sections.indices) {
                    val section = sections[index]
                    if (section.hasOnlyAir() || !section.maybeHas { it.block === Blocks.ANCIENT_DEBRIS }) continue
                    val sectionY = world.getSectionYFromSectionIndex(index)
                    val candidate = SectionCandidate(cx, cz, sectionY)
                    if (sectionHasAncientDebris(world, candidate)) {
                        addCandidate(candidate, MatchKind.VISIBLE)
                    }
                }
            }
        }
    }

    private fun handleBlockUpdate(pos: BlockPos, newState: BlockState) {
        val currentWorld = mc.level ?: return
        if (!isNetherWorld(currentWorld)) return

        val key = SectionCandidate(pos.x shr 4, pos.z shr 4, pos.y shr 4)
        val kind = candidates[key] ?: return

        if (newState.block === Blocks.ANCIENT_DEBRIS) {
            candidates.remove(key)
        } else if (kind == MatchKind.VISIBLE && !sectionHasAncientDebris(currentWorld, key)) {
            candidates.remove(key)
        }
    }

    private fun sectionHasAncientDebris(world: ClientLevel, candidate: SectionCandidate): Boolean {
        val chunk = world.chunkSource.getChunk(candidate.chunkX, candidate.chunkZ, ChunkStatus.FULL, false) ?: return true
        val index = world.getSectionIndexFromSectionY(candidate.sectionY)
        if (index !in chunk.sections.indices) return false
        return sectionHasAncientDebris(chunk.sections[index])
    }

    internal fun sectionHasAncientDebris(section: LevelChunkSection): Boolean {
        if (section.hasOnlyAir() || !section.maybeHas { it.block === Blocks.ANCIENT_DEBRIS }) {
            return false
        }
        for (y in 0 until SECTION_SIZE) {
            for (z in 0 until SECTION_SIZE) {
                for (x in 0 until SECTION_SIZE) {
                    if (section.getBlockState(x, y, z).block === Blocks.ANCIENT_DEBRIS) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun addCandidate(candidate: SectionCandidate, kind: MatchKind) {
        val existing = candidates[candidate]
        if (existing != null) {
            if (existing != kind) {
                candidates[candidate] = kind
            }
            return
        }

        while (candidates.size >= MAX_CANDIDATE_SECTIONS) {
            val iterator = candidates.entries.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            } else {
                break
            }
        }
        candidates[candidate] = kind

        if (notifications) {
            queueNotification(candidate)
        }
    }

    private fun queueNotification(candidate: SectionCandidate) {
        val center = BlockPos(
            (candidate.chunkX shl 4) + 8,
            (candidate.sectionY shl 4) + 8,
            (candidate.chunkZ shl 4) + 8,
        )
        pendingCount++
        val currentPlayer = mc.player
        val distSq = currentPlayer?.distanceToSqr(center.x.toDouble(), center.y.toDouble(), center.z.toDouble()) ?: 0.0
        if (nearestPending == null || distSq < nearestPendingDistSq) {
            nearestPending = center
            nearestPendingDistSq = distSq
        }
    }

    private fun flushPendingNotifications() {
        if (pendingCount == 0) return
        if (!notifications) {
            clearPendingNotifications()
            return
        }

        val nowMs = System.currentTimeMillis()
        if (nowMs - lastNotifyAtMs < NOTIFY_COOLDOWN_MS) return

        val nearest = nearestPending
        val suffix = if (nearest != null) ", nearest at ${nearest.x}, ${nearest.y}, ${nearest.z}" else ""
        val noun = if (pendingCount == 1) "section" else "sections"
        val message = "$pendingCount debris $noun found$suffix"
        chat(message, this)
        notification("NetheriteFinder", message, NotificationEvent.Severity.INFO)

        clearPendingNotifications()
        lastNotifyAtMs = nowMs
    }

    private fun clearPendingNotifications() {
        pendingCount = 0
        nearestPending = null
        nearestPendingDistSq = Double.MAX_VALUE
    }

    private fun trackWorld(world: ClientLevel) {
        val dimension = world.dimension()
        if (world !== lastLevel || dimension != lastDimension) {
            candidates.clear()
            clearPendingNotifications()
            lastLevel = world
            lastDimension = dimension
        }
    }

    private fun resetState() {
        candidates.clear()
        clearPendingNotifications()
        lastLevel = null
        lastDimension = null
        lastNotifyAtMs = 0L
    }

    private fun isNetherWorld(world: ClientLevel): Boolean =
        isNetherDimension(world.dimension()) || world.dimensionType().hasCeiling()

    fun isNetherDimension(dimension: ResourceKey<Level>): Boolean =
        dimension == Level.NETHER || "nether" in dimension.identifier().path

    @Suppress("LongParameterList")
    fun distanceSqToBox(
        minX: Double,
        minY: Double,
        minZ: Double,
        maxX: Double,
        maxY: Double,
        maxZ: Double,
        px: Double,
        py: Double,
        pz: Double,
    ): Double {
        val dx = max(0.0, max(minX - px, px - maxX))
        val dy = max(0.0, max(minY - py, py - maxY))
        val dz = max(0.0, max(minZ - pz, pz - maxZ))
        return dx * dx + dy * dy + dz * dz
    }
}
