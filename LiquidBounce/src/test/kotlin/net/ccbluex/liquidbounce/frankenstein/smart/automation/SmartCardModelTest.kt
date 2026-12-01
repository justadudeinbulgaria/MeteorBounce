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
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SmartCardModelTest {

    private fun view(
        master: Boolean = true,
        paused: Boolean = false,
        show: Boolean = true,
        unsafe: Boolean = false,
    ) = SmartAutomationView(master, unsafe, paused, show, "", "MINING", "NONE", emptyList(), emptyList(), emptyList())

    private fun action(seq: Long, lastAt: Long) = SmartAction(seq, "autoTool", "Action $seq", lastAt, lastAt, 1)

    @Test
    fun `hidden when the master is off and nothing happened lately`() {
        assertNull(smartCardModel(view(master = false), emptyList(), 100_000))
        assertNull(smartCardModel(view(master = false), listOf(action(1, 0)), 60_001))
        assertNotNull(smartCardModel(view(master = false), listOf(action(1, 0)), 60_000))
    }

    @Test
    fun `status reads on, off or paused`() {
        assertEquals("On", smartCardModel(view(), emptyList(), 0)!!.status)
        assertEquals("Automation paused", smartCardModel(view(paused = true), emptyList(), 0)!!.status)
        assertEquals("Off", smartCardModel(view(master = false), listOf(action(1, 0)), 1_000)!!.status)
        assertTrue(smartCardModel(view(unsafe = true), emptyList(), 0)!!.unsafe)
    }

    @Test
    fun `the four newest recent actions are listed with their age`() {
        val feed = (6L downTo 1L).map { action(it, it * 1_000) } // newest first
        val model = smartCardModel(view(), feed, 10_000)!!
        assertEquals(listOf("Action 6 · 4s", "Action 5 · 5s", "Action 4 · 6s", "Action 3 · 7s"), model.actions)
    }

    @Test
    fun `ShowActions off keeps the state and drops the list`() {
        val model = smartCardModel(view(show = false), listOf(action(1, 0)), 1_000)!!
        assertTrue(model.actions.isEmpty())
        assertEquals("MINING", model.activity)
    }

    @Test
    fun `ages are seconds, minutes, hours and never negative`() {
        assertEquals("0s", ageLabel(-5))
        assertEquals("59s", ageLabel(59_999))
        assertEquals("1m", ageLabel(60_000))
        assertEquals("2h", ageLabel(7_200_000))
    }

    @Test
    fun `a coalesced entry is aged from its latest repeat`() {
        val old = SmartAction(1, "fastPlace", "FastPlace on (building)", 0, 299_000, 60)
        assertEquals(listOf("FastPlace on (building) · 1s"), smartCardModel(view(), listOf(old), 300_000)!!.actions)
        assertNotNull(smartCardModel(view(master = false), listOf(old), 300_000))
    }

    @Test
    fun `an old entry that repeated a moment ago is listed before newer older ones`() {
        val repeating = SmartAction(1, "fastPlace", "FastPlace on (building)", 0, 99_000, 60)
        val later = (5L downTo 2L).map { action(it, 40_000 + it * 1_000) }
        val model = smartCardModel(view(), later + repeating, 100_000)!!
        assertEquals(
            listOf("FastPlace on (building) · 1s", "Action 5 · 55s", "Action 4 · 56s", "Action 3 · 57s"),
            model.actions,
        )
    }

    @Test
    fun `master off with ShowActions off hides the card even after a recent action`() {
        assertNull(smartCardModel(view(master = false, show = false), listOf(action(1, 0)), 1_000))
    }

    @Test
    fun `an action line splits into its text and its age at the last separator`() {
        assertEquals("AutoTool → Diamond Pickaxe" to "4s", actionParts("AutoTool → Diamond Pickaxe · 4s"))
        assertEquals("Mode A · B" to "2m", actionParts("Mode A · B · 2m"))
        assertEquals("no age" to "", actionParts("no age"))
    }
}
