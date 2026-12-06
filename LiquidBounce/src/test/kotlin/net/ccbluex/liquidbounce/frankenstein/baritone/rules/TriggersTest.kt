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

class TriggersTest {

    private fun ctx(
        self: SelfSnapshot = self(), players: List<PlayerSnapshot> = emptyList(), mobs: List<Double> = emptyList(),
        prediction: Prediction = Prediction(false, 0.0, 20.0, emptyList()), lastHitMs: Long? = null,
        noProgressMs: Long = 0, taskMs: Long = 0, nearZone: Severity? = null, highDanger: Boolean = false,
    ) = TriggerContext(self, players, mobs, prediction, lastHitMs, noProgressMs, taskMs, nearZone, highDanger)

    private fun trigger(name: String, condition: Condition, vararg actions: Action, builtIn: Boolean = false, cooldownMs: Long = 5_000) =
        Trigger(name, condition, actions.toList(), cooldownMs = cooldownMs, builtIn = builtIn)

    @Test
    fun `an all-group needs every condition`() {
        val t = trigger("t", Condition.All(listOf(Condition.HealthAtMost(8f), Condition.HitWithin(3_000))), Action.Notify)
        val e = TriggerEvaluator()
        assertTrue(e.evaluate(listOf(t), ctx(self(health = 5f)), 0, true).fired.isEmpty())
        assertEquals(1, e.evaluate(listOf(t), ctx(self(health = 5f), lastHitMs = 1_000), 2_000, true).fired.size)
    }

    @Test
    fun `a timed condition waits until it held long enough and restarts after a gap`() {
        val t = trigger("t", Condition.For(Condition.HealthAtMost(8f), 2_000), Action.Notify, cooldownMs = 0)
        val e = TriggerEvaluator()
        val low = ctx(self(health = 5f))
        assertTrue(e.evaluate(listOf(t), low, 0, true).fired.isEmpty())
        assertTrue(e.evaluate(listOf(t), low, 1_500, true).fired.isEmpty())
        assertEquals(1, e.evaluate(listOf(t), low, 2_100, true).fired.size)
        e.evaluate(listOf(t), ctx(), 2_200, true)
        assertTrue(e.evaluate(listOf(t), low, 3_000, true).fired.isEmpty())
    }

    @Test
    fun `a counted condition fires on the n-th time within the window`() {
        val t = trigger("t", Condition.Times(Condition.HitWithin(100), 3, 5_000), Action.Notify, cooldownMs = 0)
        val e = TriggerEvaluator()
        var fired = 0
        for (i in 0 until 3) {
            fired += e.evaluate(listOf(t), ctx(lastHitMs = i * 1_000L), i * 1_000L, true).fired.size
            fired += e.evaluate(listOf(t), ctx(lastHitMs = i * 1_000L), i * 1_000L + 500, true).fired.size
        }
        assertEquals(1, fired)
    }

    @Test
    fun `health falling fast is a trend over time`() {
        val t = trigger("t", Condition.HealthFallingFaster(2f, 2_000), Action.Notify)
        val e = TriggerEvaluator()
        e.evaluate(listOf(t), ctx(self(health = 20f)), 0, true)
        e.evaluate(listOf(t), ctx(self(health = 17f)), 1_000, true)
        assertEquals(1, e.evaluate(listOf(t), ctx(self(health = 14f)), 2_000, true).fired.size)
    }

    @Test
    fun `one big hit is not health falling, steady loss is`() {
        val t = trigger("t", Condition.HealthFallingFaster(2f, 2_000), Action.Notify, cooldownMs = 0)
        val hit = TriggerEvaluator()
        for (ms in 0L..1_900L step 50) hit.evaluate(listOf(t), ctx(self(health = 20f)), ms, true)
        assertTrue(hit.evaluate(listOf(t), ctx(self(health = 14f)), 2_000, true).fired.isEmpty(), "a single 6-point hit")
        val steady = TriggerEvaluator()
        var fired = 0
        for (ms in 0L..2_000L step 50) fired += steady.evaluate(listOf(t), ctx(self(health = 20f - ms * 0.003f)), ms, true).fired.size
        assertEquals(1, fired, "3 health per second, tick by tick")
    }

