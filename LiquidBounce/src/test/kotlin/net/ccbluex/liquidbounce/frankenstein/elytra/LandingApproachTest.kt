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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LandingApproachTest {

    private val approach = LandingApproach()

    /** A 5×5 island whose top is at y 60 (feet at 61) in open air, 40 blocks east of the start */
    private val island = SimWorld().also { it.fill(38, 0, -2, 42, 60, 2) }
    private val spot = V3(40.5, 61.0, 0.5)

    /** [fastestDescent]: blocks per tick, the fastest the player came down at any point */
    private class Landing(
        val at: V3?, val rockets: Int, val sideways: Int, val last: FlightState? = null, val end: String = "", val fastestDescent: Double = 0.0,
    ) {
        override fun toString() = "at=$at rockets=$rockets sideways=$sideways fastestDescent=$fastestDescent end=$end last=$last"
    }

    /** Flies the approach until a touchdown (a move blocked only by its vertical part) or [ticks] run out */
    private fun land(start: FlightState, world: SimWorld = island, spot: V3 = this.spot, ticks: Int = 1200): Landing {
        var state = start
        var rockets = 0
        var sideways = 0
        var fastest = 0.0
        repeat(ticks) {
            fastest = maxOf(fastest, -state.motion.y)
            val command = approach.command(state, spot, world) ?: return Landing(null, rockets, sideways, state, "gave up", fastest)
            var boost = state.boostTicks
            var fireworks = state.fireworks
            if (command.useFirework && boost == 0 && fireworks > 0) {
                boost = SimWorld.ROCKET_TICKS
                fireworks--
                rockets++
            }
            val look = FlightModel.look(command.yaw, command.pitch)
            val motion = if (boost > 0) {
                FlightModel.boostedStep(state.motion, look, command.yaw, command.pitch)
            } else {
                FlightModel.step(state.motion, command.yaw, command.pitch)
            }
            val next = state.pos + motion
            if (world.touches(next)) {
                if (!world.touches(V3(next.x, state.pos.y, next.z))) return Landing(state.pos, rockets, sideways, fastestDescent = fastest)
                sideways++
                state = FlightState(state.pos, V3.ZERO, command.yaw, command.pitch, maxOf(0, boost - 1), fireworks)
            } else {
                state = FlightState(next, motion, command.yaw, command.pitch, maxOf(0, boost - 1), fireworks)
            }
        }
        return Landing(null, rockets, sideways, state, "out of ticks", fastest)
    }

    private fun near(at: V3?, spot: V3) = at != null && V3(at.x - spot.x, 0.0, at.z - spot.z).length() < 1.5 && at.y in spot.y - 0.1..spot.y + 0.6

    @Test
    fun `a spot in glide reach is landed on without a rocket, from a straight glide or a spiral`() {
        for (y in listOf(85.0, 110.0)) {
            val run = land(FlightState(V3(0.5, y, 0.5), V3(0.9, -0.05, 0.0), -90f, 0f, 0, 3))
            assertTrue(near(run.at, spot), "from y $y landed at ${run.at}")
            assertEquals(0, run.rockets, "from y $y")
            assertEquals(0, run.sideways, "from y $y")
        }
    }

    @Test
    fun `a spot at the near edge of an island is touched down on, not flown past`() {
        val wide = SimWorld().also { it.fill(38, 0, -4, 50, 60, 4) }
        val edge = V3(38.5, 61.0, 0.5)
        for (y in listOf(75.0, 85.0, 110.0)) {
            val run = land(FlightState(V3(0.5, y, 0.5), V3(0.9, -0.05, 0.0), -90f, 0f, 0, 3), wide, edge)
            assertTrue(near(run.at, edge), "from y $y landed at ${run.at}")
            assertEquals(0, run.sideways, "from y $y")
        }
    }

    @Test
    fun `terrain beside the spot is flown around on the way down, never crashed into`() {
        // A ridge higher than the spot just inside the spiral's radius, and another across the glide in
        val ridges = SimWorld().also {
            it.fill(38, 0, -2, 42, 60, 2)
            it.fill(50, 0, -20, 53, 75, 20)
            it.fill(20, 0, -20, 22, 68, 20)
            it.fillHazard(-60, 0, -60, 120, 30, 60)
        }
        for (y in listOf(85.0, 110.0)) {
            val run = land(FlightState(V3(0.5, y, 0.5), V3(0.9, -0.05, 0.0), -90f, 0f, 0, 6), ridges)
            assertEquals(0, run.sideways, "from y $y")
            assertTrue(near(run.at, spot), "from y $y: $run")
        }
    }

    @Test
    fun `just above lava with a rocket left the approach climbs away instead of touching down on it`() {
        // A lava lake level with the island's top, west of it; slow, just above it, every glide comes down in the lava
        val lava = SimWorld().also {
            it.fill(38, 0, -2, 42, 60, 2)
            it.fillHazard(-60, 0, -60, 36, 60, 60)
        }
        val low = FlightState(V3(30.5, 61.3, 0.5), V3(0.2, -0.1, 0.0), -90f, 0f, 0, 2)
        val command = approach.command(low, spot, lava)
        assertTrue(command != null && command.useFirework && command.pitch <= 0f, "command $command")
    }

    @Test
    fun `a spot at the bottom of a shaft is circled down to inside the shaft`() {
        // Terrain up to y 80 with a 13-wide shaft down to the spot's island top (y 60), as around the test pillar
        val shaft = SimWorld().also {
            it.fill(10, 0, -30, 70, 80, 30)
            it.clear(34, 61, -6, 46, 80, 6)
        }
        for (y in listOf(100.0, 115.0)) {
            val run = land(FlightState(V3(0.5, y, 0.5), V3(0.9, -0.05, 0.0), -90f, 0f, 0, 6), shaft)
            assertEquals(0, run.sideways, "from y $y: $run")
            assertTrue(near(run.at, spot), "from y $y: $run")
        }
    }

    @Test
    fun `arriving at cruise speed over a narrow shaft the approach slows down and sinks into it without rockets`() {
        // As at the test pillar: terrain 24 blocks above the spot all round, a 13-wide shaft down to it; a glide at
        // cruise speed cannot turn inside 13 blocks
        val shaft = SimWorld().also {
            it.fill(10, 0, -30, 70, 85, 30)
            it.clear(34, 61, -6, 46, 85, 6)
        }
        for (y in listOf(92.0, 97.0)) {
            // Where the pilot starts landing (24 blocks out), at cruise speed
            val run = land(FlightState(V3(16.5, y, 0.5), V3(1.65, 0.0, 0.0), -90f, 0f, 0, 6), shaft, ticks = 600)
            assertEquals(0, run.rockets, "from y $y: $run")
            assertEquals(0, run.sideways, "from y $y: $run")
            assertTrue(near(run.at, spot), "from y $y: $run")
            // Coming down faster than half a block a tick, vanilla stops resetting the fall: the landing would hurt
            assertTrue(run.fastestDescent <= 0.5, "from y $y: $run")
        }
    }

    @Test
    fun `a take-off rocket still burning when the landing starts does not carry the player into the roof`() {
        // As over the lava sea: few fireworks land right after the take-off rocket; the shore 15 blocks south, the
        // Nether's hanging terrain from y 105 up, lava below everywhere else
        val shore = SimWorld().also {
            it.fill(-20, 105, -20, 30, 120, 40)
            it.fill(-20, 0, 12, 30, 61, 40)
            it.fillHazard(-20, 0, -20, 30, 30, 11)
        }
        val spot = V3(0.5, 62.0, 15.5)
        // Slowed down over the spot while the rocket still burns: a nose-up sink would ride it up into the roof
        val run = land(FlightState(V3(0.5, 100.0, 13.5), V3(0.0, -0.1, 0.3), 0f, 0f, 20, 3), shore, spot)
        assertEquals(0, run.sideways, "$run")
        assertTrue(near(run.at, spot), "$run")
    }

    @Test
    fun `a spot at the foot of a ledge is landed on, not the ledge`() {
        // Flat ground with a 6-block step 1.5 blocks from the spot, as on the lava sea's shore
        for (face in listOf(17, 18)) {
            val ledge = SimWorld().also {
                it.fill(-20, 0, -20, 30, 61, 40)
                it.fill(-20, 62, face, 30, 67, 40)
            }
            val spot = V3(0.5, 62.0, 15.5)
            for (y in listOf(85.0, 100.0)) {
                val run = land(FlightState(V3(0.5, y, -10.5), V3(0.0, -0.05, 1.0), 0f, 0f, 0, 3), ledge, spot)
                assertEquals(0, run.rockets, "face z $face from y $y: $run")
                assertEquals(0, run.sideways, "face z $face from y $y: $run")
                assertTrue(near(run.at, spot), "face z $face from y $y: $run")
            }
        }
    }

    @Test
    fun `a spot on a small pad with a drop all round is sunk onto, never past its edge`() {
        // Ground only one block round the spot (all a landing spot needs); 25 blocks of air below the rest
        val pad = SimWorld().also {
            it.fill(-1, 50, 14, 1, 61, 16)
            it.fill(-30, 35, -30, 30, 36, 40)
        }
        val spot = V3(0.5, 62.0, 15.5)
        for (y in listOf(80.0, 95.0)) for (speed in listOf(0.4, 1.0, 1.6)) {
            val run = land(FlightState(V3(0.5, y, -10.5), V3(0.0, -0.05, speed), 0f, 0f, 0, 3), pad, spot)
            assertTrue(near(run.at, spot), "from y $y at $speed: $run")
        }
    }

    @Test
    fun `arriving low at cruise speed the approach brakes over the spot and lands on it`() {
        // A stop or a landing near cruise height: the spot's top only a few blocks below, a 30-block drop round it; the
        // landing must end on that top (on the smallest one a landing spot can have, that is at the spot)
        val plateaus = mapOf(
            6 to SimWorld().also { it.fill(34, 30, -6, 46, 60, 6); it.fill(-30, 0, -30, 110, 30, 30) },
            2 to SimWorld().also { it.fill(38, 30, -2, 42, 60, 2); it.fill(-30, 0, -30, 110, 30, 30) },
            1 to SimWorld().also { it.fill(39, 30, -1, 41, 60, 1); it.fill(-30, 0, -30, 110, 30, 30) },
        )
        for ((half, world) in plateaus) for (speed in listOf(0.9, 1.6)) for (height in listOf(3.0, 5.0, 8.0)) for (out in listOf(12.0, 24.0)) {
            val run = land(FlightState(V3(spot.x - out, spot.y + height, 0.5), V3(speed, 0.0, 0.0), -90f, 0f, 0, 3), world)
            val at = run.at
            val onTop = at != null && kotlin.math.abs(at.x - spot.x) < half + 0.8 && kotlin.math.abs(at.z - spot.z) < half + 0.8 &&
                at.y in spot.y - 0.1..spot.y + 0.6
            assertTrue(onTop, "${2 * half + 1}-wide top, speed $speed, $height up, $out out: $run")
        }
    }

    @Test
    fun `a spot at the foot of a tall cliff is landed on, not the cliff top`() {
        // A cliff face 1.5 blocks behind the spot whose top is near the arrival height: the approach must not climb over
        // the rim and come down on the cliff top 30 blocks above the spot
        val cliff = SimWorld().also {
            it.fill(-20, 0, -20, 60, 60, 20)
            it.fill(42, 61, -20, 60, 92, 20)
        }
        for (y in listOf(90.0, 96.0)) for (speed in listOf(1.0, 1.6)) {
            val run = land(FlightState(V3(16.5, y, 0.5), V3(speed, 0.0, 0.0), -90f, 0f, 0, 3), cliff)
            assertEquals(0, run.sideways, "from y $y at $speed: $run")
            assertTrue(near(run.at, spot), "from y $y at $speed: $run")
        }
    }

    @Test
    fun `a spot beyond glide reach is reached with the reserve rockets`() {
        // Low over the lava sea, the island 40 blocks out and 4 below: too far to glide, so the reserve is for this
        val sea = SimWorld().also {
            it.fill(38, 0, -2, 42, 60, 2)
            it.fillHazard(-60, 0, -60, 120, 40, 60)
        }
        val run = land(FlightState(V3(0.5, 65.0, 0.5), V3(0.6, -0.05, 0.0), -90f, 0f, 0, 3), sea)
        assertTrue(near(run.at, spot), "$run")
        assertTrue(run.rockets >= 1, "$run")
    }

    @Test
    fun `low and slow over a spot with higher ground beside it the approach touches down instead of hovering on rockets`() {
        // As on a forest canopy: the spot in a one-deep dip (every neighbour a block higher), or right beside a 2-high
        // wall. Neither sink circle is clear of the higher ground, and a few blocks up every glide ends on the ground
        // being landed on: that is the landing, not terrain to escape with a rocket. It went up on a rocket, sank and
        // went up again until the rockets ran out (here: all 10 gone or 400 ticks without a touchdown in most runs)
        val dip = SimWorld().also {
            it.fill(-20, 50, -20, 20, 61, 20)
            it.clear(0, 61, 0, 0, 61, 0)
        }
        val wall = SimWorld().also {
            it.fill(-20, 50, -20, 20, 60, 20)
            it.fill(1, 61, -20, 1, 62, 20)
        }
        val spot = V3(0.5, 61.0, 0.5)
        val motions = listOf(V3(0.25, -0.1, 0.0), V3(-0.25, -0.1, 0.0), V3(0.0, -0.1, 0.25), V3(0.0, -0.1, -0.25))
        // The landing glide itself may still spend a rocket where the hitbox brushes the dip's rim on the way in
        // (4 of the 36 runs, 6 rockets); beside the wall none
        for ((world, allowed) in listOf(dip to 6, wall to 0)) {
            var rockets = 0
            for (height in listOf(2.5, 3.0, 3.5, 4.0, 4.5, 5.0, 5.5, 6.0, 7.0)) for (motion in motions) {
                val start = FlightState(V3(0.5, spot.y + height, 0.5), motion, FlightController.yawTo(V3.ZERO, motion), 0f, 0, 10)
                val run = land(start, world, spot, ticks = 400)
                val at = run.at
                val context = "${if (world === dip) "dip" else "wall"}, $height up, moving $motion: $run"
                // On the spot or on the ground right beside it (heading for the wall from just above it: on its top)
                assertTrue(at != null && V3(at.x - spot.x, 0.0, at.z - spot.z).length() < 4.0 && at.y < spot.y + 2.5, context)
                assertTrue(run.fastestDescent <= 0.5, context)
                assertTrue(run.rockets <= 3, context)
                rockets += run.rockets
            }
            assertTrue(rockets <= allowed, "$rockets rockets, $allowed allowed")
        }
    }

    @Test
    fun `below the spot the approach gives it up so another can be found`() {
        assertNull(approach.command(FlightState(V3(30.5, 55.0, 0.5), V3(0.5, -0.3, 0.0), -90f, 0f, 0, 3), spot, island))
    }

    @Test
    fun `beyond the cautious glide reach with no rocket left the approach still glides for the spot`() {
        // An elytra at speed glides much further than the 4:1 the reach is judged by; giving the spot up glides on
        // straight ahead instead (over the lava sea, into it)
        val sea = SimWorld().also {
            it.fill(38, 0, -2, 42, 60, 2)
            it.fillHazard(-60, 0, -60, 120, 40, 60)
        }
        val run = land(FlightState(V3(0.5, 65.0, 0.5), V3(1.2, -0.05, 0.0), -90f, 0f, 0, 0), sea)
        assertTrue(near(run.at, spot), "$run")
    }
}
