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
import kotlin.test.assertTrue

class ProfilesTest {

    @Test
    fun `built-in profiles carry the spec's trigger sets`() {
        assertEquals(7, Profiles.ANARCHY.rules.triggers.size)
        assertEquals(6, Profiles.MINING.rules.triggers.size)
        assertTrue(Profiles.SAFE.rules.triggers.size >= 11)
        assertTrue(Profiles.OFF.rules.triggers.isEmpty())
        assertTrue(Profiles.OFF.rules.zones.isEmpty())
        assertFalse(Profiles.OFF.rules.players.enabled)
        assertFalse(Profiles.OFF.rules.mobs.enabled)
    }

    @Test
    fun `every built-in starts with death prediction leaving the server`() {
        for (profile in listOf(Profiles.ANARCHY, Profiles.MINING, Profiles.SAFE)) {
            val first = profile.rules.triggers.first()
            assertEquals(Condition.DeathPredicted, first.condition)
            assertEquals(listOf(Action.Leave), first.actions)
        }
    }

    @Test
    fun `the per-dimension profile wins over the active one`() {
        val state = Profiles.defaults().copy(active = Profiles.ANARCHY.name, perDimension = mapOf("minecraft:the_nether" to Profiles.SAFE.name))
        assertEquals(Profiles.SAFE.name, Profiles.activeFor(state, "minecraft:the_nether").name)
        assertEquals(Profiles.ANARCHY.name, Profiles.activeFor(state, "minecraft:overworld").name)
    }

    @Test
    fun `a missing active profile falls back to Off`() {
        val state = Profiles.defaults().copy(active = "gone")
        assertEquals(Profiles.OFF.name, Profiles.activeFor(state, "minecraft:overworld").name)
    }

    @Test
    fun `zones know what they contain`() {
        val box = Zone.box("b", "Base", "minecraft:overworld", 0, 0, 0, 10, 5, 10, ZoneMode.FORBID)
        assertTrue(box.contains(10, 5, 10))
        assertFalse(box.contains(11, 5, 10))
        val sphere = Zone.sphere("s", "Spawn", "minecraft:overworld", 0, 64, 0, 10, ZoneMode.AVOID, 8.0)
        assertTrue(sphere.contains(6, 64, 8))
        assertFalse(sphere.contains(8, 64, 8))
    }

    @Test
    fun `no built-in trigger leaves at full health while you are present`() {
        val armed = PlayerSnapshot("enemy", false, 4.0, 4, Held.CRYSTAL, true, 2.0, 1_000)
        val ctx = TriggerContext(
            self(inCombat = true), listOf(armed), listOf(2.0, 3.0, 4.0, 5.0), Prediction(false, 0.0, 20.0, emptyList()),
            lastHitMs = 9_000, noProgressMs = 60_000, taskMs = 0, nearZone = null, highDanger = true,
        )
        for (profile in Profiles.builtIns) {
            val evaluator = TriggerEvaluator()
            val fired = (0..12).flatMap { i -> evaluator.evaluate(profile.rules.triggers, ctx, 10_000L + i * 1_000, true).fired }
            val leaving = fired.filter { Action.Leave in it.actions }.map { it.trigger }
            assertTrue(leaving.isEmpty(), "${profile.name} leaves at full health: $leaving")
        }
    }

    @Test
    fun `a threat closing in while you are away still leaves`() {
        val armed = PlayerSnapshot("enemy", false, 10.0, 4, Held.CRYSTAL, true, 2.0, null)
        val ctx = TriggerContext(
            self(awayMs = 120_000), listOf(armed), emptyList(), Prediction(false, 0.0, 20.0, emptyList()),
            lastHitMs = null, noProgressMs = 0, taskMs = 0, nearZone = null, highDanger = false,
        )
        val evaluator = TriggerEvaluator()
        val fired = (0..4).flatMap { i -> evaluator.evaluate(Profiles.ANARCHY.rules.triggers, ctx, i * 1_000L, true).fired }
        assertTrue(fired.any { Action.Leave in it.actions }, "$fired")
    }

}
