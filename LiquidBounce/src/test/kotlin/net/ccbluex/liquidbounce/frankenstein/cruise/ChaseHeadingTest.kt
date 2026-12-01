package net.ccbluex.liquidbounce.frankenstein.cruise

import net.minecraft.client.CameraType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class ChaseHeadingTest {

    private fun walk(h: ChaseHeading, ticks: Int, dx: Double, dz: Double): Float? {
        var last: Float? = null
        repeat(ticks) { last = h.sample(dx, dz) }
        return last
    }

    @Test
    fun `a steady walk gives its own heading after a few ticks`() {
        val h = ChaseHeading()
        assertNull(h.sample(-0.2, 0.0))
        assertNull(h.sample(-0.2, 0.0))
        assertEquals(90f, h.sample(-0.2, 0.0)!!, 1e-3f)
        assertEquals(90f, walk(h, 40, -0.2, 0.0)!!, 1e-3f)
    }

    @Test
    fun `a diagonal staircase zig-zag stays near the diagonal`() {
        val h = ChaseHeading()
        // Legs of 5 ticks along +z (yaw 0) and -x (yaw 90): the diagonal is yaw 45
        repeat(4) {
            walk(h, 5, 0.0, 0.2)
            walk(h, 5, -0.2, 0.0)
        }
        repeat(6) { leg ->
            repeat(5) {
                val yaw = if (leg % 2 == 0) h.sample(0.0, 0.2) else h.sample(-0.2, 0.0)
                assertNotNull(yaw)
                assertTrue(abs(yaw!! - 45f) <= 15f, "yaw $yaw")
            }
        }
    }

    @Test
    fun `a corner is followed after the smoothing lag`() {
        val h = ChaseHeading()
        walk(h, 40, 0.0, 0.2)
        assertTrue(abs(walk(h, 5, -0.2, 0.0)!! - 90f) > 45f)
        assertEquals(90f, walk(h, 40, -0.2, 0.0)!!, 2f)
    }

    @Test
    fun `a stop gives no heading within a second`() {
        val h = ChaseHeading()
        walk(h, 40, 0.28, 0.0)
        assertNull(walk(h, 20, 0.0, 0.0))
    }

    @Test
    fun `a jump of more than five blocks is not averaged and clears the average`() {
        val h = ChaseHeading()
        walk(h, 40, 0.0, 0.2)
        assertNull(h.sample(6.0, 0.0))
        // Nothing of the walk or of the jump is left
        assertNull(h.sample(-0.2, 0.0))
        assertEquals(90f, walk(h, 3, -0.2, 0.0)!!, 1e-3f)
    }

    @Test
    fun `fast travel below five blocks a tick is a heading`() {
        val h = ChaseHeading()
        assertEquals(-90f, h.sample(4.9, 0.0)!!, 1e-3f)
    }

    @Test
    fun `reset clears the average, and a creep gives no heading`() {
        val h = ChaseHeading()
        walk(h, 40, 0.0, 0.2)
        h.reset()
        assertNull(h.sample(0.0, 0.2))
        assertNull(walk(ChaseHeading(), 200, 0.03, 0.03))
    }

    @Test
    fun `the view follows only with the setting on, while the trip runs, from behind`() {
        assertEquals(6, CruisePhase.entries.size)
        assertEquals(3, CameraType.entries.size)
        for (enabled in listOf(true, false)) {
            for (phase in CruisePhase.entries) {
                for (perspective in CameraType.entries) {
                    val expected = enabled && phase == CruisePhase.ENGAGED &&
                        perspective == CameraType.THIRD_PERSON_BACK
                    assertEquals(expected, chaseFollows(enabled, phase, perspective), "$enabled $phase $perspective")
                }
            }
        }
        assertTrue(chaseFollows(true, CruisePhase.ENGAGED, CameraType.THIRD_PERSON_BACK))
        assertFalse(chaseFollows(true, CruisePhase.HOLDING, CameraType.THIRD_PERSON_BACK))
        assertFalse(chaseFollows(true, CruisePhase.LANDING, CameraType.THIRD_PERSON_BACK))
    }
}
