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
package net.ccbluex.liquidbounce.frankenstein.interconnect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AnubisInterconnectTest {

    @Test
    fun `autototem family includes AutoInvTotem and excludes HoverTotem`() {
        val family = assertNotNull(InterconnectManager.getFamily("autototem"))
        assertTrue("AutoInvTotem" in family.memberNames)
        assertFalse("HoverTotem" in family.memberNames)
        assertNull(InterconnectManager.getFamilyByModule("HoverTotem"))
        assertEquals("autototem", InterconnectManager.getFamilyByModule("AutoInvTotem")?.id)
    }

    @Test
    fun `mace spear and chunkfinder families include Anubis counterparts`() {
        val mace = assertNotNull(InterconnectManager.getFamily("mace"))
        assertTrue("MaceKill" in mace.memberNames)
        assertTrue("MaceSwap" in mace.memberNames)
        assertTrue("AutoMace - Wurst" in mace.memberNames)
        assertTrue("MaceDMG - Wurst" in mace.memberNames)
        assertFalse("MaceDmg - Wurst" in mace.memberNames)
        assertEquals("mace", InterconnectManager.getFamilyByModule("MaceDMG - Wurst")?.id)

        val spear = assertNotNull(InterconnectManager.getFamily("spear"))
        assertTrue("SpearKill" in spear.memberNames)
        assertTrue("SpearSwap" in spear.memberNames)

        val chunkfinder = assertNotNull(InterconnectManager.getFamily("chunkfinder"))
        assertTrue("NewChunks" in chunkfinder.memberNames)
        assertTrue("PrimeChunkFinder" in chunkfinder.memberNames)
    }
}
