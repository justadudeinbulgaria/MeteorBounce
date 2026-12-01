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

package net.ccbluex.liquidbounce.frankenstein.smart.automation

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.SmartAutomationEvent
import net.ccbluex.liquidbounce.event.handler

/**
 * Sends the automation state to the web UI when it changed, at most four times a second. Always
 * listening: the master module's own handlers stop with the master, and "master off" still has to
 * go out.
 */
internal object SmartAutomationPublisher : EventListener {

    private val throttle = ChangeThrottle<SmartAutomationView>()

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val view = SmartAutomation.view()
        if (throttle.offer(view, System.currentTimeMillis())) {
            EventManager.callEvent(SmartAutomationEvent(view))
        }
    }
}