    @Test
    fun `testing now uses the timing so far, ignores cooldowns and changes nothing`() {
        val t = trigger("t", Condition.For(Condition.HealthAtMost(8f), 2_000), Action.Notify, cooldownMs = 60_000)
        val low = ctx(self(health = 5f))
        assertTrue(TriggerEvaluator().test(listOf(t), low, 0, true).isEmpty(), "a fresh history has not held 2 s")
        val e = TriggerEvaluator()
        e.evaluate(listOf(t), low, 0, true)
        assertEquals(1, e.evaluate(listOf(t), low, 2_100, true).fired.size)
        // Fired and cooling down, but its conditions hold: the test shows it
        assertEquals(listOf("t"), e.test(listOf(t), low, 2_200, true).map { it.trigger })
        e.evaluate(listOf(t), ctx(), 2_300, true)
        assertTrue(e.evaluate(listOf(t), low, 2_400, true).fired.isEmpty(), "the timer restarted as before the test")
    }

    @Test
    fun `cooldown stops a trigger repeating`() {
        val t = trigger("t", Condition.HealthAtMost(8f), Action.Notify, cooldownMs = 5_000)
        val e = TriggerEvaluator()
        val low = ctx(self(health = 5f))
        assertEquals(1, e.evaluate(listOf(t), low, 0, true).fired.size)
        e.evaluate(listOf(t), ctx(), 1_000, true)
        assertTrue(e.evaluate(listOf(t), low, 2_000, true).fired.isEmpty())
        e.evaluate(listOf(t), ctx(), 6_000, true)
        assertEquals(1, e.evaluate(listOf(t), low, 7_000, true).fired.size)
    }

    @Test
    fun `a switched-off trigger never fires`() {
        val t = trigger("t", Condition.HealthAtMost(30f), Action.Notify).copy(enabled = false)
        assertTrue(TriggerEvaluator().evaluate(listOf(t), ctx(), 0, true).fired.isEmpty())
    }

    @Test
    fun `without Safe mode a built-in leave only notifies`() {
        val t = trigger("t", Condition.DeathPredicted, Action.Leave, builtIn = true)
        val dying = ctx(prediction = Prediction(true, 40.0, 20.0, listOf("crystal")))
        assertEquals(listOf(Action.Leave), TriggerEvaluator().evaluate(listOf(t), dying, 0, true).fired.single().actions)
        assertEquals(listOf(Action.Notify), TriggerEvaluator().evaluate(listOf(t), dying, 0, false).fired.single().actions)
    }

    @Test
    fun `a user's own leave trigger leaves even without Safe mode`() {
        val t = trigger("mine", Condition.DeathPredicted, Action.Leave)
        val dying = ctx(prediction = Prediction(true, 40.0, 20.0, emptyList()))
        assertEquals(listOf(Action.Leave), TriggerEvaluator().evaluate(listOf(t), dying, 0, false).fired.single().actions)
    }

    @Test
    fun `the loop guard allows three commands a second`() {
        val triggers = (0 until 10).map { trigger("t$it", Condition.HealthAtMost(30f), Action.RunCommand(".b stop")) }
        val fired = TriggerEvaluator().evaluate(triggers, ctx(), 0, true).fired
        assertEquals(3, fired.sumOf { f -> f.actions.count { it is Action.RunCommand } })
    }

    @Test
    fun `the loop guard limits notifications, and toggles and switches count as commands`() {
        val notes = (0 until 10).map { trigger("n$it", Condition.HealthAtMost(30f), Action.Notify) }
        assertEquals(2, TriggerEvaluator().evaluate(notes, ctx(), 0, true).fired.sumOf { f -> f.actions.count { it == Action.Notify } })
        val changes = (0 until 4).flatMap { i ->
            listOf(
                trigger("m$i", Condition.HealthAtMost(30f), Action.ToggleModule("Speed", i % 2 == 0)),
                trigger("p$i", Condition.HealthAtMost(30f), Action.SwitchProfile("Mining")),
            )
        }
        val fired = TriggerEvaluator().evaluate(changes, ctx(), 0, true).fired
        assertEquals(3, fired.sumOf { f -> f.actions.count { it is Action.ToggleModule || it is Action.SwitchProfile } })
    }

