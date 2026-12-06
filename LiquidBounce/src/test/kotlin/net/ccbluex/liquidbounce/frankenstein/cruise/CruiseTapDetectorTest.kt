package net.ccbluex.liquidbounce.frankenstein.cruise

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test

class CruiseTapDetectorTest {
    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    private val d = CruiseTapDetector()

    private fun press(k: CruiseKey, at: Long, mode: MovementKeyDisengage = MovementKeyDisengage.DOUBLE_TAP) =
        d.onKey(k, pressed = true, nowMs = at, mode = mode, windowMs = 350)

    @Test
    fun `two presses of one key inside the window disengage`() {
        assertFalse(press(CruiseKey.FORWARD, 1000))
        assertTrue(press(CruiseKey.FORWARD, 1350))
    }

    @Test
    fun `a second press after the window starts a new count`() {
        assertFalse(press(CruiseKey.FORWARD, 1000))
        assertFalse(press(CruiseKey.FORWARD, 1351))
        assertTrue(press(CruiseKey.FORWARD, 1500))
    }

    @Test
    fun `two different keys do not disengage`() {
        assertFalse(press(CruiseKey.FORWARD, 1000))
        assertFalse(press(CruiseKey.LEFT, 1100))
        assertFalse(press(CruiseKey.FORWARD, 1200))
    }

    @Test
    fun `a repeat neither counts nor clears the first press`() {
        assertFalse(press(CruiseKey.JUMP, 1000))
        assertFalse(
            d.onKey(
                CruiseKey.JUMP,
                pressed = false,
                nowMs = 1100,
                mode = MovementKeyDisengage.DOUBLE_TAP,
                windowMs = 350
            )
        )
        assertTrue(press(CruiseKey.JUMP, 1300))
    }

    @Test
    fun `single tap disengages on the first press and off never does`() {
        assertTrue(press(CruiseKey.BACK, 1000, MovementKeyDisengage.SINGLE_TAP))
        d.reset()
        assertFalse(press(CruiseKey.BACK, 1000, MovementKeyDisengage.OFF))
        assertFalse(press(CruiseKey.BACK, 1100, MovementKeyDisengage.OFF))
    }

    @Test
    fun `the disengaging key stays suppressed until it is released`() {
        press(CruiseKey.FORWARD, 1000)
        press(CruiseKey.FORWARD, 1200)
        assertEquals(CruiseKey.FORWARD, d.suppressed)
        d.onRelease(CruiseKey.LEFT)
        assertEquals(CruiseKey.FORWARD, d.suppressed)
        d.onRelease(CruiseKey.FORWARD)
        assertNull(d.suppressed)
    }

    @Test
    fun `CruiseInput withholds movement while viewHeld and clears suppressed key on screen open or world change`() {
        val oldDrivers = BaritoneService.stopDrivers
        BaritoneService.stopDrivers = {}
        try {
            // Holding (including handBackPending when viewHeld == true) suppresses all player movement input
            val heldEvent = MovementInputEvent(DirectionalInput.FORWARDS, jump = true, sneak = true)
            CruiseInput.applyMovement(heldEvent, holding = true, screenOpen = false)
            assertEquals(DirectionalInput.NONE, heldEvent.directionalInput)
            assertFalse(heldEvent.jump)
            assertFalse(heldEvent.sneak)

            // Double-tap FORWARD while ENGAGED disengages and sets suppressedKey
            CruiseController.enter(CruisePhase.ENGAGED, 0f, 0f, 1_000L)
            CruiseInput.onMovementKey(
                CruiseKey.FORWARD, pressed = true, released = false, screenOpen = false,
                mode = MovementKeyDisengage.DOUBLE_TAP, doubleTapWindowMs = 400,
            )
            CruiseInput.onMovementKey(
                CruiseKey.FORWARD, pressed = true, released = false, screenOpen = false,
                mode = MovementKeyDisengage.DOUBLE_TAP, doubleTapWindowMs = 400,
            )
            assertEquals(CruiseKey.FORWARD, CruiseInput.suppressedKey)

            // Opening a screen clears the suppressed key so it cannot stick permanently
            val screenEvent = MovementInputEvent(DirectionalInput.FORWARDS, jump = false, sneak = false)
            CruiseInput.applyMovement(screenEvent, holding = false, screenOpen = true)
            assertNull(CruiseInput.suppressedKey)

            // Re-engage, suppress again, and verify WorldChangeEvent clears suppressedKey
            CruiseController.reset(2_000L)
            CruiseController.enter(CruisePhase.ENGAGED, 0f, 0f, 3_000L)
            CruiseInput.onMovementKey(
                CruiseKey.LEFT, pressed = true, released = false, screenOpen = false,
                mode = MovementKeyDisengage.DOUBLE_TAP, doubleTapWindowMs = 400,
            )
            CruiseInput.onMovementKey(
                CruiseKey.LEFT, pressed = true, released = false, screenOpen = false,
                mode = MovementKeyDisengage.DOUBLE_TAP, doubleTapWindowMs = 400,
            )
            assertEquals(CruiseKey.LEFT, CruiseInput.suppressedKey)

            EventManager.callEvent(WorldChangeEvent(null))
            assertNull(CruiseInput.suppressedKey)
        } finally {
            CruiseController.reset(4_000L)
            BaritoneService.stopDrivers = oldDrivers
        }
    }
}
