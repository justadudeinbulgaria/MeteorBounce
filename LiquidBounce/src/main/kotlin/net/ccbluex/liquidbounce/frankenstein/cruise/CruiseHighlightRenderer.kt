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
package net.ccbluex.liquidbounce.frankenstein.cruise

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone.CruiseSettings
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Zone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneRenderer
import net.ccbluex.liquidbounce.render.WorldRenderEnvironment
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironment
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.interpolateCurrentPosition
import net.ccbluex.liquidbounce.utils.render.WorldToScreen
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.AABB

/**
 * Runs the highlight scan while a cruise is on and draws what it found: an outline per player, hostile
 * mob and incoming projectile, the hazard zones, and a name with the distance over each player. It is
 * cruise's own drawing; the ESP module and its settings are not involved.
 */
internal object CruiseHighlightRenderer : EventListener {

    private const val SCAN_TICKS = 5
    private const val OUTLINE_ALPHA = 220
    private const val ZONE_FACE_ALPHA = 28
    private const val ZONE_OUTLINE_ALPHA = 200
    private const val EXPAND = 0.05
    private const val PROJECTILE_HALF = 0.2
    private const val LABEL_LIFT = 0.5
    private const val LABEL_BACKGROUND = 0x90000000.toInt()
    private const val OPAQUE = 0xFF000000.toInt()

    private val playerColour = Color4b(96, 165, 250)
    private val threatColour = Color4b(248, 113, 113)
    private val hostileColour = Color4b(251, 191, 36)

    private var ticks = 0

    private val active: Boolean
        get() = !SelfDestruct.isDestructed && CruiseController.phase != CruisePhase.OFF && CruiseSettings.highlights

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (!active) {
            ticks = 0
            CruiseHighlights.clear()
            return@handler
        }
        if (ticks++ % SCAN_TICKS == 0) {
            CruiseHighlights.scan()
        }
    }

    @Suppress("unused")
    private val worldHandler = handler<WorldRenderEvent> { event ->
        val marks = CruiseHighlights.marks
        // With ShowZones on the zone renderer already draws these boxes
        val zones = if (ModuleBaritone.showZones) emptyList() else CruiseHighlights.zones
        val level = mc.level
        if (!active || level == null || marks.isEmpty() && zones.isEmpty()) return@handler
        event.renderEnvironment {
            for (zone in zones) {
                drawZone(zone)
            }
            for (mark in marks) {
                val entity = level.getEntity(mark.entityId) ?: continue
                withPositionRelativeToCamera(entity.interpolateCurrentPosition(event.partialTicks)) {
                    drawBox(boxOf(entity, mark.tone), null, colourOf(mark.tone).with(a = OUTLINE_ALPHA), noDepthTest = true)
                }
            }
        }
    }

    @Suppress("unused")
    private val overlayHandler = handler<OverlayRenderEvent> { event ->
        val level = mc.level
        if (!active || level == null) return@handler
        val font = mc.font
        for (mark in CruiseHighlights.marks) {
            val text = mark.label ?: continue
            val entity = level.getEntity(mark.entityId) ?: continue
            val head = entity.interpolateCurrentPosition(event.tickDelta).add(0.0, entity.bbHeight + LABEL_LIFT, 0.0)
            val screen = WorldToScreen.calculateScreenPos(head) ?: continue
            val x = screen.x.toInt() - font.width(text) / 2
            val y = screen.y.toInt()
            event.context.fill(x - 3, y - 2, x + font.width(text) + 3, y + font.lineHeight, LABEL_BACKGROUND)
            event.context.text(font, text, x, y, colourOf(mark.tone).argb or OPAQUE)
        }
    }

    private fun colourOf(tone: HighlightTone): Color4b = when (tone) {
        HighlightTone.PLAYER -> playerColour
        HighlightTone.THREAT_PLAYER, HighlightTone.PROJECTILE -> threatColour
        HighlightTone.HOSTILE -> hostileColour
    }

    /** The entity's box around its feet position; a projectile gets a small marker box. */
    private fun boxOf(entity: Entity, tone: HighlightTone): AABB {
        if (tone == HighlightTone.PROJECTILE) {
            return AABB(-PROJECTILE_HALF, 0.0, -PROJECTILE_HALF, PROJECTILE_HALF, 2 * PROJECTILE_HALF, PROJECTILE_HALF)
        }
        val half = entity.bbWidth / 2.0
        return AABB(-half, 0.0, -half, half, entity.bbHeight.toDouble(), half).inflate(EXPAND)
    }

    private fun WorldRenderEnvironment.drawZone(zone: Zone) {
        val colour = ZoneRenderer.colourOf(zone)
        withPositionRelativeToCamera(BlockPos(zone.minX, zone.minY, zone.minZ)) {
            drawBox(
                AABB(
                    0.0, 0.0, 0.0,
                    (zone.maxX - zone.minX + 1).toDouble(), (zone.maxY - zone.minY + 1).toDouble(),
                    (zone.maxZ - zone.minZ + 1).toDouble(),
                ),
                faceColor = colour.with(a = ZONE_FACE_ALPHA),
                outlineColor = colour.with(a = ZONE_OUTLINE_ALPHA),
                noDepthTest = false,
            )
        }
    }
}