    @Test
    fun `a stop overrides a pause`() {
        val triggers = listOf(
            trigger("p", Condition.HealthAtMost(30f), Action.Pause()),
            trigger("s", Condition.HealthAtMost(30f), Action.StopTask),
        )
        val fired = TriggerEvaluator().evaluate(triggers, ctx(), 0, true).fired
        assertTrue(fired.flatMap { it.actions }.none { it is Action.Pause })
    }

    @Test
    fun `the anarchy threat trigger leaves when away and marks a zone when present`() {
        val threat = player(distance = 20.0, armour = 4, held = Held.CRYSTAL, looking = true, approach = 3.0)
        val triggers = Profiles.ANARCHY.rules.triggers
        val away = TriggerEvaluator()
        away.evaluate(triggers, ctx(self(awayMs = 120_000), players = listOf(threat)), 0, true)
        val awayFired = away.evaluate(triggers, ctx(self(awayMs = 122_100), players = listOf(threat)), 2_100, true).fired
        assertTrue(awayFired.any { it.trigger == "Threat closing in while away" && it.actions == listOf(Action.Leave) }, "$awayFired")

        val present = TriggerEvaluator()
        present.evaluate(triggers, ctx(players = listOf(threat)), 0, true)
        val presentFired = present.evaluate(triggers, ctx(players = listOf(threat)), 2_100, true).fired
        val hit = presentFired.single { it.trigger == "Threat closing in" }
        assertTrue(hit.actions.any { it is Action.MarkZone } && Action.Leave !in hit.actions, "$presentFired")
    }

    @Test
    fun `high danger moves built-in thresholds earlier`() {
        val t = trigger("t", Condition.HealthAtMost(6f), Action.Notify, builtIn = true)
        val e = TriggerEvaluator()
        assertTrue(e.evaluate(listOf(t), ctx(self(health = 7.5f)), 0, true).fired.isEmpty())
        assertEquals(1, TriggerEvaluator().evaluate(listOf(t), ctx(self(health = 7.5f), highDanger = true), 0, true).fired.size)
    }

    @Test
    fun `a trigger that comes back (re-added, re-enabled, profile switched back) fires again while its condition holds`() {
        val t = trigger("t", Condition.HealthAtMost(8f), Action.Notify, cooldownMs = 0)
        val e = TriggerEvaluator()
        val low = ctx(self(health = 5f))
        assertEquals(1, e.evaluate(listOf(t), low, 0, true).fired.size)
        assertTrue(e.evaluate(listOf(t), low, 100, true).fired.isEmpty())
        e.evaluate(emptyList(), low, 200, true)
        assertEquals(1, e.evaluate(listOf(t), low, 300, true).fired.size)
        e.evaluate(listOf(t.copy(enabled = false)), low, 400, true)
        assertEquals(1, e.evaluate(listOf(t), low, 500, true).fired.size)
    }

    @Test
    fun `two Condition Times sharing a singleton inner condition count edges independently`() {
        val t1 = trigger("fire-a", Condition.Times(Condition.OnFire, 2, 10_000), Action.Notify, cooldownMs = 0)
        val t2 = trigger("fire-b", Condition.Times(Condition.OnFire, 2, 10_000), Action.Notify, cooldownMs = 0)
        val e = TriggerEvaluator()
        val burning = ctx(self(onFire = true))
        val safe = ctx(self(onFire = false))

        assertTrue(e.evaluate(listOf(t1, t2), burning, 0, true).fired.isEmpty())
        assertTrue(e.evaluate(listOf(t1, t2), safe, 500, true).fired.isEmpty())
        val second = e.evaluate(listOf(t1, t2), burning, 1_000, true).fired.map { it.trigger }
        assertEquals(listOf("fire-a", "fire-b"), second)
    }
}
