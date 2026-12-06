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
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer.drawLine3D
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.frankenstein.anubis.PrimeChunkLightAnalyzer
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.drawPlane
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironment
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.notification
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacket
import net.minecraft.network.protocol.game.ClientboundLightUpdatePacketData
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ClientboundRespawnPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.LightLayer
import net.minecraft.world.level.block.BasePressurePlateBlock
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.ButtonBlock
import net.minecraft.world.level.block.CalibratedSculkSensorBlock
import net.minecraft.world.level.block.ComparatorBlock
import net.minecraft.world.level.block.CopperBulbBlock
import net.minecraft.world.level.block.CrafterBlock
import net.minecraft.world.level.block.DaylightDetectorBlock
import net.minecraft.world.level.block.DispenserBlock
import net.minecraft.world.level.block.DropperBlock
import net.minecraft.world.level.block.HopperBlock
import net.minecraft.world.level.block.LeverBlock
import net.minecraft.world.level.block.ObserverBlock
import net.minecraft.world.level.block.PoweredBlock
import net.minecraft.world.level.block.RedStoneWireBlock
import net.minecraft.world.level.block.RedstoneLampBlock
import net.minecraft.world.level.block.RedstoneTorchBlock
import net.minecraft.world.level.block.RepeaterBlock
import net.minecraft.world.level.block.SculkSensorBlock
import net.minecraft.world.level.block.TargetBlock
import net.minecraft.world.level.block.TripWireHookBlock
import net.minecraft.world.level.block.piston.MovingPistonBlock
import net.minecraft.world.level.block.piston.PistonBaseBlock
import net.minecraft.world.level.block.piston.PistonHeadBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

private const val MAX_TRACKED_CHUNKS = 5_000
private const val SNAPSHOT_CHUNK_RADIUS = 32
private const val LIGHT_NOTIFY_COOLDOWN_MS = 5_000L
private const val MAX_TRACERS = 16
private const val MAX_RENDERED_CHUNKS = 256
private const val CHUNK_SIZE = 16.0

/**
 * Port of Anubis `PrimeChunkFinderModule` — flags deepslate-level (`Y < 0`) chunks
 * exhibiting unexpected block-light nibble changes or active redstone component updates
 * via [PrimeChunkLightAnalyzer], rendering chunk overlays and optional tracers.
 */
