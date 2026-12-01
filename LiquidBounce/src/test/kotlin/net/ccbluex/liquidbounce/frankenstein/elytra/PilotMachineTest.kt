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
package net.ccbluex.liquidbounce.frankenstein.elytra

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PilotMachineTest {

    private fun inputs(
        onGround: Boolean = false, flying: Boolean = true, headroom: Int = 10, bumped: Boolean = false,
        distanceToGoal: Double = 200.0, fireworks: Int = 32, durabilityPercent: Int = 100, spareElytra: Boolean = false,
        stopRequested: Boolean = false, paused: Boolean = false, landingFound: Boolean = true, landed: Boolean = false,
        takeoffTries: Int = 0, elytraWorn: Boolean = true, fallDistance: Double = 0.0, heightToGoal: Double = 0.0,
        inLiquid: Boolean = false, groundContacts: Int = 0,
    ) = PilotInputs(onGround, flying, headroom, bumped, distanceToGoal, fireworks, durabilityPercent, spareElytra,
        stopRequested, paused, landingFound, landed, takeoffTries, elytraWorn, fallDistance, heightToGoal, inLiquid, groundContacts)

    private fun machine(phase: Phase) = PilotMachine().also { it.phase = phase }

    private val ground = inputs(onGround = true, flying = false)

    /** Down on the ground long enough for the landing to count: the step after the last of those ticks */
    private fun settle(m: PilotMachine, down: PilotInputs): PilotStep {
        repeat(PilotMachine.LANDED_TICKS - 1) { m.next(down) }
        return m.next(down)
    }

    @Test
    fun `without an elytra or fireworks on the ground the flight fails with the reason`() {
        assertEquals(PilotStep(Phase.FAILED, reason = "no elytra"), machine(Phase.PREPARE).next(ground.copy(elytraWorn = false)))
        assertEquals(PilotStep(Phase.FAILED, reason = "no fireworks"), machine(Phase.PREPARE).next(ground.copy(fireworks = 0)))
    }

    @Test
    fun `on open ground it takes off, under a roof it walks to a spot first`() {
        assertEquals(Phase.TAKEOFF, machine(Phase.PREPARE).next(ground).phase)
        assertEquals(Phase.WALK_TO_TAKEOFF, machine(Phase.PREPARE).next(ground.copy(headroom = 2)).phase)
        assertEquals(Phase.TAKEOFF, machine(Phase.WALK_TO_TAKEOFF).next(ground).phase)
    }

    @Test
    fun `under a low roof the pilot walks even when it starts in the air or comes down there`() {
        assertEquals(Phase.WALK_TO_TAKEOFF, machine(Phase.PREPARE).next(inputs(onGround = false, flying = false, headroom = 0)).phase)
        assertEquals(Phase.WALK_TO_TAKEOFF, machine(Phase.CRUISE).next(ground.copy(headroom = 0, takeoffTries = 1)).phase)
        assertEquals(Phase.WALK_TO_TAKEOFF, machine(Phase.TAKEOFF).next(ground.copy(headroom = 0, takeoffTries = 2)).phase)
    }

    @Test
    fun `the last take-off attempt gets to deploy before the flight fails`() {
        assertEquals(Phase.TAKEOFF, machine(Phase.TAKEOFF).next(inputs(onGround = false, flying = false, takeoffTries = 2)).phase)
        assertEquals(PilotStep(Phase.FAILED, reason = "could not take off again"), machine(Phase.TAKEOFF).next(ground.copy(takeoffTries = 2)))
    }

    @Test
    fun `while walking out from under a roof a step off the ground does not end the walk`() {
        assertEquals(Phase.WALK_TO_TAKEOFF, machine(Phase.WALK_TO_TAKEOFF).next(inputs(onGround = false, flying = false, headroom = 1)).phase)
        assertEquals(Phase.TAKEOFF, machine(Phase.WALK_TO_TAKEOFF).next(inputs(onGround = false, flying = false, headroom = 5)).phase)
    }

    @Test
    fun `a brush with the ground while landing does not end the flight, staying down does`() {
        val m = machine(Phase.LAND)
        val down = ground.copy(landed = true, distanceToGoal = 5.0)
        assertEquals(Phase.LAND, m.next(down).phase)
        // Slid off the edge: in the air again, still landing
        assertEquals(Phase.LAND, m.next(inputs(distanceToGoal = 5.0)).phase)
        repeat(PilotMachine.LANDED_TICKS - 1) { assertEquals(Phase.LAND, m.next(down).phase) }
        assertEquals(Phase.DONE, m.next(down).phase)
    }

    @Test
    fun `on the ground a worn elytra is swapped for the spare before the take-off, and with no spare the flight does not start`() {
        // Below 10 % (a broken one, at 0 %, cannot glide at all)
        val swap = machine(Phase.PREPARE).next(ground.copy(durabilityPercent = 0, spareElytra = true))
        assertEquals(Phase.PREPARE, swap.phase)
        assertEquals(true, swap.swapElytra)
        assertEquals(PilotStep(Phase.FAILED, reason = "elytra worn"), machine(Phase.PREPARE).next(ground.copy(durabilityPercent = 5)))
    }

    @Test
    fun `a fall while paused opens the elytra and lands again`() {
        val m = machine(Phase.PAUSED)
        // Knocked off the ledge it waited on
        val step = m.next(inputs(onGround = false, flying = false, paused = true, fallDistance = 1.5, distanceToGoal = 50.0))
        assertEquals(Phase.LAND, step.phase)
        assertEquals(true, step.redeploy)
    }

    @Test
    fun `the tick a landed player reads as off the ground does not open the elytra again, a fall does`() {
        // Gliding ends on the ground: the next tick moves the player by 0, so vanilla counts it off the ground, with no fall
        val justDown = inputs(onGround = false, flying = false, distanceToGoal = 5.0, fallDistance = 0.0)
        assertEquals(false, machine(Phase.LAND).next(justDown).redeploy)
        // Sliding off the landing spot's edge, or the elytra closing in the air: open it again
        assertEquals(true, machine(Phase.LAND).next(justDown.copy(fallDistance = 1.2)).redeploy)
        assertEquals(true, machine(Phase.CRUISE).next(inputs(onGround = false, flying = false, fallDistance = 1.0)).redeploy)
    }

    @Test
    fun `already flying starts cruising`() {
        assertEquals(Phase.CRUISE, machine(Phase.PREPARE).next(inputs()).phase)
        assertEquals(Phase.CRUISE, machine(Phase.TAKEOFF).next(inputs()).phase)
    }

    @Test
    fun `a bump recovers, then cruising resumes`() {
        val m = machine(Phase.CRUISE)
        assertEquals(Phase.RECOVER, m.next(inputs(bumped = true)).phase)
        assertEquals(Phase.RECOVER, m.next(inputs(bumped = true)).phase)
        assertEquals(Phase.CRUISE, m.next(inputs()).phase)
    }

    @Test
    fun `near the goal it lands, and landing ends the flight`() {
        val m = machine(Phase.CRUISE)
        assertEquals(Phase.LAND, m.next(inputs(distanceToGoal = 20.0)).phase)
        assertEquals(PilotStep(Phase.DONE), settle(m, inputs(onGround = true, flying = false, landed = true, distanceToGoal = 3.0)))
    }

    @Test
    fun `an arrival landing far below the asked height takes off again while rockets last, then reports the miss`() {
        val m = machine(Phase.CRUISE)
        assertEquals(Phase.LAND, m.next(inputs(distanceToGoal = 1.0)).phase)
        // Came down at the goal's x/z, but on the ground 133 blocks under the raised goal: not arrived
        val under = inputs(onGround = true, flying = false, landed = true, distanceToGoal = 1.0, heightToGoal = 133.0)
        repeat(PilotMachine.MAX_TAKEOFFS) {
            assertEquals(Phase.TAKEOFF, settle(m, under).phase)
            m.phase = Phase.LAND
        }
        assertEquals(PilotStep(Phase.DONE, reason = PilotMachine.MISSED_GOAL), settle(m, under))
    }

    @Test
    fun `an arrival landing out of the landing tolerance with no rocket left reports the miss at once`() {
        val wide = machine(Phase.LAND)
        assertEquals(PilotStep(Phase.DONE, reason = PilotMachine.MISSED_GOAL),
            settle(wide, inputs(onGround = true, flying = false, landed = true, distanceToGoal = 30.0, fireworks = 0)))
        val low = machine(Phase.LAND)
        assertEquals(PilotStep(Phase.DONE, reason = PilotMachine.MISSED_GOAL),
            settle(low, inputs(onGround = true, flying = false, landed = true, distanceToGoal = 2.0, fireworks = 0, heightToGoal = 30.0)))
        // Within the tolerance both ways it has arrived
        val close = machine(Phase.LAND)
        assertEquals(PilotStep(Phase.DONE),
            settle(close, inputs(onGround = true, flying = false, landed = true, distanceToGoal = 2.0, fireworks = 0, heightToGoal = 8.0)))
    }

    @Test
    fun `an arrival landing above an asked height below it has arrived, the walk digs down`() {
        // A target at y 12 under a surface landing at y 72: no closer by air, so no relaunch
        val m = machine(Phase.LAND)
        val above = inputs(onGround = true, flying = false, landed = true, distanceToGoal = 1.0,
            heightToGoal = heightToTarget(72.0, 12))
        assertEquals(PilotStep(Phase.DONE), settle(m, above))
        assertEquals(-60.0, heightToTarget(72.0, 12))
        assertEquals(0.0, heightToTarget(72.0, null))
    }

    @Test
    fun `an arrival landing in a liquid under the asked height reports the miss, never a take-off from the water`() {
        val m = machine(Phase.LAND)
        val wet = inputs(flying = false, landed = true, distanceToGoal = 1.0, heightToGoal = 133.0, inLiquid = true)
        assertEquals(PilotStep(Phase.DONE, reason = PilotMachine.MISSED_GOAL), settle(m, wet))
    }

    @Test
    fun `an arrival landing that only missed across, or cannot take off again, reports the miss without a relaunch`() {
        val wide = machine(Phase.LAND)
        assertEquals(PilotStep(Phase.DONE, reason = PilotMachine.MISSED_GOAL),
            settle(wide, inputs(onGround = true, flying = false, landed = true, distanceToGoal = 30.0)))
        // A worn elytra and no spare: the relaunch would fail the whole flight, the miss still gets its walk
        val worn = machine(Phase.LAND)
        assertEquals(PilotStep(Phase.DONE, reason = PilotMachine.MISSED_GOAL),
            settle(worn, inputs(onGround = true, flying = false, landed = true, distanceToGoal = 1.0, heightToGoal = 133.0,
                durabilityPercent = 5)))
    }

    @Test
    fun `stop while flying lands first, then stops`() {
        val m = machine(Phase.CRUISE)
        assertEquals(PilotStep(Phase.LAND, reason = "stopped"), m.next(inputs(stopRequested = true)))
        assertEquals(PilotStep(Phase.DONE, reason = "stopped"), settle(m, inputs(onGround = true, flying = false, landed = true)))
    }

    @Test
    fun `a stop over water ends on the surface, where vanilla still reads as gliding`() {
        // Vanilla keeps the glide flag in water until the player is on the floor: the surface is the touchdown
        assertTrue(touchedDown(onGround = false, inWater = true, inLiquid = true, fallFlying = true))
        assertTrue(touchedDown(onGround = true, inWater = false, inLiquid = false, fallFlying = false))
        assertFalse(touchedDown(onGround = false, inWater = false, inLiquid = false, fallFlying = true))
        assertFalse(touchedDown(onGround = true, inWater = false, inLiquid = false, fallFlying = true))
        val m = machine(Phase.CRUISE)
        m.next(inputs(stopRequested = true))
        val swimming = inputs(flying = true, inLiquid = true, stopRequested = true,
            landed = touchedDown(onGround = false, inWater = true, inLiquid = true, fallFlying = true))
        assertEquals(PilotStep(Phase.DONE, reason = "stopped"), settle(m, swimming))
    }

    @Test
    fun `lava is no touchdown while still gliding, so a failed approach can rocket out`() {
        assertFalse(touchedDown(onGround = false, inWater = false, inLiquid = true, fallFlying = true))
        assertTrue(touchedDown(onGround = false, inWater = false, inLiquid = true, fallFlying = false))
    }

    @Test
    fun `stop in the air during take-off still deploys and lands instead of falling`() {
        val falling = inputs(onGround = false, flying = false, stopRequested = true)
        assertEquals(Phase.TAKEOFF, machine(Phase.TAKEOFF).next(falling).phase)
    }

    @Test
    fun `stop before take-off ends at once`() {
        assertEquals(PilotStep(Phase.DONE, reason = "stopped"), machine(Phase.WALK_TO_TAKEOFF).next(ground.copy(stopRequested = true)))
    }

    @Test
    fun `pause while flying lands, then waits on the ground`() {
        val m = machine(Phase.CRUISE)
        assertEquals(PilotStep(Phase.LAND, reason = "paused"), m.next(inputs(paused = true)))
        assertEquals(Phase.PAUSED, settle(m, inputs(onGround = true, flying = false, landed = true, paused = true)).phase)
        assertEquals(Phase.PAUSED, m.next(ground.copy(paused = true)).phase)
    }

    @Test
    fun `when the pause ends the flight takes off again`() {
        assertEquals(Phase.TAKEOFF, machine(Phase.PAUSED).next(ground).phase)
    }

    @Test
    fun `stop while paused ends the flight`() {
        assertEquals(PilotStep(Phase.DONE, reason = "stopped"), machine(Phase.PAUSED).next(ground.copy(paused = true, stopRequested = true)))
    }

    @Test
    fun `out of fireworks over lava lands on the nearest reachable safe spot`() {
        assertEquals(PilotStep(Phase.LAND, reason = "few fireworks"), machine(Phase.CRUISE).next(inputs(fireworks = 3)))
    }

    @Test
    fun `a worn elytra with no spare lands`() {
        assertEquals(PilotStep(Phase.LAND, reason = "elytra worn"), machine(Phase.CRUISE).next(inputs(durabilityPercent = 9)))
    }

    @Test
    fun `a worn elytra with a spare is swapped in flight`() {
        val step = machine(Phase.CRUISE).next(inputs(durabilityPercent = 9, spareElytra = true))
        assertEquals(Phase.CRUISE, step.phase)
        assertTrue(step.swapElytra)
    }

    @Test
    fun `an unplanned stop on the ground takes off again, twice at most`() {
        assertEquals(Phase.TAKEOFF, machine(Phase.CRUISE).next(ground.copy(takeoffTries = 1)).phase)
        assertEquals(PilotStep(Phase.FAILED, reason = "could not take off again"), machine(Phase.CRUISE).next(ground.copy(takeoffTries = 2)))
    }

    @Test
    fun `stop or pause on the ground during a flight ends or waits instead of taking off again`() {
        assertEquals(PilotStep(Phase.DONE, reason = "stopped"), machine(Phase.CRUISE).next(ground.copy(stopRequested = true)))
        assertEquals(PilotStep(Phase.PAUSED, reason = "paused"), machine(Phase.CRUISE).next(ground.copy(paused = true)))
    }

    /** As the pilot counts: a jump, the elytra opening (a deploy), a touch of the runway; the step after the touch */
    private fun jumpDeployTouch(m: PilotMachine, attempts: TakeoffAttempts): PilotStep {
        attempts.jumped()
        assertEquals(Phase.TAKEOFF, m.next(inputs(flying = false, takeoffTries = attempts.jumps, groundContacts = attempts.contacts)).phase)
        assertEquals(Phase.CRUISE, m.next(inputs(takeoffTries = attempts.jumps, groundContacts = attempts.contacts)).phase)
        attempts.deployed()
        val step = m.next(ground.copy(takeoffTries = attempts.jumps, groundContacts = attempts.contacts))
        attempts.touched()
        return step
    }

    @Test
    fun `a touch of the runway after the elytra opened does not use up the flight`() {
        val m = machine(Phase.TAKEOFF)
        val attempts = TakeoffAttempts()
        // Two deploys that each graze the floor: before, the second jump was the last take-off and the flight failed
        assertEquals(Phase.TAKEOFF, jumpDeployTouch(m, attempts).phase)
        assertEquals(Phase.TAKEOFF, jumpDeployTouch(m, attempts).phase)
        assertEquals(0, attempts.jumps)
    }

    @Test
    fun `jumps that never open the elytra still fail the take-off, and a pilot that keeps touching down stops`() {
        val attempts = TakeoffAttempts()
        repeat(PilotMachine.MAX_TAKEOFFS) { attempts.jumped() }
        assertEquals(PilotStep(Phase.FAILED, reason = "could not take off again"),
            machine(Phase.TAKEOFF).next(ground.copy(takeoffTries = attempts.jumps)))
        val m = machine(Phase.TAKEOFF)
        val grazing = TakeoffAttempts()
        repeat(PilotMachine.MAX_GROUND_CONTACTS) { assertEquals(Phase.TAKEOFF, jumpDeployTouch(m, grazing).phase) }
        assertEquals(PilotStep(Phase.FAILED, reason = PilotMachine.KEPT_TOUCHING), jumpDeployTouch(m, grazing))
        grazing.settled()
        assertEquals(0, grazing.contacts)
    }
}
