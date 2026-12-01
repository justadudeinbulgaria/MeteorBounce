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
import net.ccbluex.liquidbounce.event.events.BaritoneTaskEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent.Severity
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.utils.client.notification

/** Shows a notification for every Baritone task transition. */
object BaritoneNotifier : EventListener {

    data class Message(val title: String, val text: String, val severity: Severity)

    /** Turned off by the Baritone module's Notifications setting */
    @Volatile
    var enabled = true

    fun messageFor(transition: BaritoneTransition, status: BaritoneStatus): Message = when (transition) {
        BaritoneTransition.STARTED -> Message(TITLE, status.headline(), Severity.INFO)
        BaritoneTransition.GOAL_REACHED -> Message(TITLE, "Goal reached", Severity.SUCCESS)
        BaritoneTransition.FAILED -> Message(TITLE, status.detail() ?: "Task failed", Severity.ERROR)
        BaritoneTransition.PAUSED -> Message(TITLE, status.detail() ?: "Paused", Severity.INFO)
        BaritoneTransition.RESUMED -> Message(TITLE, "Resumed", Severity.INFO)
        BaritoneTransition.CANCELLED -> Message(TITLE, "Stopped", Severity.INFO)
    }

    private const val TITLE = "Baritone"

    @Suppress("unused")
    private val taskHandler = handler<BaritoneTaskEvent> { event ->
        if (!enabled) return@handler
        val message = messageFor(event.transition, event.status)
        notification(message.title, message.text, message.severity)
    }
}
