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

/**
 * Module AutoSign
 *
 * Native rewrite of Wurst's AutoSign hack: remembers the text of the first sign
 * you edit and automatically fills every newly placed sign with it.
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.ScreenEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen

object ModuleAutoSign : ClientModule("AutoSign", ModuleCategories.WORLD) {

    private var signText: Array<String>? = null
    private var editingScreen: AbstractSignEditScreen? = null

    override fun onDisabled() {
        signText = null
        editingScreen = null
    }

    @Suppress("unused")
    private val screenHandler = handler<ScreenEvent> { event ->
        val screen = event.screen
        if (screen is AbstractSignEditScreen) {
            editingScreen = screen
            return@handler
        }

        // vanilla saves the sign when the editor closes; remember the first text while enabled
        val previous = editingScreen ?: return@handler
        editingScreen = null
        if (signText == null) {
            if (previous.messages.any { it.isNotBlank() }) {
                signText = previous.messages.copyOf()
            }
        }
    }

    @Suppress("unused")
    private val tick = tickHandler {
        val screen = mc.gui.screen() as? AbstractSignEditScreen ?: return@tickHandler
        val text = signText ?: return@tickHandler

        text.copyInto(screen.messages)
        screen.onDone()
    }
}
