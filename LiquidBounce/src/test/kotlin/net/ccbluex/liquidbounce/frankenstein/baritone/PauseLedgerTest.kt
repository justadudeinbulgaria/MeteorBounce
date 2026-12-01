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
import kotlin.test.assertTrue

class PauseLedgerTest {

    @Test
    fun `two owners, one resumes, still paused`() {
        val ledger = PauseLedger()
        ledger.pause("KillAura", "rotating")
        ledger.pause("Scaffold", "placing")
        ledger.resume("KillAura")
        assertTrue(ledger.isPaused)
        assertEquals(listOf(PauseLedger.Hold("Scaffold", "placing")), ledger.holds)
    }

    @Test
    fun `same owner pausing twice needs one resume`() {
        val ledger = PauseLedger()
        ledger.pause("KillAura", "rotating")
        ledger.pause("KillAura", "attacking")
        assertEquals(listOf(PauseLedger.Hold("KillAura", "attacking")), ledger.holds)
        ledger.resume("KillAura")
        assertFalse(ledger.isPaused)
    }

    @Test
    fun `holds keep the order owners paused in`() {
        val ledger = PauseLedger()
        ledger.pause("b", "x")
        ledger.pause("a", "y")
        ledger.pause("b", "z")
        assertEquals(listOf("b", "a"), ledger.holds.map { it.owner })
    }

    @Test
    fun `resume of unknown owner is ignored`() {
        val ledger = PauseLedger()
        ledger.pause("user", "manual")
        ledger.resume("KillAura")
        assertEquals(listOf("user"), ledger.holds.map { it.owner })
    }

    @Test
    fun `releaseWhere drops matching owners`() {
        val ledger = PauseLedger()
        ledger.pause("lb:KillAura", "r")
        ledger.pause("user", "manual")
        ledger.pause("lb:Scaffold", "r")
        ledger.releaseWhere { it.startsWith("lb:") }
        assertEquals(listOf("user"), ledger.holds.map { it.owner })
    }

    @Test
    fun `releaseAll clears`() {
        val ledger = PauseLedger()
        ledger.pause("a", "x")
        ledger.pause("b", "y")
        ledger.releaseAll()
        assertFalse(ledger.isPaused)
        assertTrue(ledger.holds.isEmpty())
    }
}
