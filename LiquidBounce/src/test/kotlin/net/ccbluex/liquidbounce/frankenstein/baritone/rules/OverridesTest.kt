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

class OverridesTest {

    private class FakeBaritone(vararg values: Pair<String, String>) {
        val settings = mutableMapOf(*values)
        fun apply(result: Overrides.Result) = settings.putAll(result.writes)
    }

    private val double: (String) -> String = { (it.toInt() * 2).toString() }

    @Test
    fun `an override is written and remembered with the value it replaced`() {
        val baritone = FakeBaritone("primaryTimeoutMS" to "500")
        val r = Overrides.reconcile(mapOf("primaryTimeoutMS" to double), baritone.settings::get, Overrides.State.EMPTY)
        baritone.apply(r)
        assertEquals("1000", baritone.settings["primaryTimeoutMS"])
        assertEquals("500", r.state.original["primaryTimeoutMS"])
    }

    @Test
    fun `reconciling again changes nothing`() {
        val baritone = FakeBaritone("primaryTimeoutMS" to "500")
        val first = Overrides.reconcile(mapOf("primaryTimeoutMS" to double), baritone.settings::get, Overrides.State.EMPTY)
        baritone.apply(first)
        val second = Overrides.reconcile(mapOf("primaryTimeoutMS" to double), baritone.settings::get, first.state)
        assertEquals(emptyMap(), second.writes)
        assertEquals("1000", baritone.settings["primaryTimeoutMS"])
    }

    @Test
    fun `a dropped override restores the original`() {
        val baritone = FakeBaritone("assumeStep" to "false")
        val on = Overrides.reconcile(mapOf("assumeStep" to { _: String -> "true" }), baritone.settings::get, Overrides.State.EMPTY)
        baritone.apply(on)
        val off = Overrides.reconcile(emptyMap(), baritone.settings::get, on.state)
        baritone.apply(off)
        assertEquals("false", baritone.settings["assumeStep"])
        assertEquals(Overrides.State.EMPTY, off.state)
    }

    @Test
    fun `a value the user changed by hand is never overwritten on restore`() {
        val baritone = FakeBaritone("assumeStep" to "false")
        val on = Overrides.reconcile(mapOf("assumeStep" to { _: String -> "true" }), baritone.settings::get, Overrides.State.EMPTY)
        baritone.apply(on)
        baritone.settings["assumeStep"] = "maybe"
        val off = Overrides.reconcile(emptyMap(), baritone.settings::get, on.state)
        baritone.apply(off)
        assertEquals("maybe", baritone.settings["assumeStep"])
    }

    @Test
    fun `a value changed by someone else becomes the new base`() {
        val baritone = FakeBaritone("primaryTimeoutMS" to "500")
        val first = Overrides.reconcile(mapOf("primaryTimeoutMS" to double), baritone.settings::get, Overrides.State.EMPTY)
        baritone.apply(first)
        baritone.settings["primaryTimeoutMS"] = "250" // High load switched on
        val second = Overrides.reconcile(mapOf("primaryTimeoutMS" to double), baritone.settings::get, first.state)
        baritone.apply(second)
        assertEquals("500", baritone.settings["primaryTimeoutMS"])
        assertEquals("250", second.state.original["primaryTimeoutMS"])
    }

    @Test
    fun `a value Baritone stores in its own form is not rewritten and still restores`() {
        // Baritone reads block lists back without the minecraft: namespace
        val settings = mutableMapOf("blocksToDisallowBreaking" to "tripwire")
        val applier = Overrides.Applier(settings::get) { name, value -> settings[name] = value.replace("minecraft:", "") }
        val layer = mapOf("blocksToDisallowBreaking" to { base: String -> "minecraft:$base,minecraft:chest" })
        var writes = 0
        val counting = Overrides.Applier(settings::get) { name, value -> writes++; settings[name] = value.replace("minecraft:", "") }
        var state = counting.reconcile(layer, Overrides.State.EMPTY)
        assertEquals("tripwire,chest", settings["blocksToDisallowBreaking"])
        state = counting.reconcile(layer, state)
        state = counting.reconcile(layer, state)
        assertEquals(1, writes)
        state = counting.reconcile(emptyMap(), state)
        assertEquals("tripwire", settings["blocksToDisallowBreaking"])
        assertEquals(Overrides.State.EMPTY, state)
        // a plain applier behaves like reconcile for settings stored as written
        assertEquals(Overrides.State.EMPTY, applier.reconcile(emptyMap(), Overrides.State.EMPTY))
    }

    @Test
    fun `High load over Planning applies its value and switching it off brings Planning's back`() {
        val baritone = FakeBaritone("primaryTimeoutMS" to "500")
        val planning = mapOf("primaryTimeoutMS" to double)
        val load = mapOf("primaryTimeoutMS" to { _: String -> "250" })
        val order = listOf("planning", "load")
        val withLoad = Overrides.merge(mapOf("load" to load, "planning" to planning), order)
        val on = Overrides.reconcile(withLoad, baritone.settings::get, Overrides.State.EMPTY)
        baritone.apply(on)
        assertEquals("250", baritone.settings["primaryTimeoutMS"])
        val off = Overrides.reconcile(Overrides.merge(mapOf("load" to emptyMap(), "planning" to planning), order), baritone.settings::get, on.state)
        baritone.apply(off)
        assertEquals("1000", baritone.settings["primaryTimeoutMS"])
        val none = Overrides.reconcile(emptyMap(), baritone.settings::get, off.state)
        baritone.apply(none)
        assertEquals("500", baritone.settings["primaryTimeoutMS"])
    }
}
