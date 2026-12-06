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
package net.ccbluex.liquidbounce.features.module

import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModuleEngineTest {

    @Test
    fun `adapters report the engine that runs them`() {
        assertEquals(ModuleEngine.METEOR, ModuleEngine.of(isMeteor = true, isWurst = false, isCev = false, isThunder = false))
        assertEquals(ModuleEngine.WURST, ModuleEngine.of(isMeteor = false, isWurst = true, isCev = false, isThunder = false))
    }

    @Test
    fun `CevAPI hacks are told apart from Wurst's own`() {
        assertEquals(ModuleEngine.CEV, ModuleEngine.of(isMeteor = false, isWurst = true, isCev = true, isThunder = false))
    }

    @Test
    fun `ThunderHack ports and plain modules run on LiquidBounce`() {
        assertEquals(ModuleEngine.THUNDER, ModuleEngine.of(isMeteor = false, isWurst = false, isCev = false, isThunder = true))
        assertEquals(ModuleEngine.LIQUIDBOUNCE, ModuleEngine.of(isMeteor = false, isWurst = false, isCev = false, isThunder = false))
    }

    @Test
    fun `Anubis ports report ANUBIS engine and ClientModule isAnubis`() {
        assertEquals(
            ModuleEngine.ANUBIS,
            ModuleEngine.of(isMeteor = false, isWurst = false, isCev = false, isThunder = false, isAnubis = true),
        )
        val anubisModule = object : ClientModule("TestAnubis", ModuleCategories.MISC), AnubisModule {}
        val plainModule = object : ClientModule("TestPlain", ModuleCategories.MISC) {}
        assertTrue(anubisModule.isAnubis)
        assertFalse(plainModule.isAnubis)
    }

    @Test
    fun `the protocol ids are short and lower case`() {
        assertEquals(listOf("lb", "meteor", "wurst", "cev", "thunder", "anubis"), ModuleEngine.entries.map { it.id })
    }
}
