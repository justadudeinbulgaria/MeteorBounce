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

package net.ccbluex.liquidbounce.frankenstein.baritone

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.renderEnvironment
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.render.WorldToScreen
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.roundToInt

/** A beam up from Baritone's goal and a label with the distance, in the accent colour. */
object BaritoneGoalRenderer : EventListener {

    private const val LABEL_LIFT = 1.4

    private val visible: Boolean
        get() = !SelfDestruct.isDestructed && ModuleBaritone.enabled && ModuleBaritone.goalMarker &&
            BaritoneService.status.isActive

    @Suppress("unused")
    private val worldHandler = handler<WorldRenderEvent> { event ->
        if (!visible) return@handler
        val goal = BaritoneService.status.goal ?: return@handler
        val level = mc.level ?: return@handler
        val colour = ModuleBaritone.markerColour
        val height = (level.maxY - goal.y).coerceAtLeast(1).toDouble()

        event.renderEnvironment {
            withPositionRelativeToCamera(goal) {
                drawBox(
                    AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0),
                    faceColor = colour.with(a = 60),
                    outlineColor = colour.with(a = 230),
                    noDepthTest = true
                )
                drawBox(
                    AABB(0.35, 1.0, 0.35, 0.65, height, 0.65),
                    faceColor = colour.with(a = 35),
                    outlineColor = null,
                    noDepthTest = false
                )
            }
        }
    }

    @Suppress("unused")
    private val overlayHandler = handler<OverlayRenderEvent> { event ->
        if (!visible) return@handler
        val status = BaritoneService.status
        val goal = status.goal ?: return@handler
        val screen = WorldToScreen.calculateScreenPos(Vec3(goal.x + 0.5, goal.y + LABEL_LIFT, goal.z + 0.5))
            ?: return@handler

        val text = buildString {
            append(status.goalText ?: "Goal")
            status.distance?.let { append(" · ${it.roundToInt()} m") }
        }
        val font = mc.font
        val x = screen.x.toInt() - font.width(text) / 2
        val y = screen.y.toInt()
        event.context.fill(x - 3, y - 2, x + font.width(text) + 3, y + font.lineHeight, 0x90000000.toInt())
        event.context.text(font, text, x, y, ModuleBaritone.markerColour.argb or 0xFF000000.toInt())
    }
}
