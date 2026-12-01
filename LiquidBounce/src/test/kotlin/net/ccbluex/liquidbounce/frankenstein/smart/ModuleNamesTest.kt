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

package net.ccbluex.liquidbounce.frankenstein.smart

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModuleNamesTest {

    @Test
    fun `names from every engine share one base name`() {
        assertEquals("autotool", moduleBaseName("Auto Tool - Meteor"))
        assertEquals("autotool", moduleBaseName("AutoTool - Wurst"))
        assertEquals("autotool", moduleBaseName("AutoTool"))
        assertEquals("tpaura", moduleBaseName("TP-Aura - Wurst"))
    }

    @Test
    fun `only a trailing engine suffix is removed`() {
        assertEquals("meteorshower", moduleBaseName("Meteor Shower"))
    }

    @Test
    fun `a module bound in both systems toggles twice`() {
        val doubleBound = ConflictMonitor.KeybindConflict("K", listOf("Speed - Meteor", "Speed - Meteor (Meteor bind)"))
        assertTrue(doubleBound.togglesTwice)

        val differentModules = ConflictMonitor.KeybindConflict("J", listOf("Fly", "FullBright"))
        assertFalse(differentModules.togglesTwice)
    }
}
