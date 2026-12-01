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

package net.ccbluex.liquidbounce.integration.theme.component.components

import net.ccbluex.liquidbounce.features.addon.AddonApi
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.frankenstein.modules.SmartRole
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudGeometry
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudPlacement
import net.ccbluex.liquidbounce.integration.theme.component.HudComponent
import net.ccbluex.liquidbounce.integration.theme.component.HudComponentTweak
import net.ccbluex.liquidbounce.render.engine.type.BoundingBox2f
import net.ccbluex.liquidbounce.utils.render.Alignment

@AddonApi
abstract class NativeHudComponent(
    name: String,
    enabled: Boolean,
    alignment: Alignment,
    tweaks: Array<HudComponentTweak> = emptyArray(),
    description: String = "",
) : HudComponent(name, enabled, alignment, tweaks, description) {

    /**
     * @see com.mojang.blaze3d.platform.Window.guiScaledWidth
     */
    abstract val guiScaledWidth: Float

    /**
     * @see com.mojang.blaze3d.platform.Window.guiScaledHeight
     */
    abstract val guiScaledHeight: Float

    /** Size in the web HUD's layout units, for the HUD editor */
    val width: Float get() = guiScaledWidth * HudGeometry.LAYOUT_SCALE

    val height: Float get() = guiScaledHeight * HudGeometry.LAYOUT_SCALE

    fun getGuiScaledBounds(
        width: Float = guiScaledWidth,
        height: Float = guiScaledHeight,
    ): BoundingBox2f {
        return HudGeometry.bounds(
            alignment.horizontalAlignment, alignment.horizontalOffset,
            alignment.verticalAlignment, alignment.verticalOffset,
            width, height, mc.window.guiScaledWidth.toFloat(), mc.window.guiScaledHeight.toFloat(),
        )
    }

    /**
     * Visibility check: [enabled], self-destruct, the F3 screen (HUD › NativeCards ›
     * HideWithDebugScreen) and [net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartVisuals] rules.
     */
    open fun shouldRender(): Boolean {
        if (!enabled || SelfDestruct.isDestructed) return false
        if (ModuleHud.NativeCards.hideWithDebugScreen && mc.debugOverlay.showDebugScreen()) return false
        return net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartVisuals.shouldRenderComponent(this)
    }

    /** Which SmartVisuals rule applies to this card; null for none */
    open val smartRole: SmartRole? = null

    /** Where the card was drawn this frame, for auto-stack; see [HudPlacement] */
    private var drawnSize: Pair<Float, Float>? = null

    /** Call after drawing, so auto-stack makes room for this card next frame */
    protected fun markDrawn(bounds: BoundingBox2f) {
        drawnSize = bounds.width to bounds.height
    }

    /** The size drawn since the last call, or null when the card was not drawn */
    internal fun takeDrawnSize(): Pair<Float, Float>? = drawnSize.also { drawnSize = null }

    /**
     * The alignment that reproduces where auto-stack draws this card, for the HUD editor; null when
     * the card sits at its stored place (or was not drawn).
     */
    internal fun placedAlignment(): Alignment? {
        val slot = HudPlacement.slotOf(this) ?: return null
        val (h, v) = HudGeometry.offsetsFor(
            slot, alignment.horizontalAlignment, alignment.verticalAlignment,
            mc.window.guiScaledWidth.toFloat(), mc.window.guiScaledHeight.toFloat(),
        )
        if (h == alignment.horizontalOffset && v == alignment.verticalOffset) return null
        return Alignment(alignment.horizontalAlignment, h, alignment.verticalAlignment, v)
    }

    /**
     * Bounds to draw at: the auto-stack slot when there is one (keeping the anchored edges when the
     * size changed), else the stored position; always inside the screen.
     */
    fun placedBounds(width: Float = guiScaledWidth, height: Float = guiScaledHeight): BoundingBox2f {
        val slot = HudPlacement.slotOf(this)
        val desired = getGuiScaledBounds(width, height)
        val x = when {
            slot == null -> desired.xMin
            alignment.horizontalAlignment == Alignment.ScreenAxisX.RIGHT -> slot.xMax - width
            else -> slot.xMin
        }
        val y = when {
            slot == null -> desired.yMin
            alignment.verticalAlignment == Alignment.ScreenAxisY.BOTTOM -> slot.yMax - height
            else -> slot.yMin
        }
        return HudGeometry.clamp(
            BoundingBox2f(x, y, x + width, y + height),
            mc.window.guiScaledWidth.toFloat(), mc.window.guiScaledHeight.toFloat(),
        )
    }

    /**
     * Dynamic opacity factor [0.0f..1.0f] smoothly animated by [net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartVisuals].
     */
    open val dynamicOpacity: Float
        get() = net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartVisuals.getComponentOpacity(this)

}
