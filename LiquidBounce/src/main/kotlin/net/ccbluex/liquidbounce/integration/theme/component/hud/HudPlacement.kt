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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.integration.theme.component.HudComponentManager
import net.ccbluex.liquidbounce.integration.theme.component.components.NativeHudComponent
import net.ccbluex.liquidbounce.render.engine.type.BoundingBox2f
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.ccbluex.liquidbounce.utils.render.Alignment

/**
 * Auto-stack for native HUD cards: once per frame, before cards draw, it lays out the cards that
 * were drawn last frame (sizes from that frame) with [HudLayout] and hands each card its slot.
 */
internal object HudPlacement : EventListener {

    private var slots: Map<Any, BoundingBox2f> = emptyMap()

    fun slotOf(component: NativeHudComponent): BoundingBox2f? = slots[component]

    @Suppress("unused")
    private val layoutHandler = handler<OverlayRenderEvent>(priority = EventPriorityConvention.FIRST_PRIORITY) {
        val drawn = HudComponentManager.nativeComponentList.mapNotNull { component ->
            component.takeDrawnSize()?.let { size -> component to size }
        }
        if (!ModuleHud.NativeCards.autoStack || drawn.isEmpty()) {
            if (slots.isNotEmpty()) {
                slots = emptyMap()
                lastBoxes = emptyList()
                // Cards are back at their stored places: an open HUD editor shows them there
                if (ModuleHud.hudEditorSelected) {
                    HudComponentManager.updateComponents()
                }
            }
            return@handler
        }

        val boxes = drawn.map { (component, size) ->
            val alignment = component.alignment
            HudLayout.Box(
                key = component,
                group = alignment.horizontalAlignment to alignment.verticalAlignment,
                rect = component.getGuiScaledBounds(size.first, size.second),
                growsUp = alignment.verticalAlignment == Alignment.ScreenAxisY.BOTTOM,
                growsLeft = alignment.horizontalAlignment == Alignment.ScreenAxisX.RIGHT,
            )
        }
        val screen = mc.window.guiScaledWidth.toFloat() to mc.window.guiScaledHeight.toFloat()
        // Cards rarely move or resize: lay out again only when something changed
        if (boxes == lastBoxes && screen == lastScreen) return@handler
        lastBoxes = boxes
        lastScreen = screen
        slots = HudLayout.resolve(boxes, screen.first, screen.second)
        // The HUD editor shows native cards where they are drawn: tell it when that changed
        if (ModuleHud.hudEditorSelected) {
            HudComponentManager.updateComponents()
        }
    }

    private var lastBoxes: List<HudLayout.Box> = emptyList()
    private var lastScreen = 0f to 0f
}
