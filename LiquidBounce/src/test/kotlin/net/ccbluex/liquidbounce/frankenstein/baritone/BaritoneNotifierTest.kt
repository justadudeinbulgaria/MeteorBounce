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

import net.ccbluex.liquidbounce.event.events.NotificationEvent.Severity
import kotlin.test.Test
import kotlin.test.assertEquals

class BaritoneNotifierTest {

    private val idle = BaritoneStatus.IDLE.copy(available = true, source = BaritoneStatus.Source.BUNDLED)

    @Test
    fun `started shows the headline`() {
        val status = idle.copy(process = BaritoneProcess.GOTO, goalText = "10 64 10")
        assertEquals(
            BaritoneNotifier.Message("Baritone", "Going to 10 64 10", Severity.INFO),
            BaritoneNotifier.messageFor(BaritoneTransition.STARTED, status)
        )
    }

    @Test
    fun `goal reached is a success`() = assertEquals(
        BaritoneNotifier.Message("Baritone", "Goal reached", Severity.SUCCESS),
        BaritoneNotifier.messageFor(BaritoneTransition.GOAL_REACHED, idle)
    )

    @Test
    fun `failure shows the reason`() = assertEquals(
        BaritoneNotifier.Message("Baritone", "Failed: No path found", Severity.ERROR),
        BaritoneNotifier.messageFor(BaritoneTransition.FAILED, idle.copy(lastFailure = "No path found"))
    )

    @Test
    fun `paused names the owner`() {
        val status = idle.copy(process = BaritoneProcess.GOTO, pausedBy = listOf("KillAura"))
        assertEquals(
            BaritoneNotifier.Message("Baritone", "Paused by KillAura", Severity.INFO),
            BaritoneNotifier.messageFor(BaritoneTransition.PAUSED, status)
        )
    }

    @Test
    fun `resumed and cancelled`() {
        assertEquals("Resumed", BaritoneNotifier.messageFor(BaritoneTransition.RESUMED, idle).text)
        assertEquals("Stopped", BaritoneNotifier.messageFor(BaritoneTransition.CANCELLED, idle).text)
    }
}
