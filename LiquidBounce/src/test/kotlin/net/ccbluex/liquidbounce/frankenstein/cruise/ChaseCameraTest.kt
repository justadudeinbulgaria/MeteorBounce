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
package net.ccbluex.liquidbounce.frankenstein.cruise

import net.minecraft.client.CameraType
import net.minecraft.client.CameraType.FIRST_PERSON
import net.minecraft.client.CameraType.THIRD_PERSON_BACK
import net.minecraft.client.CameraType.THIRD_PERSON_FRONT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ChaseCameraTest {
    /** The game as the controller sees it: applies what the chase camera asks for. */
    private class Game(var perspective: CameraType = FIRST_PERSON, var enabled: Boolean = true) {
        val chase = ChaseCamera()

        /** [driving] matters on OFF ticks only: whether a task still drives while the cruise is off. */
        fun tick(phase: CruisePhase, newTrip: Boolean = true, driving: Boolean = false): CameraType? =
            chase.tick(ChaseInputs(enabled, phase, newTrip, perspective, driving))?.also { perspective = it }

        /** Runs [phase] for a few ticks; returns the perspective afterwards. */
        fun run(phase: CruisePhase, newTrip: Boolean = true, driving: Boolean = false): CameraType {
            repeat(3) { tick(phase, newTrip, driving) }
            return perspective
        }
    }

    @Test fun `engaging in first person goes behind the player, the end of the cruise puts first person back`() {
        val g = Game()
        assertNull(g.tick(CruisePhase.OFF))
        assertEquals(THIRD_PERSON_BACK, g.tick(CruisePhase.ENGAGED))
        assertNull(g.tick(CruisePhase.ENGAGED))
        assertEquals(THIRD_PERSON_BACK, g.run(CruisePhase.HOLDING))
        assertEquals(THIRD_PERSON_BACK, g.run(CruisePhase.ENGAGED))
        assertEquals(FIRST_PERSON, g.tick(CruisePhase.OFF))
        assertNull(g.tick(CruisePhase.OFF))
    }

    @Test fun `engaging in third person changes nothing and restores nothing`() {
        for (own in listOf(THIRD_PERSON_BACK, THIRD_PERSON_FRONT)) {
            val g = Game(own)
            assertNull(g.tick(CruisePhase.ENGAGED))
            assertEquals(own, g.run(CruisePhase.ENGAGED))
            assertNull(g.tick(CruisePhase.OFF))
            assertEquals(own, g.perspective)
        }
    }

    @Test fun `a perspective the user picked with V during the cruise is kept after it`() {
        for (picked in listOf(THIRD_PERSON_FRONT, FIRST_PERSON)) {
            val g = Game()
            g.run(CruisePhase.ENGAGED)
            g.perspective = picked
            assertEquals(picked, g.run(CruisePhase.ENGAGED))
            assertNull(g.tick(CruisePhase.OFF))
            assertEquals(picked, g.perspective)
        }
    }

    @Test fun `V all the way round to third person back is still the user's choice`() {
        val g = Game()
        g.run(CruisePhase.ENGAGED)
        for (step in listOf(THIRD_PERSON_FRONT, FIRST_PERSON, THIRD_PERSON_BACK)) {
            g.perspective = step
            assertNull(g.tick(CruisePhase.ENGAGED))
        }
        assertNull(g.tick(CruisePhase.OFF))
        assertEquals(THIRD_PERSON_BACK, g.perspective)
    }

    @Test fun `a pause keeps the perspective, and the resume changes nothing`() {
        val g = Game()
        g.run(CruisePhase.ENGAGED)
        assertEquals(THIRD_PERSON_BACK, g.run(CruisePhase.PAUSED))
        assertEquals(THIRD_PERSON_BACK, g.run(CruisePhase.ENGAGED))
        assertEquals(FIRST_PERSON, g.tick(CruisePhase.OFF))
    }

    @Test fun `first person picked during a pause is not forced back on the resume`() {
        val g = Game()
        g.run(CruisePhase.ENGAGED)
        g.run(CruisePhase.PAUSED)
        g.perspective = FIRST_PERSON
        assertEquals(FIRST_PERSON, g.run(CruisePhase.PAUSED))
        assertEquals(FIRST_PERSON, g.run(CruisePhase.ENGAGED))
        assertNull(g.tick(CruisePhase.OFF))
    }

    @Test fun `a trip that begins paused goes behind the player when the view is first taken`() {
        val g = Game()
        assertEquals(FIRST_PERSON, g.run(CruisePhase.PAUSED))
        assertEquals(THIRD_PERSON_BACK, g.tick(CruisePhase.ENGAGED))
        assertEquals(FIRST_PERSON, g.tick(CruisePhase.OFF))
    }

    @Test fun `a disengage puts first person back when the cruise goes off, in the air after the landing`() {
        val g = Game()
        g.run(CruisePhase.ENGAGED)
        assertEquals(THIRD_PERSON_BACK, g.run(CruisePhase.LANDING))
        assertEquals(THIRD_PERSON_BACK, g.run(CruisePhase.STOPPED))
        assertEquals(FIRST_PERSON, g.tick(CruisePhase.OFF))
    }

    @Test fun `a cruise blocked from the start changes nothing, one blocked on the way is ended like any other`() {
        val blocked = Game()
        assertEquals(FIRST_PERSON, blocked.run(CruisePhase.OFF))

        val g = Game()
        g.run(CruisePhase.ENGAGED)
        // FreeLook or FreeCam on: the machine goes OFF while the task still drives
        assertEquals(FIRST_PERSON, g.tick(CruisePhase.OFF))
        // Unblocked within the same trip: the cruise takes the view again
        assertEquals(THIRD_PERSON_BACK, g.tick(CruisePhase.ENGAGED, newTrip = false))
    }

    @Test fun `with the setting off nothing is switched and nothing is put back`() {
        val g = Game(enabled = false)
        assertEquals(FIRST_PERSON, g.run(CruisePhase.ENGAGED))
        assertEquals(FIRST_PERSON, g.run(CruisePhase.PAUSED))
        assertEquals(FIRST_PERSON, g.run(CruisePhase.ENGAGED))
        assertNull(g.tick(CruisePhase.OFF))

        // Third person the user picked with the setting off is theirs
        g.run(CruisePhase.ENGAGED)
        g.perspective = THIRD_PERSON_BACK
        g.run(CruisePhase.ENGAGED)
        assertNull(g.tick(CruisePhase.OFF))
        assertEquals(THIRD_PERSON_BACK, g.perspective)
    }

    @Test fun `the setting switched off during a cruise still puts back what cruise changed`() {
        val g = Game()
        g.run(CruisePhase.ENGAGED)
        g.enabled = false
        assertEquals(THIRD_PERSON_BACK, g.run(CruisePhase.ENGAGED))
        assertEquals(FIRST_PERSON, g.tick(CruisePhase.OFF))
    }

    @Test fun `after V to first person a re-engage inside the same trip does not force third person again`() {
        val g = Game()
        g.run(CruisePhase.ENGAGED)
        g.perspective = FIRST_PERSON
        g.run(CruisePhase.ENGAGED)
        // The next leg of the trip, held for
        assertEquals(FIRST_PERSON, g.run(CruisePhase.HOLDING))
        assertEquals(FIRST_PERSON, g.run(CruisePhase.ENGAGED))
        // and a chained task that continues the trip after the cruise went off
        assertEquals(FIRST_PERSON, g.run(CruisePhase.OFF))
        assertEquals(FIRST_PERSON, g.run(CruisePhase.ENGAGED, newTrip = false))
        assertEquals(FIRST_PERSON, g.run(CruisePhase.OFF))
    }

    @Test fun `a new trip goes behind the player again`() {
        val g = Game()
        g.run(CruisePhase.ENGAGED)
        g.perspective = FIRST_PERSON
        g.run(CruisePhase.ENGAGED)
        g.run(CruisePhase.OFF)
        assertEquals(THIRD_PERSON_BACK, g.tick(CruisePhase.ENGAGED, newTrip = true))
        assertEquals(FIRST_PERSON, g.tick(CruisePhase.OFF))
    }

    @Test fun `a cruise blocked for longer than the trip gap keeps the user's choice while the task drives on`() {
        val g = Game()
        g.run(CruisePhase.ENGAGED)
        g.perspective = FIRST_PERSON
        g.run(CruisePhase.ENGAGED)
        // FreeCam for a long look around: the cruise is off, the task drives on, the trip tracker starts anew
        repeat(200) { g.tick(CruisePhase.OFF, driving = true) }
        assertNull(g.tick(CruisePhase.ENGAGED, newTrip = true))
        assertEquals(FIRST_PERSON, g.run(CruisePhase.ENGAGED))
        assertNull(g.tick(CruisePhase.OFF))
    }

    @Test fun `one tick without a task between two cruises is enough for a new trip to start fresh`() {
        val g = Game()
        g.run(CruisePhase.ENGAGED)
        g.perspective = FIRST_PERSON
        g.run(CruisePhase.ENGAGED)
        g.run(CruisePhase.OFF, driving = true)
        g.tick(CruisePhase.OFF, driving = false)
        g.run(CruisePhase.OFF, driving = true)
        assertEquals(THIRD_PERSON_BACK, g.tick(CruisePhase.ENGAGED, newTrip = true))
    }

    @Test fun `switched says whether the third person is cruise's own`() {
        val g = Game()
        g.tick(CruisePhase.ENGAGED)
        assertEquals(true, g.chase.switched)
        g.run(CruisePhase.PAUSED)
        assertEquals(true, g.chase.switched)
        g.perspective = THIRD_PERSON_FRONT
        g.tick(CruisePhase.ENGAGED)
        assertEquals(false, g.chase.switched)

        val own = Game(THIRD_PERSON_BACK)
        own.run(CruisePhase.ENGAGED)
        assertEquals(false, own.chase.switched)
        val off = Game(enabled = false)
        off.run(CruisePhase.ENGAGED)
        assertEquals(false, off.chase.switched)
    }

    @Test fun `a change between two cruises is not taken for a choice made during one`() {
        val g = Game()
        g.run(CruisePhase.ENGAGED)
        g.run(CruisePhase.OFF)
        g.perspective = THIRD_PERSON_FRONT
        g.run(CruisePhase.OFF)
        g.perspective = FIRST_PERSON
        assertEquals(THIRD_PERSON_BACK, g.tick(CruisePhase.ENGAGED, newTrip = false))
    }
}
