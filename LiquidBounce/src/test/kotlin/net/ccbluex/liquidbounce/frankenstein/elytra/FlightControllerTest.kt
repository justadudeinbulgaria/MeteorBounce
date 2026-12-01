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
import kotlin.test.assertTrue

class FlightControllerTest {

    private val controller = FlightController()

    /** Gliding east at [speed] blocks per tick */
    private fun start(x: Double, y: Double, z: Double, speed: Double = 1.5, fireworks: Int = 64) =
        FlightState(V3(x, y, z), V3(speed, 0.0, 0.0), -90f, 0f, 0, fireworks)

    private fun straight(y: Double, z: Double, toX: Int) = (0..toX step 4).map { V3(it.toDouble(), y, z) }

    @Test
    fun `a pillar forest is crossed without touching a block`() {
        val world = SimWorld()
        // Two rows of 2×2 pillars every 6 blocks, a lane 6 wide between them
        for (x in 10..200 step 6) {
            world.fill(x, 30, 0, x + 1, 120, 1)
            world.fill(x, 30, 8, x + 1, 120, 9)
        }
        val run = world.fly(controller, start(0.5, 80.0, 5.0), straight(80.0, 5.0, 200), 400)
        assertEquals(0, run.collisions)
        assertTrue(run.closestToEnd < 30, "closest ${run.closestToEnd}")
    }

    @Test
    fun `a low ceiling is flown under`() {
        val world = SimWorld()
        world.fill(20, 84, -10, 120, 90, 10)
        val run = world.fly(controller, start(0.5, 80.0, 0.5), straight(80.0, 0.5, 140), 300)
        assertEquals(0, run.collisions)
        assertTrue(run.closestToEnd < 30, "closest ${run.closestToEnd}")
    }

    @Test
    fun `a 3-wide gap in a wall is threaded`() {
        val world = SimWorld()
        world.fill(60, 40, -20, 60, 120, 20)
        world.clear(60, 79, -1, 60, 81, 1)
        val run = world.fly(controller, start(0.5, 80.0, 0.5), straight(80.0, 0.5, 120), 300)
        assertEquals(0, run.collisions)
        assertTrue(run.closestToEnd < 30, "closest ${run.closestToEnd}")
    }

    @Test
    fun `a wall just below the route is cleared although a straight glide would sag into it`() {
        val world = SimWorld()
        for (x in 30..150 step 30) world.fill(x, 0, -20, x + 2, 79, 20)
        val run = world.fly(controller, start(0.5, 80.5, 0.5, speed = 1.0), straight(80.5, 0.5, 160), 300)
        assertEquals(0, run.collisions)
    }

    @Test
    fun `a firework is never used when the boost would hit terrain`() {
        val world = SimWorld()
        world.fill(10, 0, -30, 12, 100, 30)
        val route = listOf(V3(0.5, 80.0, 0.5), V3(11.0, 104.0, 0.5), V3(60.0, 104.0, 0.5))
        val run = world.fly(controller, start(0.5, 80.0, 0.5, speed = 0.5), route, 300)
        assertEquals(0, run.collisions)
        assertTrue(run.fireworksUsed >= 1, "climbing over needs a boost")
    }

    @Test
    fun `the reserve is kept`() {
        val run = SimWorld().fly(controller, start(0.5, 200.0, 0.5, speed = 0.4, fireworks = 3), straight(200.0, 0.5, 400), 200)
        assertTrue(run.commands.none { it.useFirework })
    }

    @Test
    fun `on a long straight leg the aim is ahead of the player, not behind`() {
        val route = listOf(V3(0.0, 80.0, 0.0), V3(200.0, 80.0, 0.0), V3(200.0, 80.0, 200.0))
        // The vertex behind (x 0) is nearer than the one ahead (x 200)
        val aim = RouteAhead.aim(start(60.5, 80.0, 0.5), route, SimWorld(), FlightParams())
        assertTrue(aim.x > 80, "aim $aim")
    }

