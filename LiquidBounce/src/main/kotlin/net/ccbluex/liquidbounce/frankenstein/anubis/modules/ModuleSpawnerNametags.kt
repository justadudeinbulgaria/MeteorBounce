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

import net.ccbluex.liquidbounce.additions.drawBorder
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisGlyphRenderer
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.drawCustomMesh
import net.ccbluex.liquidbounce.render.renderEnvironment
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.block.AbstractBlockLocationTracker
import net.ccbluex.liquidbounce.utils.block.ChunkScanner
import net.ccbluex.liquidbounce.utils.render.WorldToScreen
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.util.ARGB
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.entity.SpawnerBlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Port of Anubis `SpawnerNametagsModule` — tracks monster spawners via [ChunkScanner],
 * reads `BaseSpawner.nextSpawnData` and `BaseSpawner.requiredPlayerRange` (via Task 1
 * access wideners), renders 64-segment ground activation rings in [WorldRenderEvent],
 * and renders screen-projected pill labels in [OverlayRenderEvent] using [WorldToScreen]
 * and `GuiGraphicsExtractor`.
 */
object ModuleSpawnerNametags : ClientModule(
    name = "SpawnerNametags",
    category = ModuleCategories.RENDER,
), AnubisModule {

    const val MAX_LABELS = 48
    const val RING_SEGMENTS = 64
    private const val FADE_SHARE = 0.125
    private const val LABEL_HEIGHT = 1.2
    private const val RING_Y_OFFSET = 0.05
    private const val MIN_VISIBLE_ALPHA = 4
    private const val PILL_BG_ALPHA = 185
    private const val PILL_PAD_X = 4
    private const val PILL_PAD_Y = 2

    private val range by float("Range", 64.0f, 8.0f..256.0f, "blocks")
    private val activationRadius by boolean("ActivationRadius", true)
    private val ringColor by color("RingColor", AnubisGlyphRenderer.DEFAULT_MAIN_COLOR)
    private val activeColor by color("ActiveColor", AnubisGlyphRenderer.DEFAULT_SECOND_COLOR)

    private var subscribed = false

    private data class ShownSpawner(
        val pos: BlockPos,
        val distance: Double,
        val mobName: String?,
        val activationRange: Int,
        val inside: Boolean,
    )

    private object SpawnerTracker : AbstractBlockLocationTracker.BlockPos2State<Unit>() {
        override fun getStateFor(pos: BlockPos, state: BlockState): Unit? =
            if (state.block === Blocks.SPAWNER) Unit else null
    }

    override fun onEnabled() {
        if (!subscribed) {
            ChunkScanner.subscribe(SpawnerTracker)
            subscribed = true
        }
    }

    override fun onDisabled() {
        if (subscribed) {
            ChunkScanner.unsubscribe(SpawnerTracker)
            subscribed = false
        }
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        if (!activationRadius || SpawnerTracker.isEmpty()) return@handler
        val shown = collectShownSpawners()
        if (shown.isEmpty()) return@handler

        val maxRange = range.toDouble()
        event.renderEnvironment {
            for (spawner in shown) {
                if (spawner.activationRange <= 0) continue
                val fadeFactor = computeFade(spawner.distance, maxRange)
                val baseColor = if (spawner.inside) activeColor else ringColor
                val alphaFactor = (if (spawner.inside) 0.8f else 0.4f) * fadeFactor
                val argb = AnubisGlyphRenderer.withAlpha(baseColor.argb, alphaFactor)
                if (ARGB.alpha(argb) < MIN_VISIBLE_ALPHA) continue

                val center = Vec3(
                    spawner.pos.x + 0.5,
                    spawner.pos.y + RING_Y_OFFSET,
                    spawner.pos.z + 0.5,
                )
                drawRing(center, spawner.activationRange.toDouble(), argb)
            }
        }
    }

    @Suppress("unused")
    private val overlayHandler = handler<OverlayRenderEvent> { event ->
        if (SpawnerTracker.isEmpty()) return@handler
        val shown = collectShownSpawners()
        if (shown.isEmpty()) return@handler

        val font = mc.font
        val graphics = event.context
        val maxRange = range.toDouble()
        val guiWidth = graphics.guiWidth()
        val guiHeight = graphics.guiHeight()

        for (i in shown.size - 1 downTo 0) {
            val spawner = shown[i]
            val anchor = Vec3(
                spawner.pos.x + 0.5,
                spawner.pos.y + LABEL_HEIGHT,
                spawner.pos.z + 0.5,
            )
            val screen = WorldToScreen.calculateScreenPos(anchor) ?: continue
            val text = formatLabel(
                mobName = spawner.mobName,
                distanceMeters = spawner.distance.roundToInt(),
                activationRange = spawner.activationRange,
                inside = spawner.inside,
                showActivation = activationRadius,
            )

            val textWidth = font.width(text)
            val textX = screen.x.roundToInt() - textWidth / 2
            val textY = screen.y.roundToInt() - font.lineHeight - PILL_PAD_Y
            if (textX + textWidth < -PILL_PAD_X || textX > guiWidth + PILL_PAD_X ||
                textY + font.lineHeight < -PILL_PAD_Y || textY > guiHeight + PILL_PAD_Y
            ) {
                continue
            }

            val fadeFactor = computeFade(spawner.distance, maxRange)
            val bgAlpha = (PILL_BG_ALPHA * fadeFactor).roundToInt().coerceIn(0, 255)
            if (bgAlpha < MIN_VISIBLE_ALPHA) continue

            val accent = if (spawner.inside) activeColor.argb else ringColor.argb
            val borderArgb = AnubisGlyphRenderer.withAlpha(accent, fadeFactor)
            val textAlpha = (255 * fadeFactor).roundToInt().coerceIn(MIN_VISIBLE_ALPHA, 255)
            val textArgb = if (spawner.inside) {
                ARGB.color(textAlpha, ARGB.red(accent), ARGB.green(accent), ARGB.blue(accent))
            } else {
                ARGB.color(textAlpha, 240, 244, 248)
            }

            val left = textX - PILL_PAD_X
            val top = textY - PILL_PAD_Y
            val width = textWidth + PILL_PAD_X * 2
            val height = font.lineHeight + PILL_PAD_Y * 2
            graphics.fill(left, top, left + width, top + height, ARGB.color(bgAlpha, 14, 16, 22))
            graphics.drawBorder(left, top, width, height, borderArgb)
            graphics.text(font, text, textX, textY, textArgb, true)
        }
    }

    private fun collectShownSpawners(): List<ShownSpawner> {
        val currentWorld = mc.level ?: return emptyList()
        val currentPlayer = mc.player ?: return emptyList()
        val playerPos = currentPlayer.position()
        val maxRange = range.toDouble()
        val maxRangeSq = maxRange * maxRange

        val collected = ArrayList<ShownSpawner>()
        for (mutablePos in SpawnerTracker.allPositions()) {
            val dx = mutablePos.x + 0.5 - playerPos.x
            val dy = mutablePos.y + 0.5 - playerPos.y
            val dz = mutablePos.z + 0.5 - playerPos.z
            val distSq = dx * dx + dy * dy + dz * dz
            if (distSq > maxRangeSq) continue

            val pos = mutablePos.immutable()
            val blockEntity = currentWorld.getBlockEntity(pos) as? SpawnerBlockEntity ?: continue
            val spawner = blockEntity.spawner
            val activation = spawner.requiredPlayerRange
            val mobName = resolveMobName(blockEntity)
            val inside = isInsideActivationRadius(distSq, activation)
            collected.add(ShownSpawner(pos, sqrt(distSq), mobName, activation, inside))
        }

        collected.sortBy { it.distance }
        return if (collected.size > MAX_LABELS) collected.subList(0, MAX_LABELS) else collected
    }

    private fun resolveMobName(spawnerEntity: SpawnerBlockEntity): String? {
        val spawnData = spawnerEntity.spawner.nextSpawnData ?: return null
        val id = spawnData.entityToSpawn.getStringOr("id", "")
        if (id.isEmpty()) return null
        val identifier = Identifier.tryParse(id) ?: return null
        val entityType = BuiltInRegistries.ENTITY_TYPE.getOptional(identifier).orElse(null) ?: return null
        return entityType.description.string
    }

    private fun net.ccbluex.liquidbounce.render.WorldRenderEnvironment.drawRing(
        center: Vec3,
        radius: Double,
        argb: Int,
    ) {
        withPositionRelativeToCamera(center) {
            drawCustomMesh(ClientRenderPipelines.lines(noDepthTest = true)) { pose ->
                var prevX = radius.toFloat()
                var prevZ = 0f
                for (i in 1..RING_SEGMENTS) {
                    val angle = 2.0 * PI * i / RING_SEGMENTS
                    val nextX = (cos(angle) * radius).toFloat()
                    val nextZ = (sin(angle) * radius).toFloat()
                    addVertex(pose, prevX, 0f, prevZ).setColor(argb)
                    addVertex(pose, nextX, 0f, nextZ).setColor(argb)
                    prevX = nextX
                    prevZ = nextZ
                }
            }
        }
    }

    private fun computeFade(distance: Double, maxRange: Double): Float {
        if (maxRange <= 0.0) return 0f
        return ((maxRange - distance) / (maxRange * FADE_SHARE)).toFloat().coerceIn(0f, 1f)
    }

    fun isInsideActivationRadius(distanceSq: Double, requiredPlayerRange: Int): Boolean =
        requiredPlayerRange < 0 || distanceSq < requiredPlayerRange.toDouble() * requiredPlayerRange.toDouble()

    fun formatLabel(
        mobName: String?,
        distanceMeters: Int,
        activationRange: Int,
        @Suppress("UNUSED_PARAMETER") inside: Boolean,
        showActivation: Boolean,
    ): String {
        val baseName = mobName?.takeIf { it.isNotBlank() } ?: "Spawner"
        val base = "$baseName · ${distanceMeters}m"
        return if (showActivation && activationRange > 0) "$base (${activationRange}m)" else base
    }
}
