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

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Overrides
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleOverrides
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The unit-test classpath has no Baritone, which is exactly the "not installed" case. */
class BaritoneServiceUnavailableTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `actions fail cleanly without Baritone`() {
        assertFalse(BaritoneService.available)
        assertFalse(BaritoneService.goto(BaritoneGoal.Block(0, 64, 0)))
        assertFalse(BaritoneService.mine(listOf("stone"), 5))
        assertFalse(BaritoneService.follow("Steve"))
        recordingDrivers { BaritoneService.stop() }

        val status = BaritoneService.status
        assertFalse(status.available)
        assertNotNull(status.unavailableReason)
        assertFalse(status.isActive)
    }

    /** The pilots and Tungsten drive without Baritone too, so a stop (`.b stop`, a cruise disengage) must reach them. */
    @Test
    fun `stop still ends what drives without Baritone`() {
        assertFalse(BaritoneService.available)
        assertEquals(listOf("user", "rule"), recordingDrivers { BaritoneService.stop(); BaritoneService.stop("rule") })
    }

    /** Runs [block] with the drivers' stop recorded, not run: it needs a client. Returns the owners it was asked by. */
    private fun recordingDrivers(block: () -> Unit): List<String> {
        val real = BaritoneService.stopDrivers
        val owners = ArrayList<String>()
        BaritoneService.stopDrivers = { owners += it }
        try {
            block()
        } finally {
            BaritoneService.stopDrivers = real
        }
        return owners
    }

    @Test
    fun `settings report nothing without Baritone`() {
        assert(BaritoneService.settingNames().isEmpty())
        assert(BaritoneService.getSetting("allowBreak") == null)
        assert(BaritoneService.setSetting("allowBreak", "false").isFailure)
    }

    @Test
    fun `WalkOnlyGuard applies highest-priority walkOnly RuleOverrides layer and restores on clear`() {
        val backing = linkedMapOf("allowBreak" to "true", "allowPlace" to "true")
        val layers = linkedMapOf<String, Map<String, (String) -> String>>(
            "awareness" to mapOf("allowPlace" to { "true" }),
        )
        val order = listOf("planning", "blocks", "awareness", "recovery", "load", RuleOverrides.WALK_ONLY_LAYER)
        var state = Overrides.State.EMPTY

        val guard = BaritoneService.WalkOnlyGuard { overrides ->
            layers[RuleOverrides.WALK_ONLY_LAYER] = overrides
            val desired = Overrides.merge(layers, order)
            val result = Overrides.reconcile(desired, backing::get, state)
            backing.putAll(result.writes)
            state = result.state
        }

        assertFalse(guard.isActive)
        guard.engage()
        assertTrue(guard.isActive)
        assertEquals("false", backing["allowBreak"])
        assertEquals("false", backing["allowPlace"])

        // Re-engaging while active preserves saved originals in Overrides.State
        guard.engage()
        assertEquals("false", backing["allowBreak"])
        assertEquals("false", backing["allowPlace"])

        guard.clear()
        assertFalse(guard.isActive)
        assertEquals("true", backing["allowBreak"])
        assertEquals("true", backing["allowPlace"])

        // RuleOverrides.resolveDesired also honors walkOnly over awareness/load even without Baritone loaded
        try {
            RuleOverrides.setLayer("awareness", mapOf("allowBreak" to { "true" }, "allowPlace" to { "true" }))
            RuleOverrides.setLayer(RuleOverrides.WALK_ONLY_LAYER, BaritoneService.WalkOnlyGuard.WALK_ONLY_OVERRIDES)
            assertEquals("false", RuleOverrides.resolveDesired("allowBreak", "true"))
            assertEquals("false", RuleOverrides.resolveDesired("allowPlace", "true"))
        } finally {
            RuleOverrides.setLayer("awareness", emptyMap())
            RuleOverrides.setLayer(RuleOverrides.WALK_ONLY_LAYER, emptyMap())
        }
    }

    @Test
    fun `overlayStandalone surfaces active Tungsten standalone target in BaritoneStatus`() {
        val idle = BaritoneStatus.IDLE.copy(available = true, source = BaritoneStatus.Source.BUNDLED)
        val goal = BlockPos(120, 64, -40)
        val overlaid = BaritoneService.overlayStandalone(
            base = idle,
            standaloneActive = true,
            goalText = "120 64 -40",
            goalPos = goal,
            distance = 18.5,
            fallbackOwner = "mcp",
        )
        assertTrue(overlaid.isActive)
        assertEquals(BaritoneProcess.GOTO, overlaid.process)
        assertEquals("120 64 -40", overlaid.goalText)
        assertEquals(goal, overlaid.goal)
        assertEquals(18.5, overlaid.distance)
        assertEquals("mcp", overlaid.owner)

        val inactive = BaritoneService.overlayStandalone(
            base = idle,
            standaloneActive = false,
            goalText = "120 64 -40",
            goalPos = goal,
            distance = 18.5,
            fallbackOwner = "mcp",
        )
        assertFalse(inactive.isActive)
        assertEquals(BaritoneProcess.IDLE, inactive.process)
    }

    @Test
    fun `stopDrivers from ElytraPilot takeoff walk preserves SmartTravel pending final walk`() {
        try {
            SmartTravelCoordinator.setPendingForTest(BaritoneGoal.Block(500, 64, 500))
            assertTrue(SmartTravelCoordinator.hasPendingFinalWalk)

            // Leaving WALK_TO_TAKEOFF calls BaritoneService.stop(ElytraPilot.OWNER) and MUST preserve pending final walk
            BaritoneService.stop(ElytraPilot.OWNER)
            assertTrue(SmartTravelCoordinator.hasPendingFinalWalk)

            // User stop cancels SmartTravel pending final walk
            BaritoneService.stop(BaritoneService.OWNER_USER)
            assertFalse(SmartTravelCoordinator.hasPendingFinalWalk)
        } finally {
            SmartTravelCoordinator.cancel()
        }
    }
}