@Suppress("detekt:TooManyFunctions")
object ModulePrimeChunkFinder : ClientModule(
    name = "PrimeChunkFinder",
    category = ModuleCategories.RENDER,
), AnubisModule {

    private val deepslateOnly by boolean("DeepslateOnly", true)
    private val chunkColor by color("ChunkColor", Color4b(0x10, 0xB9, 0x81, 90))
    private val tracers by boolean("Tracers", true)
    private val sound by boolean("Sound", true)
    private val notifications by boolean("Notifications", true)

    private val zeroSection = ByteArray(PrimeChunkLightAnalyzer.SECTION_BYTES)
    private val analyzer = PrimeChunkLightAnalyzer(MAX_TRACKED_CHUNKS)
    private val lightNotifiedMs = HashMap<Long, Long>()
    private var pendingAutoDisable = false

    override fun onEnabled() {
        analyzer.reset()
        lightNotifiedMs.clear()
        pendingAutoDisable = false

        val currentPlayer = mc.player
        val currentWorld = mc.level
        if (!isAllowedStartY(deepslateOnly, currentPlayer?.y ?: 0.0) || currentPlayer == null || currentWorld == null) {
            pendingAutoDisable = true
            notification(
                "PrimeChunkFinder",
                "PrimeChunkFinder: Below Y=0 (deepslate) only",
                NotificationEvent.Severity.ERROR,
            )
            mc.execute {
                if (enabled) {
                    enabled = false
                }
            }
            return
        }

        snapshotLoadedChunks(currentWorld, currentPlayer.chunkPosition())
    }

    override fun onDisabled() {
        pendingAutoDisable = false
        analyzer.reset()
        lightNotifiedMs.clear()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        analyzer.reset()
        lightNotifiedMs.clear()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (pendingAutoDisable) {
            enabled = false
            return@handler
        }

        val currentPlayer = mc.player
        val currentWorld = mc.level
        if (currentPlayer == null || currentWorld == null) {
            analyzer.reset()
            lightNotifiedMs.clear()
            return@handler
        }

        if (currentPlayer.y < 0.0) {
            val chunkPos = currentPlayer.chunkPosition()
            analyzer.markOwnChunk(ChunkPos.pack(chunkPos.x, chunkPos.z))
        }
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (pendingAutoDisable || event.origin != TransferOrigin.INCOMING || event.isCancelled) return@handler
        when (val packet = event.packet) {
            is ClientboundLoginPacket, is ClientboundRespawnPacket -> mc.execute {
                if (running) {
                    analyzer.reset()
                    lightNotifiedMs.clear()
                }
            }
            is ClientboundLevelChunkWithLightPacket -> mc.execute {
                if (running && !pendingAutoDisable) {
                    baselineChunk(packet.x, packet.z, packet.lightData)
                }
            }
            is ClientboundLightUpdatePacket -> mc.execute {
                if (running && !pendingAutoDisable) {
                    detectLightChanges(packet.x, packet.z, packet.lightData)
                }
            }
        }
    }

    @Suppress("unused")
    private val blockChangeHandler = handler<BlockChangeEvent> { event ->
        if (pendingAutoDisable) return@handler
        handleBlockUpdate(event.blockPos, event.newState)
    }

    @Suppress("unused")
    private val chunkDeltaHandler = handler<ChunkDeltaUpdateEvent> { event ->
        if (pendingAutoDisable) return@handler
        event.packet.runUpdates { pos, state ->
            handleBlockUpdate(pos, state)
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (pendingAutoDisable) return@handler
        val currentWorld = mc.level ?: return@handler
        val currentPlayer = mc.player ?: return@handler

        val flagged = analyzer.flaggedChunks()
        if (flagged.isEmpty()) return@handler

        val loadedChunks = ArrayList<ChunkPos>()
        for (key in flagged) {
            val cx = ChunkPos.getX(key)
            val cz = ChunkPos.getZ(key)
            if (currentWorld.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) != null) {
                loadedChunks.add(ChunkPos(cx, cz))
                if (loadedChunks.size >= MAX_RENDERED_CHUNKS) break
            }
        }
        if (loadedChunks.isEmpty()) return@handler

        val playerPos = currentPlayer.position()
        loadedChunks.sortBy { pos ->
            val dx = pos.minBlockX + 8.0 - playerPos.x
            val dz = pos.minBlockZ + 8.0 - playerPos.z
            dx * dx + dz * dz
        }

        val minWorldY = currentWorld.minY.toDouble()
        val columnHeight = (0.0 - minWorldY).coerceAtLeast(1.0)
        val columnBox = AABB(0.0, 0.0, 0.0, CHUNK_SIZE, columnHeight, CHUNK_SIZE)
        val fillColor = chunkColor
        val outlineColor = chunkColor.with(a = maxOf(chunkColor.a, 175))
        val tracerColor = chunkColor.with(a = 255).argb
        val planeY = currentPlayer.y.coerceAtMost(-0.05)

        event.renderEnvironment {
            val tracerOrigin = camera.position().add(Vec3.directionFromRotation(camera.xRot(), camera.yRot()))
            for ((index, pos) in loadedChunks.withIndex()) {
                val baseX = pos.minBlockX.toDouble()
                val baseZ = pos.minBlockZ.toDouble()
                withPositionRelativeToCamera(Vec3(baseX, minWorldY, baseZ)) {
                    drawBox(columnBox, faceColor = null, outlineColor = outlineColor, noDepthTest = true)
                }
                withPositionRelativeToCamera(Vec3(baseX, planeY, baseZ)) {
                    drawPlane(CHUNK_SIZE.toFloat(), CHUNK_SIZE.toFloat(), fillColor, outlineColor, noDepthTest = true)
                }
                if (tracers && index < MAX_TRACERS) {
                    val target = Vec3(baseX + 8.0, planeY, baseZ + 8.0)
                    drawLine3D(tracerOrigin, target, tracerColor, noDepthTest = true)
                }
            }
        }
    }

    private fun snapshotLoadedChunks(world: ClientLevel, center: ChunkPos) {
        val chunkSource = world.chunkSource
        val blockLight = chunkSource.lightEngine.getLayerListener(LightLayer.BLOCK)
        val minSection = world.minSectionY

        for (cx in center.x - SNAPSHOT_CHUNK_RADIUS..center.x + SNAPSHOT_CHUNK_RADIUS) {
            for (cz in center.z - SNAPSHOT_CHUNK_RADIUS..center.z + SNAPSHOT_CHUNK_RADIUS) {
                if (chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) != null) {
                    snapshotChunkSections(blockLight, minSection, cx, cz)
                }
            }
        }
    }

    private fun snapshotChunkSections(
        blockLight: net.minecraft.world.level.lighting.LayerLightEventListener,
        minSection: Int,
        cx: Int,
        cz: Int,
    ) {
        val key = ChunkPos.pack(cx, cz)
        for (sectionY in minSection until 0) {
            val layer = blockLight.getDataLayerData(SectionPos.of(cx, sectionY, cz))
            val bytes = if (layer == null || layer.isEmpty) zeroSection else layer.data
            if (bytes.size == PrimeChunkLightAnalyzer.SECTION_BYTES) {
                analyzer.baselineSection(key, sectionY, bytes)
            }
        }
    }

    private fun baselineChunk(chunkX: Int, chunkZ: Int, data: ClientboundLightUpdatePacketData) {
        val currentWorld = mc.level ?: return
        val key = ChunkPos.pack(chunkX, chunkZ)
        val baseSectionY = currentWorld.chunkSource.lightEngine.minLightSection
        val minWorldSection = currentWorld.minSectionY

        forEachLightSection(data.blockYMask, data.blockUpdates, baseSectionY, minWorldSection) { sectionY, nibbles ->
            analyzer.baselineSection(key, sectionY, nibbles)
        }
        var bit = data.emptyBlockYMask.nextSetBit(0)
        while (bit >= 0) {
            val sectionY = baseSectionY + bit
            if (sectionY in minWorldSection until 0) {
                analyzer.baselineSection(key, sectionY, zeroSection)
            }
            bit = data.emptyBlockYMask.nextSetBit(bit + 1)
        }
    }

    private fun detectLightChanges(chunkX: Int, chunkZ: Int, data: ClientboundLightUpdatePacketData) {
        val currentWorld = mc.level ?: return
        val key = ChunkPos.pack(chunkX, chunkZ)
        val baseSectionY = currentWorld.chunkSource.lightEngine.minLightSection
        val minWorldSection = currentWorld.minSectionY
        val nowMs = System.currentTimeMillis()
        var strongest: PrimeChunkLightAnalyzer.LightAnomaly? = null

        forEachLightSection(data.blockYMask, data.blockUpdates, baseSectionY, minWorldSection) { sectionY, nibbles ->
            val anomaly = analyzer.onLightUpdate(key, sectionY, nibbles, nowMs)
            if (anomaly != null) {
                strongest = anomaly
            }
        }

        var bit = data.emptyBlockYMask.nextSetBit(0)
        while (bit >= 0) {
            val sectionY = baseSectionY + bit
            if (sectionY in minWorldSection until 0) {
                val anomaly = analyzer.onLightUpdate(key, sectionY, zeroSection, nowMs)
                if (anomaly != null) {
                    strongest = anomaly
                }
            }
            bit = data.emptyBlockYMask.nextSetBit(bit + 1)
        }

        val hit = strongest ?: return
        val lastSent = lightNotifiedMs[key]
        if (lastSent == null || nowMs - lastSent >= LIGHT_NOTIFY_COOLDOWN_MS) {
            lightNotifiedMs[key] = nowMs
            val wx = (chunkX shl 4) + hit.localX
            val wy = (hit.sectionY shl 4) + hit.localY
            val wz = (chunkZ shl 4) + hit.localZ
            emitAlert("Light anomaly at $wx, $wy, $wz (${hit.oldLight}->${hit.newLight})")
        }
    }

    private inline fun forEachLightSection(
        mask: java.util.BitSet,
        updates: List<ByteArray>,
        baseSectionY: Int,
        minWorldSection: Int,
        action: (sectionY: Int, nibbles: ByteArray) -> Unit,
    ) {
        var nextIndex = 0
        var bit = mask.nextSetBit(0)
        while (bit >= 0 && nextIndex < updates.size) {
            val nibbles = updates[nextIndex++]
            val sectionY = baseSectionY + bit
            if (sectionY in minWorldSection until 0 && nibbles.size == PrimeChunkLightAnalyzer.SECTION_BYTES) {
                action(sectionY, nibbles)
            }
            bit = mask.nextSetBit(bit + 1)
        }
    }

    private fun handleBlockUpdate(pos: BlockPos, newState: BlockState) {
        if (pos.y >= 0) return
        val isRedstone = isRedstoneComponent(newState.block)
        if (!isRedstone) return

        val chunkKey = ChunkPos.pack(pos.x shr 4, pos.z shr 4)
        val shouldNotify = analyzer.onRedstoneUpdate(
            chunkKey = chunkKey,
            posY = pos.y,
            isRedstoneBlock = true,
            nowMs = System.currentTimeMillis(),
        )
        if (shouldNotify) {
            emitAlert("Redstone activity at ${pos.x}, ${pos.y}, ${pos.z}")
        }
    }

    private fun emitAlert(message: String) {
        emitAlertWith(
            message = message,
            sendText = { msg ->
                chat(msg, this)
                notification("PrimeChunkFinder", msg, NotificationEvent.Severity.INFO)
            },
            playSound = {
                mc.soundManager.play(SimpleSoundInstance.forUI(SoundEvents.EXPERIENCE_ORB_PICKUP, 1.0f))
            },
        )
    }

    internal fun emitAlertWith(
        message: String,
        notificationsEnabled: Boolean = notifications,
        soundEnabled: Boolean = sound,
        sendText: (String) -> Unit,
        playSound: () -> Unit,
    ) {
        if (notificationsEnabled) {
            sendText(message)
        }
        if (soundEnabled) {
            playSound()
        }
    }

    fun isAllowedStartY(deepslateOnly: Boolean, playerY: Double): Boolean =
        !deepslateOnly || playerY < 0.0

    @Suppress("CyclomaticComplexMethod")
    fun isRedstoneComponent(block: Block): Boolean = when (block) {
        is RepeaterBlock,
        is ComparatorBlock,
        is PistonBaseBlock,
        is MovingPistonBlock,
        is PistonHeadBlock,
        is ObserverBlock,
        is RedStoneWireBlock,
        is RedstoneTorchBlock,
        is RedstoneLampBlock,
        is HopperBlock,
        is DispenserBlock,
        is DropperBlock,
        is SculkSensorBlock,
        is CalibratedSculkSensorBlock,
        is TargetBlock,
        is DaylightDetectorBlock,
        is LeverBlock,
        is ButtonBlock,
        is BasePressurePlateBlock,
        is TripWireHookBlock,
        is CrafterBlock,
        is CopperBulbBlock,
        is PoweredBlock -> true
        else -> false
    }
}
