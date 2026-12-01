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

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FlaggableModulesTest {

    @Test
    fun `movement and timer claimants, watchdog names and physics mutators are flaggable`() {
        for (name in listOf("Speed", "Timer", "HoleSnap", "Jesus", "NoSlow", "Blink", "Phase", "TickBase")) {
            assertTrue(FlaggableModules.isFlaggable(name), name)
        }
    }

    @Test
    fun `engine suffixed names are flaggable`() {
        assertTrue(FlaggableModules.isFlaggable("Speed - Meteor"))
        assertTrue(FlaggableModules.isFlaggable("Elytra Fly - Wurst"))
    }

    @Test
    fun `combat and utility modules are not flaggable`() {
        for (name in listOf("KillAura", "AutoTotem", "Auto Tool - Meteor", "Surround")) {
            assertFalse(FlaggableModules.isFlaggable(name), name)
        }
    }
}
