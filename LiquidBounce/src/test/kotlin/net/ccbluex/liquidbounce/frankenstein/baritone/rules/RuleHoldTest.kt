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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuleHoldTest {

    @Test
    fun `a rule's pause or stop is named, other pauses are not`() {
        assertNull(RuleHold.text(listOf("user", "KillAura"), null))
        assertEquals("Paused by rule: Low health", RuleHold.text(listOf("KillAura", "rule: Low health"), null))
        assertEquals("Stopped by rule: Halt", RuleHold.text(emptyList(), "Halt"))
        assertEquals("Stopped by rule: Halt", RuleHold.text(listOf("rule: Low health"), "Halt"))
    }

    @Test
    fun `the reason screen is reopened through the game's own screens until it stays`() {
        val watch = ReasonWatch(settleTicks = 3)
        watch.start()
        assertTrue(watch.tick(shown = false, nowMs = 0, lastActionMs = -1))
        assertFalse(watch.tick(shown = true, nowMs = 50, lastActionMs = -1))
        // The game replaced it (disconnected, title screen): open it again
        assertTrue(watch.tick(shown = false, nowMs = 100, lastActionMs = -1))
        repeat(3) { assertFalse(watch.tick(shown = true, nowMs = 150L + it * 50, lastActionMs = -1)) }
        assertFalse(watch.active)
    }

    @Test
    fun `closing the reason screen yourself is final, even within the first two seconds`() {
        val watch = ReasonWatch(settleTicks = 40)
        watch.start()
        watch.tick(shown = false, nowMs = 0, lastActionMs = -1)
        watch.tick(shown = true, nowMs = 50, lastActionMs = -1)
        // A click on "Back to server list" (or Escape), then another screen
        assertFalse(watch.tick(shown = false, nowMs = 100, lastActionMs = 80))
        assertFalse(watch.active)
    }
}
