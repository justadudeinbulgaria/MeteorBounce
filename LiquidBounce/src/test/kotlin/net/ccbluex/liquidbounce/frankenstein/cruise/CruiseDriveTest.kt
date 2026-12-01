package net.ccbluex.liquidbounce.frankenstein.cruise

import com.mojang.blaze3d.platform.InputConstants
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.KeyboardKeyEvent
import net.ccbluex.liquidbounce.event.events.MouseButtonEvent
import net.ccbluex.liquidbounce.event.events.MouseRotationEvent
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleOverrides
import net.ccbluex.liquidbounce.frankenstein.elytra.Phase
import net.ccbluex.liquidbounce.utils.input.InputBind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CruiseDriveTest {
    @Test fun `the driver label comes from the process and the engine mode`() {
        assertEquals("Flying", CruiseDrive.driverLabel(BaritoneProcess.ELYTRA, "ELYTRA_MPPI"))
        assertEquals("Flying", CruiseDrive.driverLabel(BaritoneProcess.GOTO, "ELYTRA_MPPI"))
        assertEquals("Boat", CruiseDrive.driverLabel(BaritoneProcess.GOTO, "BOAT_MPPI"))
        assertEquals("Mining", CruiseDrive.driverLabel(BaritoneProcess.MINE, "PLAYER_MPPI"))
        assertEquals("Walking", CruiseDrive.driverLabel(BaritoneProcess.GOTO, "PLAYER_MPPI"))
        assertEquals("Walking", CruiseDrive.driverLabel(BaritoneProcess.BUILD, "IDLE"))
    }
    @Test fun `cruise overrides none of Baritone's look settings, so the look mode stays the user's`() {
        // Every setting LookBehavior.Target.Mode.resolve reads, for either value the user may have
        fun assertUntouched(step: String) {
            assertFalse("cruise" in RuleOverrides.layerSettings, step)
            for (setting in listOf("freeLook", "blockFreeLook", "antiCheatCompatibility", "elytraFreeLook")) {
                for (user in listOf("true", "false")) {
                    assertEquals(user, RuleOverrides.resolveDesired(setting, user), "$setting $step")
                }
            }
        }
        try {
            assertUntouched("before a cruise")
            // The phase changes of a trip, as the tick handler makes them: fails if engaging sets a layer
            CruiseController.enter(CruisePhase.ENGAGED, 30f, 10f, 1_000)
            assertTrue(CruiseController.viewHeld)
            assertEquals(30f, CruiseController.angles.yaw)
            assertUntouched("engaged")
            CruiseController.enter(CruisePhase.PAUSED, 30f, 10f, 2_000)
            assertUntouched("paused")
            CruiseController.enter(CruisePhase.ENGAGED, 30f, 10f, 3_000)
            CruiseController.enter(CruisePhase.OFF, 30f, 10f, 4_000)
            assertUntouched("after the cruise")
        } finally {
            CruiseController.reset(5_000)
        }
        assertFalse(CruiseController.viewHeld)
    }
    @Test fun `an eat hold that was released for the cruise does not pause it, any other hold does`() {
        assertFalse(CruiseDrive.stillPaused(emptyList(), eatHeld = false))
        // Baritone's status still names the hold on the tick it was released
        assertFalse(CruiseDrive.stillPaused(listOf("eat"), eatHeld = false))
        assertTrue(CruiseDrive.stillPaused(listOf("eat"), eatHeld = true))
        assertTrue(CruiseDrive.stillPaused(listOf("eat", "user"), eatHeld = false))
        assertTrue(CruiseDrive.stillPaused(listOf("Meteor"), eatHeld = false))
    }
    @Test fun `the pilot stops counting as steering once it waits on the ground`() {
        assertTrue(CruiseDrive.pilotSteering(active = true, phase = Phase.CRUISE))
        assertTrue(CruiseDrive.pilotSteering(active = true, phase = Phase.LAND))
        assertFalse(CruiseDrive.pilotSteering(active = true, phase = Phase.PAUSED))
        assertFalse(CruiseDrive.pilotSteering(active = false, phase = Phase.DONE))
    }
    @Test fun `a handler just below the cruise priority sees no mouse movement while the view is held`() {
        val probe = object : EventListener {}
        var seen: Pair<Double, Double>? = null
        // Loads the object, which registers its handlers (PRIORITY is a constant and would not load it)
        @Suppress("UNUSED_EXPRESSION")
        CruiseInput
        // Just below the cruise priority: fails if the cruise handler were to drop to where the others sit
        val hook = probe.on(MouseRotationEvent::class.java, (CruiseInput.PRIORITY - 1).toShort()) { seen = it.cursorDeltaX to it.cursorDeltaY }
        try {
            CruiseController.phase = CruisePhase.ENGAGED
            val held = EventManager.callEvent(MouseRotationEvent(40.0, 20.0))
            assertEquals(0.0 to 0.0, seen); assertTrue(held.isCancelled)
            CruiseController.phase = CruisePhase.OFF
            val free = EventManager.callEvent(MouseRotationEvent(40.0, 20.0))
            assertEquals(40.0 to 20.0, seen); assertFalse(free.isCancelled)
        } finally {
            CruiseController.phase = CruisePhase.OFF; hook.close()
        }
    }
    @Test fun `a movement key bound to a mouse button is found, an unbound key is not`() {
        val w = InputConstants.Type.KEYSYM.getOrCreate(InputConstants.KEY_W)
        val side = InputConstants.Type.MOUSE.getOrCreate(4)
        val bound = mapOf(CruiseKey.FORWARD to side, CruiseKey.BACK to InputConstants.Type.KEYSYM.getOrCreate(InputConstants.KEY_S))
        assertEquals(CruiseKey.FORWARD, cruiseKeyFor(bound, side))
        assertEquals(CruiseKey.BACK, cruiseKeyFor(bound, InputConstants.Type.KEYSYM.getOrCreate(InputConstants.KEY_S)))
        assertNull(cruiseKeyFor(bound, w))
        assertNull(cruiseKeyFor(bound, InputConstants.UNKNOWN))
    }
    @Test fun `a disengage bind on a mouse button fires on its press, with no screen open`() {
        val side = InputBind(InputConstants.Type.MOUSE, 4, InputBind.BindAction.TOGGLE)
        fun button(code: Int, action: Int) =
            MouseButtonEvent(InputConstants.Type.MOUSE.getOrCreate(code), code, action, 0)
        assertTrue(disengagePressed(side, button(4, InputConstants.PRESS), screenOpen = false))
        assertFalse(disengagePressed(side, button(4, InputConstants.RELEASE), screenOpen = false))
        assertFalse(disengagePressed(side, button(3, InputConstants.PRESS), screenOpen = false))
        assertFalse(disengagePressed(side, button(4, InputConstants.PRESS), screenOpen = true))
        val unbound = InputBind(InputConstants.UNKNOWN, InputBind.BindAction.TOGGLE, emptySet())
        assertFalse(disengagePressed(unbound, button(4, InputConstants.PRESS), screenOpen = false))
    }
    @Test fun `a disengage bind on a key fires on its press, with no screen open`() {
        val g = InputBind(InputConstants.Type.KEYSYM, InputConstants.KEY_G, InputBind.BindAction.TOGGLE)
        fun key(code: Int, action: Int) =
            KeyboardKeyEvent(InputConstants.Type.KEYSYM.getOrCreate(code), code, 0, action, 0)
        assertTrue(disengagePressed(g, key(InputConstants.KEY_G, InputConstants.PRESS), screenOpen = false))
        assertFalse(disengagePressed(g, key(InputConstants.KEY_G, InputConstants.REPEAT), screenOpen = false))
        assertFalse(disengagePressed(g, key(InputConstants.KEY_H, InputConstants.PRESS), screenOpen = false))
        assertFalse(disengagePressed(g, key(InputConstants.KEY_G, InputConstants.PRESS), screenOpen = true))
    }
}
