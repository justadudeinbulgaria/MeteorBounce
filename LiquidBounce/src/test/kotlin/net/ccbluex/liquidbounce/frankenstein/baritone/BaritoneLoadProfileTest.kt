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
import kotlin.test.assertTrue

class BaritoneLoadProfileTest {

    /** A fake Baritone settings store with Baritone's defaults for the keys the profile touches. */
    private val store = mutableMapOf(
        "primaryTimeoutMS" to "500",
        "failureTimeoutMS" to "2000",
        "planAheadPrimaryTimeoutMS" to "4000",
        "planAheadFailureTimeoutMS" to "5000",
        "maxCachedWorldScanCount" to "10",
        "mineGoalUpdateInterval" to "5",
        "pathingMaxChunkBorderFetch" to "50"
    )
    private val writes = ArrayList<Pair<String, String>>()
    private val read: (String) -> String? = { store[it] }
    private val write: (String, String) -> Unit = { k, v -> store[k] = v; writes += k to v }

    @Test
    fun `high load writes every entry and remembers the old values`() {
        val saved = mutableMapOf<String, String>()
        val before = store.toMap()
        BaritoneLoadProfile.apply(highLoad = true, read, write, saved)

        assertEquals(BaritoneLoadProfile.HIGH_LOAD, store.filterKeys { it in BaritoneLoadProfile.HIGH_LOAD })
        assertEquals(before.filterKeys { it in BaritoneLoadProfile.HIGH_LOAD }, saved)
    }

    @Test
    fun `switching back restores the remembered values`() {
        val saved = mutableMapOf<String, String>()
        val before = store.toMap()
        BaritoneLoadProfile.apply(highLoad = true, read, write, saved)
        BaritoneLoadProfile.apply(highLoad = false, read, write, saved)

        assertEquals(before, store)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun `applying high load twice keeps the original values`() {
        val saved = mutableMapOf<String, String>()
        BaritoneLoadProfile.apply(highLoad = true, read, write, saved)
        BaritoneLoadProfile.apply(highLoad = true, read, write, saved)
        assertEquals("500", saved["primaryTimeoutMS"])
    }

    @Test
    fun `default with nothing saved writes nothing`() {
        BaritoneLoadProfile.apply(highLoad = false, read, write, mutableMapOf())
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `high load lowers path and scan costs`() {
        val profile = BaritoneLoadProfile.HIGH_LOAD
        assertEquals("250", profile["primaryTimeoutMS"])
        assertEquals("1000", profile["failureTimeoutMS"])
        assertEquals("5", profile["maxCachedWorldScanCount"])
        assertEquals("25", profile["pathingMaxChunkBorderFetch"])
    }

    @Test
    fun `saved values round-trip through text`() {
        val saved = mapOf("a" to "1", "colorGoalBox" to "0,255,0")
        assertEquals(saved, BaritoneLoadProfile.decode(BaritoneLoadProfile.encode(saved)))
        assertEquals(emptyMap(), BaritoneLoadProfile.decode(""))
    }
}