    @Test
    fun `a stall just above the ground fires a rocket to climb away, even from the reserve`() {
        val world = SimWorld()
        world.fill(-50, 0, -50, 150, 1, 50)
        val stalled = FlightState(V3(0.5, 5.0, 0.5), V3(0.1, -0.4, 0.0), -90f, 0f, 0, 3)
        val command = controller.command(stalled, listOf(V3(0.5, 5.0, 0.5), V3(100.0, 30.0, 0.5)), world)
        assertTrue(command.useFirework, "$command")
    }

    @Test
    fun `a landing approach does not rocket away from the ground it is landing on`() {
        val world = SimWorld()
        world.fill(-50, 0, -50, 150, 63, 50)
        val landing = FlightController(FlightParams(cruiseSpeed = 0.0, landing = true))
        val approach = FlightState(V3(0.5, 65.0, 0.5), V3(0.8, -0.3, 0.0), -90f, 10f, 0, 3)
        val command = landing.command(approach, listOf(approach.pos, V3(8.5, 64.0, 0.5)), world)
        assertTrue(!command.useFirework && command.pitch > -45f, "$command")
    }

    @Test
    fun `a landing approach glides the line to the spot instead of diving`() {
        val world = SimWorld()
        world.fill(-50, 0, -50, 150, 63, 50)
        val landing = FlightController(FlightParams(cruiseSpeed = 0.0, landing = true))
        val approach = FlightState(V3(0.5, 72.0, 0.5), V3(0.6, -0.1, 0.0), -90f, 10f, 0, 3)
        val spot = V3(20.5, 64.0, 0.5)
        val direct = FlightController.pitchTo(approach.pos, spot)
        val command = landing.command(approach, listOf(approach.pos, spot), world)
        assertTrue(kotlin.math.abs(command.pitch - direct) <= 10f, "pitch ${command.pitch}, glide line $direct")
    }

    @Test
    fun `a take-off rocket is not used when the boost would hit a ceiling`() {
        val ceiling = SimWorld()
        ceiling.fill(-20, 68, -20, 40, 70, 20)
        val takingOff = FlightState(V3(0.5, 64.5, 0.5), V3(0.1, 0.2, 0.0), -90f, -30f, 0, 64)
        assertTrue(!controller.boostClear(takingOff, -90f, -30f, ceiling))
        assertTrue(controller.boostClear(takingOff, -90f, -30f, SimWorld()))
    }

    @Test
    fun `a take-off rocket from flat ground is clear of the floor it jumped from`() {
        val flat = SimWorld()
        flat.fill(-20, 0, -20, 60, 69, 20)
        val jumped = FlightState(V3(0.5, 71.2, 0.5), V3(0.0, -0.03, 0.0), -90f, -30f, 0, 64)
        assertTrue(controller.boostClear(jumped, -90f, -30f, flat))
    }

    @Test
    fun `with a pillar in front the take-off looks steeper or aside until the rocket is clear`() {
        val world = SimWorld()
        world.fill(-20, 0, -20, 60, 69, 20)
        world.fill(6, 70, -3, 9, 100, 3)
        val jumped = FlightState(V3(0.5, 71.2, 0.5), V3(0.0, -0.03, 0.0), -90f, -30f, 0, 64)
        assertTrue(!controller.boostClear(jumped, -90f, -30f, world))
        val look = controller.takeoffLook(jumped, -90f, world)
        assertTrue(look != null && controller.boostClear(jumped, look.yaw, look.pitch, world), "look $look")
        assertEquals(FlightCommand(-90f, -30f, true), controller.takeoffLook(jumped, -90f, SimWorld()))
    }

    @Test
    fun `under a low roof the take-off looks shallow enough for the rocket to stay clear`() {
        // A cave or a portal hut: the roof 10 blocks above the floor stops every steep take-off
        val cave = SimWorld()
        cave.fill(-20, 0, -20, 60, 69, 20)
        cave.fill(-20, 80, -20, 60, 90, 20)
        val jumped = FlightState(V3(0.5, 71.2, 0.5), V3(0.0, -0.03, 0.0), -90f, -30f, 0, 64)
        val look = controller.takeoffLook(jumped, -90f, cave)
        assertTrue(look != null && controller.boostClear(jumped, look.yaw, look.pitch, cave), "look $look")
    }

