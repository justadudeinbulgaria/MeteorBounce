package net.ccbluex.liquidbounce.frankenstein.cruise

import net.ccbluex.liquidbounce.event.events.MouseRotationEvent
import kotlin.math.abs
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CruiseAnglesTest {
    @Test
    fun `seeding takes the current view and turning follows vanilla scale`() {
        val a = CruiseAngles()
        a.seed(10f, 20f)
        a.turn(100.0, -200.0)
        assertEquals(25f, a.yaw, 1e-4f)
        assertEquals(-10f, a.pitch, 1e-4f)
    }

    /** How far [yaw] is from [heading], the short way round. */
    private fun off(yaw: Float, heading: Float): Float = abs(((heading - yaw) % 360f + 540f) % 360f - 180f)

    @Test
    fun `pitch is clamped to 90 degrees both ways`() {
        val a = CruiseAngles()
        a.seed(0f, 0f)
        a.turn(0.0, 10_000.0)
        assertEquals(90f, a.pitch)
        a.turn(0.0, -100_000.0)
        assertEquals(-90f, a.pitch)
    }

    @Test
    fun `consume leaves nothing for later handlers`() {
        val a = CruiseAngles()
        a.seed(0f, 0f)
        val e = MouseRotationEvent(40.0, 20.0)
        a.consume(e)
        assertEquals(6f, a.yaw, 1e-4f)
        assertEquals(3f, a.pitch, 1e-4f)
        assertEquals(0.0, e.cursorDeltaX)
        assertEquals(0.0, e.cursorDeltaY)
        assertTrue(e.isCancelled)
    }

    @Test
    fun `an untouched view comes round behind the player, starting and turning gently`() {
        val a = CruiseAngles()
        a.seed(-90f, 12f)
        var last = a.yaw
        var lastStep = 0f
        repeat(50) {
            a.follow(90f, 60)
            val step = abs(a.yaw - last)
            assertTrue(step <= 6.0001f, "step $step")
            assertTrue(step <= lastStep + 1.0001f, "step $step after $lastStep")
            lastStep = step
            last = a.yaw
        }
        // 180 degrees round, the short way either side, resting inside the slack; the pitch is the user's
        assertTrue(off(a.yaw, 90f) <= 13f, "yaw ${a.yaw}")
        assertEquals(12f, a.pitch)
        assertFalse(a.touched)
    }

    @Test
    fun `a heading within the slack never moves the view`() {
        val a = CruiseAngles()
        a.seed(0f, 0f)
        repeat(100) { a.follow(12f, 60) }
        repeat(100) { a.follow(-11f, 60) }
        assertEquals(0f, a.yaw)
    }

    @Test
    fun `a followed view takes the short way across the wrap`() {
        val a = CruiseAngles()
        a.seed(170f, 5f)
        repeat(40) { a.follow(-170f, 60) }
        // 20 degrees on through 180, resting 12 short of the heading
        assertEquals(178f, a.yaw, 1f)
        assertEquals(5f, a.pitch)
    }

    @Test
    fun `a mouse movement holds the view for the delay, then it eases back behind the player`() {
        val a = CruiseAngles()
        a.seed(0f, 0f)
        a.turn(40.0, 0.0)
        assertTrue(a.touched)
        repeat(59) { a.follow(90f, 60) }
        assertEquals(6f, a.yaw, 1e-4f)
        a.follow(90f, 60)
        assertTrue(a.yaw > 6f && a.yaw <= 7.0001f, "yaw ${a.yaw}")
        repeat(60) { a.follow(90f, 60) }
        assertTrue(off(a.yaw, 90f) <= 13f, "yaw ${a.yaw}")
    }

    @Test
    fun `a mouse movement during the easing back stops it for the whole delay again`() {
        val a = CruiseAngles()
        a.seed(0f, 0f)
        a.turn(40.0, 0.0)
        repeat(65) { a.follow(90f, 60) }
        val eased = a.yaw
        assertTrue(eased > 6f)
        a.turn(-20.0, 0.0)
        repeat(59) { a.follow(90f, 60) }
        assertEquals(eased - 3f, a.yaw, 1e-4f)
        // It starts gently again: the speed it had is gone
        a.follow(90f, 60)
        assertTrue(a.yaw > eased - 3f && a.yaw <= eased - 2f + 1e-4f, "yaw ${a.yaw}")
    }

    @Test
    fun `with no delay a touched view never turns by itself until it is taken anew`() {
        val a = CruiseAngles()
        a.seed(0f, 0f)
        a.follow(null, 0)
        assertEquals(0f, a.yaw)
        a.consume(MouseRotationEvent(40.0, 0.0))
        repeat(1000) { a.follow(90f, 0) }
        assertEquals(6f, a.yaw, 1e-4f)
        // A mouse event that moved nothing is no choice; taking the view anew follows again
        a.seed(0f, 0f)
        a.consume(MouseRotationEvent(0.0, 0.0))
        assertFalse(a.touched)
        repeat(5) { a.follow(90f, 0) }
        assertTrue(a.yaw > 0f)
    }

    @Test
    fun `a mouse event that moves nothing does not restart the delay`() {
        val a = CruiseAngles()
        a.seed(0f, 0f)
        a.turn(40.0, 0.0)
        repeat(59) { a.follow(90f, 60) }
        a.turn(0.0, 0.0)
        a.follow(90f, 60)
        assertTrue(a.yaw > 6f)
    }

    @Test
    fun `the vanishing rest of a smoothed mouse movement is no mouse movement`() {
        val a = CruiseAngles()
        a.seed(0f, 0f)
        a.turn(1e-12, -1e-12)
        assertFalse(a.touched)

        a.turn(40.0, 0.0)
        repeat(59) { a.follow(90f, 60) }
        a.turn(1e-12, 1e-12)
        a.follow(90f, 60)
        assertTrue(a.yaw > 6f)
    }

    @Test
    fun `the delay runs while there is no travel, so the view goes behind as soon as travel resumes`() {
        val a = CruiseAngles()
        a.seed(0f, 0f)
        a.turn(40.0, 0.0)
        repeat(60) { a.follow(null, 60) }
        assertEquals(6f, a.yaw, 1e-4f)
        a.follow(90f, 60)
        assertTrue(a.yaw > 6f)
    }

    @Test
    fun `a stop in the travel starts the next turn gently`() {
        val a = CruiseAngles()
        a.seed(0f, 0f)
        repeat(8) { a.follow(170f, 60) }
        val before = a.yaw
        a.follow(null, 60)
        assertEquals(before, a.yaw)
        a.follow(170f, 60)
        assertEquals(before + 1f, a.yaw, 1e-4f)
    }

    @Test
    fun `a followed turn is drawn smoothly between ticks, and a mouse turn at once`() {
        val a = CruiseAngles()
        a.seed(0f, 0f)
        a.follow(40f, 60)
        assertEquals(1f, a.yaw, 1e-4f)
        assertEquals(0f, a.yawAt(0f), 1e-4f)
        assertEquals(0.5f, a.yawAt(0.5f), 1e-4f)
        assertEquals(1f, a.yawAt(1f), 1e-4f)
        a.turn(20.0, 0.0)
        assertEquals(3.5f, a.yawAt(0.5f), 1e-4f)
        a.follow(40f, 60)
        assertEquals(a.yaw, a.yawAt(0.3f), 1e-4f)
    }

    @Test
    fun `the travel heading is the yaw of the movement, and there is none while standing or creeping`() {
        assertEquals(-90f, CruiseAngles.travelYaw(0.2, 0.0)!!, 1e-3f)
        assertEquals(90f, CruiseAngles.travelYaw(-0.2, 0.0)!!, 1e-3f)
        assertEquals(0f, CruiseAngles.travelYaw(0.0, 0.2)!!, 1e-3f)
        assertEquals(180f, kotlin.math.abs(CruiseAngles.travelYaw(0.0, -0.2)!!), 1e-3f)
        assertEquals(null, CruiseAngles.travelYaw(0.0, 0.0))
        assertEquals(null, CruiseAngles.travelYaw(0.02, 0.03))
    }

    @Test
    fun `hand-back waits for the steering rotation to expire, at most five ticks`() {
        assertFalse(CruiseAngles.handBackDue(rotationActive = true, inputsOverridden = false, ticksWaited = 4))
        assertTrue(CruiseAngles.handBackDue(rotationActive = true, inputsOverridden = false, ticksWaited = 5))
        assertTrue(CruiseAngles.handBackDue(rotationActive = false, inputsOverridden = false, ticksWaited = 0))
    }

    @Test
    fun `hand-back waits while an automation still feeds the movement input, at most five ticks`() {
        // Written earlier, the body would turn to the camera and the automation's last input would move it that way
        assertFalse(CruiseAngles.handBackDue(rotationActive = false, inputsOverridden = true, ticksWaited = 0))
        assertFalse(CruiseAngles.handBackDue(rotationActive = false, inputsOverridden = true, ticksWaited = 4))
        assertTrue(CruiseAngles.handBackDue(rotationActive = false, inputsOverridden = true, ticksWaited = 5))
        assertTrue(CruiseAngles.handBackDue(rotationActive = true, inputsOverridden = true, ticksWaited = 5))
    }
}
