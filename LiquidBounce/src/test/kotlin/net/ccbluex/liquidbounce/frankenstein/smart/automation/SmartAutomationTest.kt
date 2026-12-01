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

import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Activity
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Danger
import net.ccbluex.liquidbounce.utils.input.InputBind.BindAction
import org.junit.jupiter.api.AfterEach
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SmartAutomationTest {

    private val defaultSnapshot = SmartAutomation.snapshot
    private val defaultSwitchOn = SmartAutomation.switchOn

    @AfterEach
    fun restore() {
        SmartAutomation.snapshot = defaultSnapshot
        SmartAutomation.switchOn = defaultSwitchOn
    }

    private fun use(
        master: Boolean,
        unsafe: Boolean = false,
        paused: Boolean = false,
        activity: Activity = Activity.IDLE,
    ) {
        SmartAutomation.snapshot = { SmartSnapshot(master, unsafe, paused, activity, Danger.NONE, pathing = false) }
        SmartAutomation.switchOn = { true }
    }

    @Test
    fun `master off allows everything and reports nothing`() {
        use(master = false)
        assertTrue(SmartFeature.entries.all(SmartAutomation::allows))
        assertTrue(SmartAutomation.available(SmartFeature.AUTO_FISH))
        assertEquals(FeatureState.OFF, SmartAutomation.state(SmartFeature.AUTO_TOOL))
        val before = SmartActions.feed.snapshot()
        SmartActions.report(SmartFeature.AUTO_TOOL, "master-off action")
        assertEquals(before, SmartActions.feed.snapshot())
    }

    @Test
    fun `an unsafe feature is refused while AllowUnsafe is off`() {
        use(master = true)
        assertFalse(SmartAutomation.allows(SmartFeature.AUTO_FISH))
        assertFalse(SmartAutomation.allows(SmartFeature.SMART_TRAVEL))
        assertFalse(SmartAutomation.available(SmartFeature.NO_FALL_LINK))
        use(master = true, unsafe = true)
        assertTrue(SmartAutomation.allows(SmartFeature.AUTO_FISH))
    }

    @Test
    fun `pause refuses every action feature and no alert`() {
        use(master = true, unsafe = true, paused = true, activity = Activity.MINING)
        assertTrue(SmartFeature.entries.filter { it.kind == Kind.ACTION }.none(SmartAutomation::allows))
        assertTrue(SmartAutomation.allows(SmartFeature.DANGER_ALERTS))
        assertFalse(SmartAutomation.available(SmartFeature.AUTO_TOOL))
    }

    @Test
    fun `a waiting feature is available but not allowed`() {
        use(master = true, activity = Activity.COMBAT)
        assertFalse(SmartAutomation.allows(SmartFeature.AUTO_TOOL))
        assertTrue(SmartAutomation.available(SmartFeature.AUTO_TOOL))
    }

    @Test
    fun `a feature whose own switch is off is refused while the master is on`() {
        use(master = true, activity = Activity.MINING)
        SmartAutomation.switchOn = { it != SmartFeature.AUTO_TOOL }
        assertFalse(SmartAutomation.allows(SmartFeature.AUTO_TOOL))
        assertFalse(SmartAutomation.available(SmartFeature.AUTO_TOOL))
        assertTrue(SmartAutomation.allows(SmartFeature.SAFE_WALK))
    }

    @Test
    fun `reports are recorded while the master is on`() {
        use(master = true)
        SmartActions.report(SmartFeature.TOTEM_ON_DANGER, "AutoTotem armed (danger critical)")
        assertEquals("AutoTotem armed (danger critical)", SmartActions.feed.snapshot().first().text)
    }

    @Test
    fun `every bind mode can unpause`() {
        for (mode in listOf(BindAction.TOGGLE, BindAction.SMART)) {
            assertTrue(nextPause(mode, pressed = true, released = false, current = false), mode.name)
            assertFalse(nextPause(mode, pressed = true, released = false, current = true), mode.name)
            assertTrue(nextPause(mode, pressed = false, released = true, current = true), mode.name)
        }
        assertTrue(nextPause(BindAction.HOLD, pressed = true, released = false, current = false))
        assertTrue(nextPause(BindAction.HOLD, pressed = true, released = false, current = true))
        assertFalse(nextPause(BindAction.HOLD, pressed = false, released = true, current = true))
        for (mode in BindAction.entries) {
            assertTrue(nextPause(mode, pressed = false, released = false, current = true), mode.name)
            assertFalse(nextPause(mode, pressed = false, released = false, current = false), mode.name)
        }
    }

    @Test
    fun `leaving the world ends a pause and a held pause ends on any world change`() {
        for (mode in BindAction.entries) {
            assertFalse(pauseAfterWorldChange(mode, worldLeft = true, current = true), mode.name)
            assertFalse(pauseAfterWorldChange(mode, worldLeft = false, current = false), mode.name)
        }
        assertFalse(pauseAfterWorldChange(BindAction.HOLD, worldLeft = false, current = true))
        assertTrue(pauseAfterWorldChange(BindAction.TOGGLE, worldLeft = false, current = true))
        assertTrue(pauseAfterWorldChange(BindAction.SMART, worldLeft = false, current = true))
    }

    @Test
    fun `only AllowUnsafe going off with the master on lands an automation flight`() {
        assertTrue(
            shouldLandUpgradeFlight(wasUnsafeAllowed = true, unsafeAllowed = false, master = true, upgradeFlightActive = true)
        )
        val bools = listOf(false, true)
        val others = bools.flatMap { was -> bools.flatMap { now -> bools.flatMap { m -> bools.map { f -> listOf(was, now, m, f) } } } }
            .filter { it != listOf(true, false, true, true) }
        assertEquals(15, others.size)
        assertTrue(others.none { (was, now, m, f) -> shouldLandUpgradeFlight(was, now, m, f) })
    }
}
