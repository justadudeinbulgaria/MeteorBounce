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


package net.ccbluex.liquidbounce.frankenstein.smart.automation

import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Danger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfileOwnershipTest {
    private val o = ProfileOwnership()
    private val on = HashSet<String>()
    private fun run(plan: ProfilePlan): ProfilePlan { on -= plan.disable.toSet(); on += plan.enable; return plan }
    private val free: (String) -> Boolean = { false }
    private val all: (String) -> Boolean = { true }
    private val flagged: (String) -> Boolean = { it == "Speed" }

    @Test fun `switching activity enables wanted modules and releases owned ones`() {
        run(o.switchTo(listOf("KillAura", "Criticals"), on::contains, free))
        assertEquals(setOf("KillAura", "Criticals"), on)
        val plan = run(o.switchTo(listOf("Criticals", "Nuker"), on::contains, free))
        assertEquals(ProfilePlan(disable = listOf("KillAura"), enable = listOf("Nuker")), plan)
        assertEquals(setOf("Criticals", "Nuker"), o.owned)
    }
    @Test fun `a module the user already enabled is never owned`() {
        on += "KillAura"
        run(o.switchTo(listOf("KillAura"), on::contains, free))
        run(o.switchTo(emptyList(), on::contains, free))
        assertTrue("KillAura" in on)
    }
    @Test fun `pause turns owned modules off and unpause turns them back on`() {
        run(o.switchTo(listOf("KillAura"), on::contains, free))
        assertEquals(listOf("KillAura"), run(o.reblock(all)).disable)
        assertTrue(on.isEmpty())
        assertEquals(listOf("KillAura"), run(o.reblock(free)).enable)
        assertEquals(setOf("KillAura"), o.owned)
    }
    @Test fun `a module toggled by hand while paused is not turned back on`() {
        run(o.switchTo(listOf("KillAura", "Criticals"), on::contains, free))
        run(o.reblock(all))
        o.handBack("KillAura")
        assertEquals(listOf("Criticals"), run(o.reblock(free)).enable)
        assertFalse("KillAura" in on)
    }
    @Test fun `an activity change while paused applies the new profile at unpause`() {
        run(o.switchTo(listOf("KillAura"), on::contains, free))
        run(o.reblock(all))
        assertEquals(ProfilePlan(emptyList(), emptyList()), run(o.switchTo(listOf("Nuker"), on::contains, all)))
        assertEquals(listOf("Nuker"), run(o.reblock(free)).enable)
        assertEquals(setOf("Nuker"), on)
    }
    @Test fun `a block lifting on the tick the activity changes enables nothing for the old profile`() {
        run(o.switchTo(listOf("KillAura"), on::contains, free))
        run(o.reblock(all))
        // The order the tick handler uses: the new profile, then the blocks
        val switch = run(o.switchTo(listOf("Nuker"), on::contains, free))
        val blocks = run(o.reblock(free))
        assertEquals(ProfilePlan(emptyList(), listOf("Nuker")), switch)
        assertEquals(ProfilePlan(emptyList(), emptyList()), blocks)
        assertTrue(o.suspended.isEmpty())
    }
    @Test fun `a block arriving on the tick the activity changes turns a kept module off`() {
        run(o.switchTo(listOf("KillAura", "Criticals"), on::contains, free))
        val switch = run(o.switchTo(listOf("Criticals", "Nuker"), on::contains, all))
        val blocks = run(o.reblock(all))
        assertEquals(ProfilePlan(listOf("KillAura"), emptyList()), switch)
        assertEquals(ProfilePlan(listOf("Criticals"), emptyList()), blocks)
        assertTrue(on.isEmpty())
        assertEquals(setOf("Nuker", "Criticals"), o.suspended)
    }
    @Test fun `flaggable modules stay off until AllowUnsafe is on`() {
        assertEquals(listOf("KillAura"), run(o.switchTo(listOf("KillAura", "Speed"), on::contains, flagged)).enable)
        assertEquals(setOf("Speed"), o.suspended)
        assertEquals(listOf("Speed"), run(o.reblock(free)).enable)
    }
    @Test fun `turning AllowUnsafe off releases flaggable modules it enabled`() {
        run(o.switchTo(listOf("KillAura", "Speed"), on::contains, free))
        assertEquals(ProfilePlan(disable = listOf("Speed"), enable = emptyList()), run(o.reblock(flagged)))
        assertEquals(setOf("KillAura"), on)
    }
    @Test fun `a flaggable module the user enabled by hand is left alone`() {
        on += "Speed"
        run(o.switchTo(listOf("Speed"), on::contains, flagged)); run(o.reblock(flagged))
        assertTrue("Speed" in on)
    }
    @Test fun `releaseAll returns the owned names and forgets everything`() {
        run(o.switchTo(listOf("KillAura", "Speed"), on::contains, flagged))
        assertEquals(listOf("KillAura"), o.releaseAll())
        assertTrue(o.owned.isEmpty() && o.suspended.isEmpty())
    }

    private fun step(previous: Danger, danger: Danger, wasPaused: Boolean = false, paused: Boolean = false,
                     armed: Boolean = false, suspended: Boolean = false) =
        totemStep(TotemInput(previous, danger, wasPaused, paused, armed, suspended))

    @Test fun `the totem arms on the critical edge and releases at none as today`() {
        assertEquals(TotemStep.ARM, step(Danger.NONE, Danger.CRITICAL))
        assertEquals(TotemStep.ARM, step(Danger.ELEVATED, Danger.CRITICAL))
        assertEquals(TotemStep.NONE, step(Danger.CRITICAL, Danger.CRITICAL))
        assertEquals(TotemStep.NONE, step(Danger.CRITICAL, Danger.ELEVATED, armed = true))
        assertEquals(TotemStep.RELEASE, step(Danger.ELEVATED, Danger.NONE, armed = true))
    }
    @Test fun `pause suspends an armed totem and never arms one`() {
        assertEquals(TotemStep.SUSPEND, step(Danger.CRITICAL, Danger.CRITICAL, paused = true, armed = true))
        assertEquals(TotemStep.NONE, step(Danger.NONE, Danger.CRITICAL, wasPaused = true, paused = true))
    }
    @Test fun `unpause re-arms while danger lasts`() {
        assertEquals(TotemStep.ARM, step(Danger.CRITICAL, Danger.CRITICAL, wasPaused = true))
        assertEquals(TotemStep.ARM, step(Danger.ELEVATED, Danger.ELEVATED, wasPaused = true, suspended = true))
        assertEquals(TotemStep.NONE, step(Danger.ELEVATED, Danger.ELEVATED, wasPaused = true))
        assertEquals(TotemStep.NONE, step(Danger.NONE, Danger.NONE, wasPaused = true, suspended = true))
    }
}
