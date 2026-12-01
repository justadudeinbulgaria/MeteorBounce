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
package net.ccbluex.liquidbounce.integration.theme.component.hud

import net.ccbluex.liquidbounce.render.engine.type.BoundingBox2f
import net.ccbluex.liquidbounce.utils.render.Alignment.ScreenAxisX
import net.ccbluex.liquidbounce.utils.render.Alignment.ScreenAxisY
import kotlin.math.roundToInt

/**
 * Where a HUD element sits on screen. Offsets are in the web HUD's layout units (GUI pixels at
 * GUI scale 2), which is how the HUD editor stores them; sizes and results are GUI pixels.
 */
object HudGeometry {

    /** Layout units per GUI pixel */
    const val LAYOUT_SCALE = 2f

    @Suppress("LongParameterList")
    fun bounds(
        horizontal: ScreenAxisX,
        horizontalOffset: Int,
        vertical: ScreenAxisY,
        verticalOffset: Int,
        width: Float,
        height: Float,
        screenW: Float,
        screenH: Float,
    ): BoundingBox2f {
        val dx = horizontalOffset / LAYOUT_SCALE
        val dy = verticalOffset / LAYOUT_SCALE
        val x = when (horizontal) {
            ScreenAxisX.LEFT -> dx
            ScreenAxisX.CENTER_TRANSLATED -> screenW / 2f - width / 2f + dx
            ScreenAxisX.RIGHT -> screenW - width - dx
            ScreenAxisX.CENTER -> screenW / 2f + dx
        }
        val y = when (vertical) {
            ScreenAxisY.TOP -> dy
            ScreenAxisY.CENTER_TRANSLATED -> screenH / 2f - height / 2f + dy
            ScreenAxisY.BOTTOM -> screenH - height - dy
            ScreenAxisY.CENTER -> screenH / 2f + dy
        }
        return BoundingBox2f(x, y, x + width, y + height)
    }

    /** The layout-unit offsets that put a card of [rect]'s size at [rect] for the given anchors */
    fun offsetsFor(
        rect: BoundingBox2f,
        horizontal: ScreenAxisX,
        vertical: ScreenAxisY,
        screenW: Float,
        screenH: Float,
    ): Pair<Int, Int> {
        val dx = when (horizontal) {
            ScreenAxisX.LEFT -> rect.xMin
            ScreenAxisX.CENTER_TRANSLATED -> rect.xMin - (screenW / 2f - rect.width / 2f)
            ScreenAxisX.RIGHT -> screenW - rect.width - rect.xMin
            ScreenAxisX.CENTER -> rect.xMin - screenW / 2f
        }
        val dy = when (vertical) {
            ScreenAxisY.TOP -> rect.yMin
            ScreenAxisY.CENTER_TRANSLATED -> rect.yMin - (screenH / 2f - rect.height / 2f)
            ScreenAxisY.BOTTOM -> screenH - rect.height - rect.yMin
            ScreenAxisY.CENTER -> rect.yMin - screenH / 2f
        }
        return (dx * LAYOUT_SCALE).roundToInt() to (dy * LAYOUT_SCALE).roundToInt()
    }

    /** [rect] moved inside the screen (sizes kept) */
    fun clamp(rect: BoundingBox2f, screenW: Float, screenH: Float): BoundingBox2f {
        val x = rect.xMin.coerceIn(0f, (screenW - rect.width).coerceAtLeast(0f))
        val y = rect.yMin.coerceIn(0f, (screenH - rect.height).coerceAtLeast(0f))
        return BoundingBox2f(x, y, x + rect.width, y + rect.height)
    }
}
