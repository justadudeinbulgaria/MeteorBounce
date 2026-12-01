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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironment
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB

/**
 * Outlines of the zones that apply here, within [RANGE] blocks (Baritone › ShowZones): evaluated
 * zones by severity (low yellow, medium orange, high red), your own zones in the accent colour.
 * Spheres are drawn as their bounding box.
 */
internal object ZoneRenderer : EventListener {

    private const val RANGE = 128
    private const val REFRESH_TICKS = 10

    private val low = Color4b(250, 204, 21)
    private val medium = Color4b(249, 115, 22)
    private val high = Color4b(239, 68, 68)

    private var shown: List<Zone> = emptyList()
    private var ticks = 0

    private val visible: Boolean
        get() = !SelfDestruct.isDestructed && ModuleBaritone.enabled && ModuleBaritone.showZones

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player
        if (!visible || player == null) {
            shown = emptyList()
            return@handler
        }
        if (ticks++ % REFRESH_TICKS != 0) return@handler
        val feet = player.blockPosition()
        shown = RulesService.rulesWithEvaluation().zones.filter { z ->
            z.enabled && z.dimension == RulesService.dimension &&
                feet.x in z.minX - RANGE..z.maxX + RANGE && feet.z in z.minZ - RANGE..z.maxZ + RANGE
        }
    }

    /** Evaluated zones by severity; your own zones in the accent colour (forbidden ones red) */
    internal fun colourOf(zone: Zone): Color4b = when (zone.severity) {
        Severity.LOW -> low
        Severity.MEDIUM -> medium
        Severity.HIGH -> high
        null -> if (zone.mode == ZoneMode.FORBID) high else ModuleBaritone.markerColour
    }

    @Suppress("unused")
    private val renderHandler = handler<WorldRenderEvent> { event ->
        val zones = shown
        if (!visible || zones.isEmpty()) return@handler
        event.renderEnvironment {
            for (zone in zones) {
                val colour = colourOf(zone)
                withPositionRelativeToCamera(BlockPos(zone.minX, zone.minY, zone.minZ)) {
                    drawBox(
                        AABB(0.0, 0.0, 0.0,
                            (zone.maxX - zone.minX + 1).toDouble(), (zone.maxY - zone.minY + 1).toDouble(),
                            (zone.maxZ - zone.minZ + 1).toDouble()),
                        faceColor = colour.with(a = 28),
                        outlineColor = colour.with(a = 200),
                        noDepthTest = false,
                    )
                }
            }
        }
    }
}
