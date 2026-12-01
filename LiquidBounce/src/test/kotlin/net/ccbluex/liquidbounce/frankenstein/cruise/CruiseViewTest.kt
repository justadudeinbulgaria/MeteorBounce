package net.ccbluex.liquidbounce.frankenstein.cruise

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class CruiseViewTest {
    @Test fun `the statistics row lists only what happened, in a fixed order`() {
        assertEquals("No incidents", statsRow(0, TripCounters()))
        assertEquals("Rockets 3 · Replans 2 · Pauses 1 · Blocks -4 +2 · Lagbacks 1 · Touches 2",
            statsRow(1, TripCounters(3, 2, 4, 2, 1, 2)))
        assertEquals("Replans 5 · Blocks -1 +0", statsRow(0, TripCounters(replans = 5, blocksBroken = 1)))
    }
    @Test fun `the hint names the bind and the movement-key rule`() {
        assertEquals("Disengage: G · double-tap W", hintRow("G", MovementKeyDisengage.DOUBLE_TAP, "W"))
        assertEquals("Disengage: G · tap W", hintRow("G", MovementKeyDisengage.SINGLE_TAP, "W"))
        assertEquals("Disengage: G", hintRow("G", MovementKeyDisengage.OFF, "W"))
        assertEquals("Disengage: double-tap W", hintRow(null, MovementKeyDisengage.DOUBLE_TAP, "W"))
        assertNull(hintRow(null, MovementKeyDisengage.OFF, "W"))
    }
    @Test fun `the status slot shows the driver, the pause, the landing or the blocker`() {
        assertEquals("Flying", statusText(CruisePhase.ENGAGED, "Flying", null, null))
        assertEquals("Walking", statusText(CruisePhase.HOLDING, "Walking", null, null))
        assertEquals("Paused: eating", statusText(CruisePhase.PAUSED, "Walking", "eating", null))
        assertEquals("Landing…", statusText(CruisePhase.LANDING, "Flying", null, null))
        assertEquals("Off: FreeCam active", statusText(CruisePhase.OFF, "Walking", null, "FreeCam"))
    }
    @Test fun `the card lists what went wrong first, so a long row is cut at the routine counters`() {
        assertEquals("No incidents", cardStatsRow(0, TripCounters()))
        assertEquals("Lagbacks 1 · Touches 2 · Pauses 1 · Rockets 3 · Replans 2 · Blocks -4 +2",
            cardStatsRow(1, TripCounters(3, 2, 4, 2, 1, 2)))
        assertEquals("Touches 1 · Rockets 40 · Replans 12", cardStatsRow(0, TripCounters(rockets = 40, replans = 12, groundContacts = 1)))
    }
    @Test fun `the hint names only what ends the trip in the current phase`() {
        val full = "Disengage: G · double-tap W"
        assertEquals(full, phaseHint(CruisePhase.ENGAGED, "G", MovementKeyDisengage.DOUBLE_TAP, "W"))
        assertEquals(full, phaseHint(CruisePhase.HOLDING, "G", MovementKeyDisengage.DOUBLE_TAP, "W"))
        // Movement keys are the user's own during a pause and are ignored during a landing
        assertEquals("Disengage: G", phaseHint(CruisePhase.PAUSED, "G", MovementKeyDisengage.DOUBLE_TAP, "W"))
        assertEquals("Disengage: G", phaseHint(CruisePhase.LANDING, "G", MovementKeyDisengage.SINGLE_TAP, "W"))
        assertNull(phaseHint(CruisePhase.PAUSED, null, MovementKeyDisengage.DOUBLE_TAP, "W"))
        // The trip is already ended
        assertNull(phaseHint(CruisePhase.STOPPED, "G", MovementKeyDisengage.DOUBLE_TAP, "W"))
        // Idle: how the next trip can be ended
        assertEquals(full, phaseHint(CruisePhase.OFF, "G", MovementKeyDisengage.DOUBLE_TAP, "W"))
    }
}
