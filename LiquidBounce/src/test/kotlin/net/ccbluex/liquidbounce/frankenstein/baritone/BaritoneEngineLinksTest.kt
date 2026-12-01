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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BaritoneEngineLinksTest {

    @Test
    fun `a Meteor module driving Baritone is named with its engine`() {
        assertEquals("Meteor InfinityMiner", inferExternalOwner(listOf("KillAura", "Infinity Miner - Meteor")))
        assertEquals("Meteor InfinityMiner", inferExternalOwner(listOf("InfinityMiner - Meteor")))
    }

    @Test
    fun `Wurst LootRunner`() {
        assertEquals("Wurst LootRunner", inferExternalOwner(listOf("LootRunner - Wurst")))
    }

    @Test
    fun `modules that never drive Baritone are ignored`() {
        assertNull(inferExternalOwner(listOf("KillAura", "Excavator")))
    }

    @Test
    fun `the first listed driver wins`() {
        assertEquals(
            "Meteor Excavator",
            inferExternalOwner(listOf("StashFinder - Meteor", "Excavator - Meteor"))
        )
    }

    @Test
    fun `drivers to stop when the user takes over`() {
        assertEquals(
            listOf("Infinity Miner - Meteor", "LootRunner - Wurst"),
            externalDrivers(listOf("KillAura", "Infinity Miner - Meteor", "LootRunner - Wurst", "Excavator"))
        )
        assertEquals(emptyList(), externalDrivers(listOf("KillAura", "Scaffold")))
    }

    @Test
    fun `Wurst combat modules and non-pausing Meteor crystal modules are inspected while Meteor KillAura stays owned by Meteor`() {
        assertTrue(shouldEngineLinkInspect("Killaura - Wurst"))
        assertTrue(shouldEngineLinkInspect("KillauraLegit - Wurst"))
        assertTrue(shouldEngineLinkInspect("CrystalAura - Wurst"))
        assertTrue(shouldEngineLinkInspect("CrystalAura - Meteor"))
        assertTrue(shouldEngineLinkInspect("AnchorAura - Meteor"))
        assertTrue(shouldEngineLinkInspect("BedAura - Meteor"))
        assertFalse(shouldEngineLinkInspect("KillAura - Meteor"))
        assertFalse(shouldEngineLinkInspect("BowAimbot - Meteor"))
    }

    @Test
    fun `eating pause runs for LiquidBounce and Wurst AutoEat but defers to Meteor AutoEat`() {
        assertTrue(shouldAwarenessHandleEating(listOf("SmartEat")))
        assertTrue(shouldAwarenessHandleEating(listOf("AutoEat - Wurst")))
        assertFalse(shouldAwarenessHandleEating(listOf("AutoEat - Meteor")))
        assertFalse(shouldAwarenessHandleEating(listOf("AutoEat - Wurst", "AutoEat - Meteor")))
        assertFalse(shouldAwarenessHandleEating(emptyList()))
    }
}
