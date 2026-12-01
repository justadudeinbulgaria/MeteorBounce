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
 * Module AutoReconnect
 *
 * Native rewrite of Wurst's AutoReconnect hack: automatically reconnects
 * to the last server after being disconnected.
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.ScreenEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.minecraft.client.gui.screens.DisconnectedScreen

object ModuleAutoReconnect : ClientModule("AutoReconnect", ModuleCategories.MISC) {

    private val waitTime by float("WaitTime", 5f, 0f..60f, "s")

    private var disconnectedAt = -1L

    override fun onDisabled() {
        disconnectedAt = -1L
    }

    @Suppress("unused")
    private val screenHandler = handler<ScreenEvent> { event ->
        disconnectedAt = if (event.screen is DisconnectedScreen) System.currentTimeMillis() else -1L
    }

    @Suppress("unused")
    private val tick = tickHandler {
        if (disconnectedAt < 0) {
            return@tickHandler
        }

        if (System.currentTimeMillis() - disconnectedAt < (waitTime * 1000).toLong()) {
            return@tickHandler
        }

        disconnectedAt = -1L

        // ServerObserver keeps the last server even after disconnecting
        if (ServerObserver.serverInfo != null) {
            ServerObserver.reconnect()
        }
    }
}
