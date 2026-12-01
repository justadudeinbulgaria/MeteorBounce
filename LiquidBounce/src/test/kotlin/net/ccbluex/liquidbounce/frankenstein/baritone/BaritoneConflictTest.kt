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

import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor.Conflict
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor.Resource
import net.ccbluex.liquidbounce.frankenstein.smart.baritoneConflicts
import kotlin.test.Test
import kotlin.test.assertEquals

class BaritoneConflictTest {

    @Test
    fun `an active Baritone conflicts with movement modules`() = assertEquals(
        listOf(Conflict(Resource.MOVEMENT, listOf("Baritone", "Flight"))),
        baritoneConflicts(baritoneActive = true, listOf("Flight"))
    )

    @Test
    fun `several modules are listed in one conflict`() = assertEquals(
        listOf(Conflict(Resource.MOVEMENT, listOf("Baritone", "Freecam - Meteor", "Scaffold"))),
        baritoneConflicts(baritoneActive = true, listOf("Scaffold", "Freecam - Meteor"))
    )

    @Test
    fun `an idle Baritone conflicts with nothing`() =
        assertEquals(emptyList(), baritoneConflicts(baritoneActive = false, listOf("Flight")))

    @Test
    fun `no movement modules, no conflict`() =
        assertEquals(emptyList(), baritoneConflicts(baritoneActive = true, emptyList()))
}
