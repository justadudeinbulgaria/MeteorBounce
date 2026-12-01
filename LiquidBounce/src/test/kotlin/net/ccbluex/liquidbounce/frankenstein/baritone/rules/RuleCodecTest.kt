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
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RuleCodecTest {

    @Test
    fun `the default rules survive a save and load`() {
        val state = Profiles.defaults()
        assertEquals(state, RuleCodec.decode(RuleCodec.encode(state)).getOrThrow())
    }

    @Test
    fun `an unknown condition is refused with its name`() {
        val json = RuleCodec.encode(Profiles.defaults()).replaceFirst("\"type\":\"deathPredicted\"", "\"type\":\"teleportToMoon\"")
        val result = RuleCodec.decode(json)
        assertTrue(result.isFailure)
        assertTrue("teleportToMoon" in result.exceptionOrNull()!!.message!!, result.exceptionOrNull()!!.message)
    }

    @Test
    fun `malformed text is refused`() {
        assertTrue(RuleCodec.decode("{not json").isFailure)
        assertTrue(RuleCodec.decode("{}").isFailure)
    }

    @Test
    fun `a zone with a missing field is refused`() {
        val json = """{"profiles":[{"name":"x","builtIn":false,"rules":{"zones":[{"id":"a"}],
            "blocks":{"neverBreak":[],"neverBuildWith":[],"keepAway":[]},
            "players":{"enabled":true,"radius":8,"cost":2.0},"mobs":{"enabled":true,"radius":8,"cost":2.0},
            "triggers":[]}}],"active":"x","perDimension":{},"dismissed":[],"leaveLog":[]}"""
        assertTrue(RuleCodec.decode(json).isFailure)
    }
}
