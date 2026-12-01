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

import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCardStyle
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.ccbluex.liquidbounce.utils.render.Alignment

/**
 * A native HUD card drawn with [HudCard]. The base class decides whether and where the card is
 * drawn (enabled, SmartVisuals, F3, [isRelevant], auto-stack) and applies the fade; subclasses
 * only describe their content in [content].
 */
abstract class CardHudComponent(
    name: String,
    enabled: Boolean,
    alignment: Alignment,
    description: String,
    cardWidth: Float,
    private val defaultHeight: Float,
) : NativeHudComponent(name, enabled, alignment, description = description) {

    /** A built-in card whose name, default state, place and size come from [HudDefaults] */
    constructor(defaults: HudDefaults.Spec, description: String) : this(
        defaults.name, defaults.enabled, defaults.alignment(), description, defaults.width, defaults.height,
    )

    class CustomColors(parent: EventListener) : ToggleableValueGroup(parent, "CustomColors", enabled = false) {
        val background by color("Background", Color4b(16, 18, 26, 228))
        val accent by color("Accent", Color4b(134, 65, 217, 200))
    }

    /** Overrides the shared card colours from HUD › NativeCards for this card only */
    private val customColors = tree(CustomColors(this))

    private var measuredHeight: Float? = null

    /** Card width in GUI pixels; cards whose width follows their content override it */
    protected open val cardWidth: Float = cardWidth

    override val guiScaledWidth: Float
        get() = cardWidth

    override val guiScaledHeight: Float
        get() = measuredHeight ?: defaultHeight

    /** False hides the card for now, e.g. the elytra card without an elytra */
    protected open val isRelevant: Boolean
        get() = true

    /** Adds the card's rows; return false to draw nothing this frame */
    protected abstract fun HudCard.content(): Boolean

    fun cardStyle(): HudCardStyle {
        val shared = ModuleHud.NativeCards
        val custom = customColors.takeIf { it.enabled }
        return HudCardStyle(
            background = custom?.background ?: shared.background,
            accent = custom?.accent ?: shared.accent,
            radius = shared.cornerRadius,
            showTitles = shared.showTitles,
        )
    }

    @Suppress("unused")
    private val cardRenderHandler = handler<OverlayRenderEvent>(priority = EventPriorityConvention.MODEL_STATE) { event ->
        if (!shouldRender() || !isRelevant) return@handler
        val opacity = dynamicOpacity.coerceIn(0f, 1f)
        if (opacity <= 0.005f) return@handler

        val card = HudCard(mc.font, cardStyle(), opacity, cardWidth)
        if (!card.content()) return@handler

        val height = card.measuredHeight
        val bounds = placedBounds(cardWidth, height)
        card.draw(event.context, bounds.xMin, bounds.yMin)
        measuredHeight = height
        markDrawn(bounds)
    }
}
