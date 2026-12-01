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

import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TakeoffClimbTest {

    private val controller = FlightController()
    private val east = -90f
    private val overworld = DimensionProfiles.forDimension("minecraft:overworld", -64, 320, 70)
    private val pitch = overworld.takeoffPitch

    /** The live probe's runway: 25 wide, 180 long, floor top at y=70, air above */
    private fun floor() = SimWorld().also { it.fill(-20, 0, -12, 160, 69, 12) }

    /** The tick after the elytra opened about 1.2 blocks over the floor, the take-off rocket just used */
    private val deployed = FlightState(V3(0.5, 71.2, 0.5), V3(0.0, -0.03, 0.0), east, pitch, SimWorld.ROCKET_TICKS, 64)

    /** What the margin-2 route search gives from the standing cell today: its first point 2.7 over the floor */
    private val lowRoute = listOf(V3(1.0, 72.7, 1.0), V3(300.5, 82.0, 0.5))

    /** A corridor follower as MPPI tracks it: toward the route 12 blocks ahead, no rockets of its own */
    private fun corridor(state: FlightState): FlightCommand {
        val (a, b) = lowRoute
        val x = state.pos.x + CORRIDOR_AHEAD
        val aim = V3(x, a.y + (b.y - a.y) * ((x - a.x) / (b.x - a.x)), a.z)
        return FlightCommand(FlightController.yawTo(state.pos, aim), FlightController.pitchTo(state.pos, aim), false)
    }

    private fun climbThen(world: SimWorld, follow: (FlightState) -> FlightCommand) = world.fly(deployed, lowRoute, FLIGHT_TICKS) { s, tick ->
        TakeoffClimb.command(controller, s, east, world, overworld, tick) ?: follow(s)
    }

    @Test
    fun `taking off from a long flat floor climbs clear of it`() {
        val world = floor()
        val followers = mapOf<String, (FlightState) -> FlightCommand>(
            "controller" to { s -> controller.command(s, lowRoute, world) },
            "corridor" to ::corridor,
        )
        for ((name, follow) in followers) {
            val run = climbThen(world, follow)
            val clearAt = run.path.indexOfFirst { it.y >= FLOOR_TOP + TakeoffClimb.CLEARANCE }
            assertEquals(0, run.collisions, "$name: ground contacts")
            assertTrue(clearAt in 0 until CLIMB_WITHIN, "$name: clear of the floor at tick $clearAt, path ${run.path.take(CLIMB_WITHIN)}")
        }
    }

    @Test
    fun `the climb takes the profile's take-off pitch and fires only the rockets it needs`() {
        val world = floor()
        val first = TakeoffClimb.command(controller, deployed, east, world, overworld, 0)
        assertEquals(FlightCommand(east, pitch, false), first, "the take-off rocket still burns: no second one")
        val burnt = TakeoffClimb.command(controller, deployed.copy(boostTicks = 0), east, world, overworld, 0)
        assertEquals(FlightCommand(east, pitch, true), burnt, "the take-off rocket was refused or burnt out low: one more")
        assertEquals(FlightCommand(east, pitch, true), TakeoffClimb.look(controller, deployed.copy(boostTicks = 0), east, world, pitch))
    }

    @Test
    fun `a floating runway, a flight already high, a spent window or no rockets leave the flight to the cruise`() {
        val pad = SimWorld().also { it.fill(-1, 69, -1, 1, 69, 1) }
        assertNull(TakeoffClimb.command(controller, deployed, east, pad, overworld, 0), "nothing under the way ahead")
        val high = deployed.copy(pos = V3(0.5, FLOOR_TOP + TakeoffClimb.CLEARANCE + 0.5, 0.5))
        assertNull(TakeoffClimb.command(controller, high, east, floor(), overworld, 0), "already clear of the floor")
        assertNull(TakeoffClimb.command(controller, deployed, east, floor(), overworld, TakeoffClimb.WINDOW_TICKS), "long after the deploy")
        val empty = deployed.copy(boostTicks = 0, fireworks = 0)
        assertNull(TakeoffClimb.command(controller, empty, east, floor(), overworld, 0), "a steep look without a rocket stalls")
    }

    @Test
    fun `under a low roof the climb hands back to the controller`() {
        val cave = floor().also { it.fill(-20, 76, -12, 160, 80, 12) }
        assertNull(TakeoffClimb.command(controller, deployed, east, cave, overworld, 0))
        val run = climbThen(cave) { s -> controller.command(s, lowRoute, cave) }
        assertEquals(0, run.collisions)
    }

    @Test
    fun `on open flat ground the route starts at the climb's clearance, under a roof or on a pad where it did`() {
        val feet = BlockPos(0, FLOOR_TOP, 0)
        assertEquals(feet.above(TakeoffClimb.CLEARANCE), TakeoffClimb.routeStart(floor(), feet, east))
        val roofed = floor().also { it.fill(-20, FLOOR_TOP + 6, -12, 160, FLOOR_TOP + 6, 12) }
        assertEquals(feet, TakeoffClimb.routeStart(roofed, feet, east))
        val pad = SimWorld().also { it.fill(-1, 69, -1, 1, 69, 1) }
        assertEquals(feet, TakeoffClimb.routeStart(pad, feet, east))
    }

    @Test
    fun `the climb hands back once for good and never runs while stopping or pausing`() {
        val out = ClimbOut()
        val look = FlightCommand(east, pitch, true)
        var asked = 0
        assertNull(out.command(held = true) { asked++; look }, "a stop or pause asked for: no climb, no rocket")
        assertEquals(0, asked, "a held climb is not even worked out")
        assertEquals(look, out.command(held = false) { look }, "the hold let go within the window: the climb goes on")
        assertNull(out.command(held = false) { null }, "clear of the floor: hand-back")
        assertNull(out.command(held = false) { look }, "a sag under the clearance after the hand-back does not climb again")
        out.deployed()
        assertEquals(look, out.command(held = false) { look }, "the next take-off climbs afresh")
    }

    @Test
    fun `after the climb the cruise along the raised route keeps clear of the whole runway`() {
        val world = floor()
        val start = TakeoffClimb.routeStart(world, BlockPos(0, FLOOR_TOP, 0), east)
        val raised = listOf(V3(0.5, start.y + 0.7, 0.5), V3(300.5, 82.0, 0.5))
        val out = ClimbOut()
        var handBack = -1
        var last: FlightCommand? = null
        val run = world.fly(deployed, raised, RUNWAY_TICKS) { s, tick ->
            val climb = out.command(held = false) { TakeoffClimb.command(controller, s, east, world, overworld, tick) }
            if (climb == null && handBack < 0) handBack = tick
            val now = climb ?: controller.command(s, raised, world)
            // The rotation lands a tick late: the look flown is the last tick's, the rocket this tick's
            (last ?: now).copy(useFirework = now.useFirework).also { last = now }
        }
        assertEquals(0, run.collisions, "ground contacts")
        assertTrue(handBack in 0 until CLIMB_WITHIN, "hand-back at tick $handBack")
        assertTrue(run.path.last().x > RUNWAY_END, "flew the whole runway: ${run.path.last()}")
        val low = run.path.drop(handBack).filter { it.x < RUNWAY_END }.minOf { it.y }
        assertTrue(low > FLOOR_TOP + 2, "lowest over the runway after the hand-back: $low")
    }

    @Test
    fun `the Nether keeps its take-off`() {
        assertFalse(TakeoffClimb.climbs(DimensionProfiles.NETHER_DEFAULT))
        assertNull(TakeoffClimb.command(controller, deployed, east, floor(), DimensionProfiles.NETHER_DEFAULT, 0))
        assertTrue(TakeoffClimb.climbs(DimensionProfiles.forDimension("minecraft:overworld", -64, 320, 70)))
        assertNotNull(DimensionProfiles.forDimension("minecraft:the_end", 0, 256, 60).takeIf(TakeoffClimb::climbs))
    }

    private companion object {
        const val FLOOR_TOP = 70
        const val FLIGHT_TICKS = 80
        const val CLIMB_WITHIN = 40
        const val CORRIDOR_AHEAD = 12.0
        const val RUNWAY_TICKS = 220
        const val RUNWAY_END = 160.0
    }
}
