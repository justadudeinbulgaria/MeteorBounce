package net.ccbluex.liquidbounce.frankenstein.cruise

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CruiseTripTest {
    private fun s(t: Long, x: Double, paused: Boolean = false, remaining: Double? = null, eta: Int? = null,
                  c: TripCounters = TripCounters()) = TripSample(t, x, 64.0, 0.0, paused, remaining, eta, c)

    @Test fun `distance and time accumulate while cruising`() {
        val trip = CruiseTrip(); trip.begin("user", 0)
        trip.sample(s(0, 0.0)); trip.sample(s(50, 0.25)); trip.sample(s(100, 0.5, remaining = 9.5))
        val v = trip.view()
        assertEquals(100, v.cruisedMs); assertEquals(0.5, v.travelled, 1e-9)
        assertEquals(5.0, v.averageSpeed, 1e-9); assertEquals(0.05f, v.progress!!, 1e-4f)
    }
    @Test fun `a task that starts within three seconds with the same owner continues the trip`() {
        val trip = CruiseTrip(); trip.begin("user", 0)
        trip.sample(s(0, 0.0)); trip.sample(s(50, 1.0)); trip.end(50)
        trip.begin("user", 3050); trip.sample(s(3050, 1.0)); trip.sample(s(3100, 2.0))
        assertEquals(2.0, trip.view().travelled, 1e-9); assertEquals(100, trip.view().cruisedMs)
    }
    @Test fun `a later task or another owner starts a new trip`() {
        val trip = CruiseTrip(); trip.begin("user", 0)
        trip.sample(s(0, 0.0)); trip.sample(s(50, 1.0)); trip.end(50)
        trip.begin("user", 3051); trip.sample(s(3051, 1.0))
        assertEquals(0.0, trip.view().travelled)
        // Distance before the owner changes, so that a trip that wrongly went on would show 2.0 and 100.
        trip.sample(s(3101, 2.0)); trip.end(3101)
        trip.begin("queue", 3110); trip.sample(s(3110, 2.0)); trip.sample(s(3160, 3.0))
        assertEquals(1.0, trip.view().travelled, 1e-9); assertEquals(50, trip.view().cruisedMs)
    }
    @Test fun `a trip that was ended for good is not continued, however soon the next task starts`() {
        val trip = CruiseTrip(); trip.begin("user", 0)
        trip.sample(s(0, 0.0)); trip.sample(s(50, 1.0)); trip.end(50, final = true)
        // The totals stay readable until the next task begins
        assertEquals(1.0, trip.view().travelled, 1e-9)
        trip.begin("user", 60); trip.sample(s(60, 1.0)); trip.sample(s(110, 1.5))
        assertEquals(0.5, trip.view().travelled, 1e-9); assertEquals(50, trip.view().cruisedMs)
    }
    @Test fun `paused time is counted apart and pauses are counted once each`() {
        val trip = CruiseTrip(); trip.begin("user", 0)
        trip.sample(s(0, 0.0)); trip.sample(s(50, 0.2)); trip.sample(s(100, 3.0, paused = true))
        trip.sample(s(150, 6.0, paused = true)); trip.sample(s(200, 6.2))
        val v = trip.view()
        assertEquals(100, v.cruisedMs); assertEquals(100, v.pausedMs); assertEquals(1, v.pauses)
        assertEquals(0.4, v.travelled, 1e-9)
    }
    @Test fun `a teleport adds no distance`() {
        val trip = CruiseTrip(); trip.begin("user", 0)
        trip.sample(s(0, 0.0)); trip.sample(s(50, 500.0)); trip.sample(s(100, 500.3))
        assertEquals(0.3, trip.view().travelled, 1e-9)
        assertEquals(6.0, trip.view().speed, 1e-9)
    }
    @Test fun `two samples in the same millisecond leave the speed finite`() {
        val trip = CruiseTrip(); trip.begin("user", 0)
        trip.sample(s(0, 0.0)); trip.sample(s(50, 0.25)); trip.sample(s(50, 0.5)); trip.sample(s(100, 0.75))
        val v = trip.view()
        assertTrue(v.speed.isFinite()); assertEquals(5.0, v.speed, 1e-9)
        assertEquals(0.75, v.travelled, 1e-9); assertEquals(100, v.cruisedMs)
    }
    @Test fun `catch-up ticks after a hitch do not spike the speed`() {
        val trip = CruiseTrip(); trip.begin("user", 0)
        trip.sample(s(0, 0.0)); trip.sample(s(50, 0.25)); trip.sample(s(550, 0.5))
        trip.sample(s(551, 0.75)); trip.sample(s(552, 1.0))
        val v = trip.view()
        assertEquals(5.0, v.speed, 1e-9); assertEquals(1.0, v.travelled, 1e-9); assertEquals(552, v.cruisedMs)
    }
    @Test fun `speed starts at the first step and is smoothed after it`() {
        val trip = CruiseTrip(); trip.begin("user", 0)
        trip.sample(s(0, 0.0)); trip.sample(s(50, 0.25))
        assertEquals(5.0, trip.view().speed, 1e-9)
        trip.sample(s(100, 0.75)); trip.sample(s(150, 1.25))
        assertEquals(5.95, trip.view().speed, 1e-9)
    }
    @Test fun `counters are per trip and survive a source reset`() {
        val trip = CruiseTrip(); trip.begin("user", 0)
        trip.sample(s(0, 0.0, c = TripCounters(rockets = 7, lagbacks = 4, groundContacts = 2)))
        trip.sample(s(50, 0.1, c = TripCounters(rockets = 9, lagbacks = 4, groundContacts = 3)))
        trip.sample(s(100, 0.2, c = TripCounters(rockets = 9, lagbacks = 1, groundContacts = 0)))
        val c = trip.view().counters
        assertEquals(2, c.rockets); assertEquals(1, c.lagbacks); assertEquals(1, c.groundContacts)
    }
    @Test fun `time left prefers Baritone's ETA and falls back to distance over speed`() {
        assertEquals(30, CruiseTrip.timeLeftSeconds(600, 1000.0, 20.0))
        assertEquals(50, CruiseTrip.timeLeftSeconds(null, 1000.0, 20.0))
        assertNull(CruiseTrip.timeLeftSeconds(null, 1000.0, 0.49))
        assertNull(CruiseTrip.timeLeftSeconds(null, null, 20.0))
    }
}