    @Test
    fun `with nothing ahead in clear sight the aim still points along the route, not at the player`() {
        val wall = SimWorld()
        wall.fill(1, 70, -5, 1, 90, 5)
        val pos = V3(0.5, 80.0, 0.5)
        val route = listOf(pos, V3(40.5, 80.0, 0.5))
        val aim = RouteAhead.aim(FlightState(pos, V3(0.5, 0.0, 0.0), -90f, 0f, 0, 0), route, wall, FlightParams())
        assertTrue((aim - pos).length() > 1.0, "aim $aim")
        assertEquals(-90f, FlightController.yawTo(pos, aim), 0.01f)
    }

    @Test
    fun `touching down on the floor is not a crash`() {
        val world = SimWorld()
        world.fill(-50, 0, -50, 150, 63, 50)
        val gliding = FlightState(V3(0.5, 64.6, 0.5), V3(1.0, -0.3, 0.0), -90f, 10f, 0, 0)
        assertEquals(0.0, controller.predictedCrash(gliding, world))
    }

    @Test
    fun `a landing glide that can only come down gently on the floor reports no crash`() {
        // Low over a flat floor under a low roof, the spot far ahead: every pitch tried comes down (or meets the roof),
        // and the one chosen touches down gently (Safe mode reads a reported crash speed as running into a wall)
        val world = SimWorld()
        world.fill(-50, 0, -50, 150, 63, 50)
        world.fill(-50, 67, -50, 150, 70, 50)
        val landing = FlightController(FlightParams(cruiseSpeed = 0.0, landing = true))
        val low = FlightState(V3(0.5, 64.6, 0.5), V3(0.4, -0.1, 0.0), -90f, 0f, 0, 0)
        val command = landing.command(low, listOf(low.pos, V3(60.5, 64.0, 0.5)), world, land = V3(60.5, 64.0, 0.5))
        assertEquals(0.0, command.crashSpeed, "$command")
    }

    @Test
    fun `a rocket still attached after its usual time still counts as pushing`() {
        // A flight-duration 3 rocket burns 40–51 ticks, and on a slow server any rocket lasts longer in client ticks
        assertEquals(15, FlightController.boostLeft(5, rocketAttached = true))
        assertTrue(FlightController.boostLeft(30, rocketAttached = true) > 0)
        assertEquals(0, FlightController.boostLeft(30, rocketAttached = false))
    }

    @Test
    fun `predictedCrash reports the speed into a wall`() {
        val world = SimWorld()
        world.fill(8, 0, -10, 8, 200, 10)
        val flying = start(0.5, 80.0, 0.5)
        assertTrue(controller.predictedCrash(flying, world) > 1.0)
        assertEquals(0.0, controller.predictedCrash(flying, SimWorld()))
    }

    @Test
    fun `when gliding with sideways velocity slip controller counter-steers yaw to stay on route`() {
        // Route runs east along +X (directYaw = -90°), but player has strong southward drift (mz = +0.6)
        val drifting = FlightState(V3(0.5, 80.0, 0.5), V3(1.2, 0.0, 0.6), -90f, 0f, 0, 64)
        val cmd = controller.command(drifting, straight(80.0, 0.5, 160), SimWorld())
        // Counter-steering north of east means yaw < -90° (e.g. -105°..-120°)
        assertTrue(cmd.yaw < -92f, "expected slip-compensated yaw < -92° to cancel +Z drift, got ${cmd.yaw}")
    }

    @Test
    fun `minSafeY void floor prevents diving into End void and fires rocket when stalling near floor`() {
        val endController = FlightController(FlightParams(minSafeY = 24.0))
        val lowOverVoid = FlightState(V3(0.5, 25.2, 0.5), V3(0.2, -0.4, 0.0), -90f, 30f, 0, 8)
        val cmd = endController.command(lowOverVoid, listOf(lowOverVoid.pos, V3(80.0, 10.0, 0.5)), SimWorld())
        assertTrue(cmd.pitch <= 0f, "expected climbing/level pitch above End void floor, got ${cmd.pitch}")
        assertTrue(cmd.useFirework, "expected rocket escape when stalling right above void floor, got $cmd")
    }
}
