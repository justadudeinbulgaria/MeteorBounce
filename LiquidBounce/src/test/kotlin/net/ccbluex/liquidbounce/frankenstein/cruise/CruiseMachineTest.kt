package net.ccbluex.liquidbounce.frankenstein.cruise

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CruiseMachineTest {
    private fun inp(driving: Boolean = true, paused: Boolean = false, elytra: Boolean = false, leg: Boolean = false,
                    disengage: Boolean = false, ms: Long = 0, enabled: Boolean = true, blocked: String? = null) =
        CruiseInputs(enabled, blocked, driving, paused, elytra, leg, disengage, ms)
    private fun next(p: CruisePhase, i: CruiseInputs) = CruiseMachine.next(p, i)

    @Test fun `engages when a task drives and stays off when cruise is off or the camera is owned`() {
        assertEquals(CruisePhase.ENGAGED, next(CruisePhase.OFF, inp()))
        assertEquals(CruisePhase.OFF, next(CruisePhase.OFF, inp(enabled = false)))
        assertEquals(CruisePhase.OFF, next(CruisePhase.ENGAGED, inp(blocked = "FreeCam")))
        assertEquals(CruisePhase.OFF, next(CruisePhase.OFF, inp(driving = false)))
        assertEquals(CruisePhase.OFF, next(CruisePhase.ENGAGED, inp(disengage = true, blocked = "FreeLook")))
        assertEquals(CruisePhase.OFF, next(CruisePhase.ENGAGED, inp(disengage = true, enabled = false)))
    }
    @Test fun `a real arrival hands back at once, a known next leg holds for three seconds`() {
        assertEquals(CruisePhase.OFF, next(CruisePhase.ENGAGED, inp(driving = false)))
        assertEquals(CruisePhase.HOLDING, next(CruisePhase.ENGAGED, inp(driving = false, leg = true)))
        assertEquals(CruisePhase.HOLDING, next(CruisePhase.HOLDING, inp(driving = false, leg = true, ms = 3000)))
        assertEquals(CruisePhase.OFF, next(CruisePhase.HOLDING, inp(driving = false, leg = true, ms = 3001)))
        assertEquals(CruisePhase.OFF, next(CruisePhase.HOLDING, inp(driving = false, leg = false, ms = 100)))
        assertEquals(CruisePhase.ENGAGED, next(CruisePhase.HOLDING, inp()))
        assertEquals(CruisePhase.OFF, next(CruisePhase.OFF, inp(driving = false, leg = true)))
        assertEquals(CruisePhase.OFF, next(CruisePhase.PAUSED, inp(driving = false, paused = true, leg = true)))
        assertEquals(CruisePhase.OFF, next(CruisePhase.STOPPED, inp(driving = false, leg = true)))
    }
    @Test fun `a pause gives control back and a resume takes it again`() {
        assertEquals(CruisePhase.PAUSED, next(CruisePhase.ENGAGED, inp(paused = true)))
        assertEquals(CruisePhase.ENGAGED, next(CruisePhase.PAUSED, inp()))
        assertEquals(CruisePhase.OFF, next(CruisePhase.PAUSED, inp(driving = false, paused = true)))
    }
    @Test fun `a pause in the air keeps the view until the pilot is down`() {
        assertEquals(CruisePhase.ENGAGED, next(CruisePhase.ENGAGED, inp(paused = true, elytra = true)))
        assertEquals(CruisePhase.PAUSED, next(CruisePhase.ENGAGED, inp(paused = true, elytra = false)))
    }
    @Test fun `the hand-back writes the body only when the user gets the controls`() {
        assertTrue(CruiseMachine.handBackWrites(CruisePhase.PAUSED, driving = true))
        assertTrue(CruiseMachine.handBackWrites(CruisePhase.STOPPED, driving = true))
        assertTrue(CruiseMachine.handBackWrites(CruisePhase.OFF, driving = false))
        assertFalse(CruiseMachine.handBackWrites(CruisePhase.OFF, driving = true))
        for (p in CruisePhase.entries.filter { it.holdsView }) assertFalse(CruiseMachine.handBackWrites(p, driving = true))
    }
    @Test fun `disengage on the ground stops, in the air it holds until landed`() {
        assertEquals(CruisePhase.STOPPED, next(CruisePhase.ENGAGED, inp(disengage = true)))
        assertEquals(CruisePhase.STOPPED, next(CruisePhase.PAUSED, inp(paused = true, disengage = true)))
        assertEquals(CruisePhase.LANDING, next(CruisePhase.ENGAGED, inp(elytra = true, disengage = true)))
        assertEquals(CruisePhase.LANDING, next(CruisePhase.LANDING, inp(elytra = true)))
        assertEquals(CruisePhase.OFF, next(CruisePhase.LANDING, inp(driving = false)))
        assertEquals(CruisePhase.STOPPED, next(CruisePhase.LANDING, inp(driving = true)))
        assertEquals(CruisePhase.OFF, next(CruisePhase.OFF, inp(driving = false, disengage = true)))
    }
    @Test fun `a cruise that goes off after a disengage ends its trip for good, any other end can be continued`() {
        assertTrue(CruiseMachine.endsTrip(CruisePhase.STOPPED))
        assertTrue(CruiseMachine.endsTrip(CruisePhase.LANDING))
        for (p in listOf(CruisePhase.ENGAGED, CruisePhase.PAUSED, CruisePhase.HOLDING, CruisePhase.OFF)) {
            assertFalse(CruiseMachine.endsTrip(p), p.name)
        }
    }
    @Test fun `a stale active tick after a stop does not re-engage, a task that outlives the cap does`() {
        assertEquals(CruisePhase.STOPPED, next(CruisePhase.STOPPED, inp(ms = 50)))
        assertEquals(CruisePhase.STOPPED, next(CruisePhase.STOPPED, inp(ms = 3000)))
        assertEquals(CruisePhase.OFF, next(CruisePhase.STOPPED, inp(driving = false, ms = 50)))
        assertEquals(CruisePhase.ENGAGED, next(CruisePhase.STOPPED, inp(ms = 3001)))
    }
    @Test fun `the eat pause is suppressed only while cruise has the trip`() {
        for (p in CruisePhase.entries) assertFalse(CruiseMachine.suppressesEatPause(false, p))
        assertTrue(CruiseMachine.suppressesEatPause(true, CruisePhase.ENGAGED))
        assertTrue(CruiseMachine.suppressesEatPause(true, CruisePhase.PAUSED))
        assertTrue(CruiseMachine.suppressesEatPause(true, CruisePhase.HOLDING))
        assertTrue(CruiseMachine.suppressesEatPause(true, CruisePhase.LANDING))
        assertFalse(CruiseMachine.suppressesEatPause(true, CruisePhase.OFF))
        assertFalse(CruiseMachine.suppressesEatPause(true, CruisePhase.STOPPED))
    }
    @Test fun `a trip that cruise takes on this tick already counts as its own for the eat pause`() {
        assertTrue(CruiseMachine.engagesThisTick(enabled = true, blocked = false, driving = true, phase = CruisePhase.OFF, phaseMs = 0))
        assertFalse(CruiseMachine.engagesThisTick(enabled = false, blocked = false, driving = true, phase = CruisePhase.OFF, phaseMs = 0))
        assertFalse(CruiseMachine.engagesThisTick(enabled = true, blocked = true, driving = true, phase = CruisePhase.OFF, phaseMs = 0))
        assertFalse(CruiseMachine.engagesThisTick(enabled = true, blocked = false, driving = false, phase = CruisePhase.OFF, phaseMs = 0))
        // A stopped trip is the user's: its eat pause works as without Cruise
        for (ms in listOf(0L, CruiseMachine.HOLD_MS)) {
            assertFalse(CruiseMachine.engagesThisTick(true, blocked = false, driving = true, phase = CruisePhase.STOPPED, phaseMs = ms))
        }
        // Whenever it holds, the machine does leave OFF on this tick
        for (paused in listOf(false, true)) for (elytra in listOf(false, true)) for (leg in listOf(false, true)) {
            val i = inp(paused = paused, elytra = elytra, leg = leg, disengage = true)
            assertTrue(CruiseMachine.suppressesEatPause(true, next(CruisePhase.OFF, i)), i.toString())
        }
    }
    @Test fun `a stopped task that cruise takes back on this tick is not paused by a bite`() {
        val over = CruiseMachine.HOLD_MS + 1
        assertTrue(CruiseMachine.engagesThisTick(true, blocked = false, driving = true, phase = CruisePhase.STOPPED, phaseMs = over))
        assertFalse(CruiseMachine.engagesThisTick(false, blocked = false, driving = true, phase = CruisePhase.STOPPED, phaseMs = over))
        assertFalse(CruiseMachine.engagesThisTick(true, blocked = true, driving = true, phase = CruisePhase.STOPPED, phaseMs = over))
        assertFalse(CruiseMachine.engagesThisTick(true, blocked = false, driving = false, phase = CruisePhase.STOPPED, phaseMs = over))
    }
    @Test fun `no tick takes a trip from the user without the eat pause being off on that tick`() {
        val caps = listOf(0L, CruiseMachine.HOLD_MS, CruiseMachine.HOLD_MS + 1)
        // Every reading of the machine's inputs: six flags and the three sides of the cap
        val readings = (0 until 64).flatMap { bits ->
            fun bit(n: Int) = bits shr n and 1 == 1
            caps.map { inp(bit(0), bit(1), bit(2), bit(3), ms = it, enabled = bit(4), blocked = "FreeLook".takeIf { bit(5) }) }
        }
        var taken = 0
        for (from in listOf(CruisePhase.OFF, CruisePhase.STOPPED)) for (reading in readings) {
            // A stopped trip takes no second disengage: requestDisengage returns in STOPPED
            val i = reading.copy(disengage = from == CruisePhase.OFF)
            val told = CruiseMachine.engagesThisTick(i.enabled, i.blockedBy != null, i.driving, from, i.phaseMs)
            assertEquals(CruiseMachine.suppressesEatPause(i.enabled, next(from, i)), told, "$from $i")
            if (told) taken++
        }
        // 8 readings of the other flags: at each side of the cap from OFF, past it from STOPPED
        assertEquals(3 * 8 + 8, taken)
    }

    @Test
    fun `a brand-new task started after disengage re-engages immediately from STOPPED while stale stops hold`() {
        // Same stopping task stays STOPPED for up to HOLD_MS
        assertEquals(CruisePhase.STOPPED, next(CruisePhase.STOPPED, inp(ms = 50).copy(newTaskStarted = false)))
        assertFalse(
            CruiseMachine.engagesThisTick(
                enabled = true,
                blocked = false,
                driving = true,
                phase = CruisePhase.STOPPED,
                phaseMs = 50,
                newTaskStarted = false,
            ),
        )

        // A brand-new task (newer BaritoneService.taskEpoch) breaks out of STOPPED immediately
        assertEquals(CruisePhase.ENGAGED, next(CruisePhase.STOPPED, inp(ms = 50).copy(newTaskStarted = true)))
        assertTrue(
            CruiseMachine.engagesThisTick(
                enabled = true,
                blocked = false,
                driving = true,
                phase = CruisePhase.STOPPED,
                phaseMs = 50,
                newTaskStarted = true,
            ),
        )
        assertFalse(
            CruiseMachine.engagesThisTick(
                enabled = false,
                blocked = false,
                driving = true,
                phase = CruisePhase.STOPPED,
                phaseMs = 50,
                newTaskStarted = true,
            ),
        )
        assertFalse(
            CruiseMachine.engagesThisTick(
                enabled = true,
                blocked = true,
                driving = true,
                phase = CruisePhase.STOPPED,
                phaseMs = 50,
                newTaskStarted = true,
            ),
        )
    }
}
