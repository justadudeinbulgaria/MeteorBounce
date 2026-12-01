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
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RulesApiTest {

    private val state = Profiles.defaults()

    private fun activeRules(s: RulesState) = s.profiles.first { it.name == s.active }.rules

    @Test
    fun `an unknown condition type is refused with a readable reason`() {
        val json = RuleCodec.encode(state).replaceFirst("\"type\":\"healthAtMost\"", "\"type\":\"moonPhase\"")
        val result = RulesApi.validate(json)
        assertTrue(result.isFailure)
        assertTrue("moonPhase" in result.exceptionOrNull()!!.message!!, result.exceptionOrNull()!!.message)
    }

    @Test
    fun `switching profile needs an existing name, any case`() {
        assertEquals("Mining", RulesApi.withActive(state, "mining").getOrThrow().active)
        assertTrue(RulesApi.withActive(state, "Nope").isFailure)
    }

    @Test
    fun `a zone is added to the active profile and replaces one with the same name`() {
        val zone = RulesApi.zoneAt("spawn", "minecraft:overworld", 0, 64, 0, 200, ZoneMode.FORBID, FORBID)
        assertEquals("user-spawn", zone.id)
        val once = RulesApi.withZone(state, zone)
        val twice = RulesApi.withZone(once, zone.copy(radius = 50))
        val zones = activeRules(twice).zones.filter { it.name == "spawn" }
        assertEquals(1, zones.size)
        assertEquals(50, zones[0].radius)
        val removed = RulesApi.withoutZone(twice, "SPAWN")!!
        assertTrue(activeRules(removed).zones.none { it.name == "spawn" })
        assertNull(RulesApi.withoutZone(removed, "spawn"))
    }

    @Test
    fun `rule groups switch whole parts of the rules off`() {
        val rules = activeRules(state).copy(zones = listOf(RulesApi.zoneAt("a", "minecraft:overworld", 0, 0, 0, 5, ZoneMode.AVOID, 20.0)))
        assertEquals(rules, RuleGroups().apply(rules))
        val off = RuleGroups(zones = false, blockRules = false, avoidPlayers = false, avoidMobs = false).apply(rules)
        assertTrue(off.zones.isEmpty())
        assertTrue(off.blocks.keepAway.isEmpty() && off.blocks.neverBreak.isEmpty() && off.blocks.neverBuildWith.isEmpty())
        assertFalse(off.players.enabled)
        assertFalse(off.mobs.enabled)
    }

    @Test
    fun `block rules add to never-break and remove from building blocks`() {
        val layer = BlockLayer.overrides(BlockRules(listOf("minecraft:chest", "ender_chest"), listOf("minecraft:dirt"), emptyList()))
        assertEquals("minecraft:tripwire,minecraft:chest,minecraft:ender_chest", layer.getValue("blocksToDisallowBreaking")("tripwire"))
        assertEquals("minecraft:chest,minecraft:ender_chest", layer.getValue("blocksToDisallowBreaking")(""))
        assertEquals("minecraft:cobblestone,minecraft:stone",
            layer.getValue("acceptableThrowawayItems")("minecraft:dirt,minecraft:cobblestone,stone"))
        assertTrue(BlockLayer.overrides(BlockRules(emptyList(), emptyList(), emptyList())).isEmpty())
    }

    @Test
    fun `blocks a mine task asks for are not kept from breaking while it runs`() {
        val rules = BlockRules(listOf("minecraft:chest", "ender_chest"), emptyList(), emptyList())
        val layer = BlockLayer.overrides(rules, mining = listOf("chest", "minecraft:coal_ore"))
        assertEquals("minecraft:ender_chest", layer.getValue("blocksToDisallowBreaking")(""))
        assertEquals(listOf("minecraft:chest"), BlockLayer.allowedWhileMining(rules, listOf("chest", "minecraft:coal_ore")))
        assertTrue(BlockLayer.overrides(BlockRules(listOf("chest"), emptyList(), emptyList()), mining = listOf("chest")).isEmpty())
    }

    @Test
    fun `zones go to the profile in effect where you are`() {
        val nether = state.copy(perDimension = mapOf("minecraft:the_nether" to "Mining"))
        val zone = RulesApi.zoneAt("lava", "minecraft:the_nether", 0, 64, 0, 10, ZoneMode.AVOID, 20.0)
        val added = RulesApi.withZone(nether, zone, "minecraft:the_nether")
        assertTrue(added.profiles.first { it.name == "Mining" }.rules.zones.any { it.name == "lava" })
        assertTrue(added.profiles.first { it.name == "Anarchy travel" }.rules.zones.none { it.name == "lava" })
        assertNull(RulesApi.withoutZone(added, "lava", "minecraft:overworld"))
        assertTrue(RulesApi.withoutZone(added, "lava", "minecraft:the_nether") != null)
    }

    @Test
    fun `numbers that make no sense are refused with the reason`() {
        fun refused(change: (RulesState) -> RulesState): String? = RulesApi.validate(RuleCodec.encode(change(state))).exceptionOrNull()?.message
        fun mapAnarchy(change: (RuleSet) -> RuleSet): (RulesState) -> RulesState = { s ->
            s.copy(profiles = s.profiles.map { if (it.name == "Anarchy travel") it.copy(rules = change(it.rules)) else it })
        }
        val zero = RulesApi.zoneAt("z", "minecraft:overworld", 0, 0, 0, 5, ZoneMode.AVOID, 0.0)
        assertTrue("cost" in (refused(mapAnarchy { it.copy(zones = listOf(zero)) }) ?: ""))
        assertTrue("radius" in (refused(mapAnarchy { it.copy(players = it.players.copy(radius = -1)) }) ?: ""))
        val away = Trigger("afk", Condition.Away(0), listOf(Action.Notify))
        assertTrue("afk" in (refused(mapAnarchy { it.copy(triggers = it.triggers + away) }) ?: ""))
        val twice = mapAnarchy { it.copy(triggers = it.triggers + it.triggers.first()) }
        assertTrue("twice" in (refused(twice) ?: ""))
        assertTrue("Nowhere" in (refused { it.copy(perDimension = mapOf("minecraft:the_end" to "Nowhere")) } ?: ""))
        assertTrue(RulesApi.validate(RuleCodec.encode(state)).isSuccess)
    }

}
