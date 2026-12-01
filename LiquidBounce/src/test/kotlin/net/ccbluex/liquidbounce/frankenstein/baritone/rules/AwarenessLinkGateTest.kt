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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AwarenessLinkGateTest {

    private val off = LinkGate(masterOn = false, paused = false, allowUnsafe = false)
    private val on = off.copy(masterOn = true)

    @Test
    fun `an unchanged gate asks for no extra update`() {
        assertFalse(linkGateChanged(off, off))
        assertFalse(linkGateChanged(on, on))
        val both = on.copy(paused = true, allowUnsafe = true)
        assertFalse(linkGateChanged(both, both.copy()))
    }

    @Test
    fun `the master, the pause and AllowUnsafe each ask for an update on the tick they change`() {
        assertTrue(linkGateChanged(off, on))
        assertTrue(linkGateChanged(on, off))
        assertTrue(linkGateChanged(on, on.copy(paused = true)))
        assertTrue(linkGateChanged(on.copy(paused = true), on))
        assertTrue(linkGateChanged(on, on.copy(allowUnsafe = true)))
        assertTrue(linkGateChanged(on.copy(allowUnsafe = true), on))
        // The master going off counts whatever else changes with it
        assertTrue(linkGateChanged(on.copy(paused = true), off))
    }

    @Test
    fun `with the master off before and after nothing asks for an update`() {
        // The gate allows everything while the master is off, so AllowUnsafe or a stale pause change nothing
        assertFalse(linkGateChanged(off, off.copy(allowUnsafe = true)))
        assertFalse(linkGateChanged(off.copy(allowUnsafe = true), off))
        assertFalse(linkGateChanged(off, off.copy(paused = true)))
    }
}
