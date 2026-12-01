package net.ccbluex.liquidbounce.frankenstein.cruise

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CruiseTapDetectorTest {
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
}
