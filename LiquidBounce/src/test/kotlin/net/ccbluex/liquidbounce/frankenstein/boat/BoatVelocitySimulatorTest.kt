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

package net.ccbluex.liquidbounce.frankenstein.boat

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BoatVelocitySimulatorTest {

    @Test
    fun `terminal speed matches exact vanilla asymptotic limit on each surface`() {
        val blueIceBps = BoatVelocitySimulator.terminalSpeedBps(BoatSurface.BLUE_ICE)
        val iceBps = BoatVelocitySimulator.terminalSpeedBps(BoatSurface.ICE)
        val waterBps = BoatVelocitySimulator.terminalSpeedBps(BoatSurface.WATER_SOURCE)
        val landBps = BoatVelocitySimulator.terminalSpeedBps(BoatSurface.LAND)

        assertEquals(72.727, blueIceBps, 0.05)
        assertEquals(40.0, iceBps, 0.05)
        assertEquals(8.0, waterBps, 0.05)
        assertEquals(2.0, landBps, 0.05)
        assertTrue(blueIceBps > iceBps && iceBps > waterBps && waterBps > landBps)
    }

    @Test
    fun `multi-tick forward simulation converges toward terminal velocity on water and blue ice`() {
        val waterWorld = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface = BoatSurface.WATER_SOURCE
            override fun passable(x: Int, z: Int): Boolean = true
        }
        val blueIceWorld = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface = BoatSurface.BLUE_ICE
            override fun passable(x: Int, z: Int): Boolean = true
        }
        val startWater = BoatPhysicsState(0.5, 0.5, 0.0, 0.0, -90f, 0f, BoatSurface.WATER_SOURCE)
        val simWater = BoatVelocitySimulator.simulateConstantInput(
            initial = startWater,
            up = true,
            down = false,
            left = false,
            right = false,
            ticks = 80,
            world = waterWorld
        )
        assertEquals(80, simWater.frames.size)
        assertEquals(-1, simWater.firstCollisionTick)
        assertEquals(8.0, simWater.frames.last().speedBps, 0.05)

        val startIce = BoatPhysicsState(0.5, 0.5, 0.0, 0.0, -90f, 0f, BoatSurface.BLUE_ICE)
        val simIce = BoatVelocitySimulator.simulateConstantInput(
            initial = startIce,
            up = true,
            down = false,
            left = false,
            right = false,
            ticks = 80,
            world = blueIceWorld
        )
        assertTrue(simIce.peakSpeedBps > 40.0, "Expected >40 m/s after 80 ticks on blue ice, got ${simIce.peakSpeedBps}")
        assertTrue(simIce.totalDistance > simWater.totalDistance * 3.0)
    }

    @Test
    fun `braking simulation predicts significantly longer stopping distance on blue ice than water`() {
        val blueIceWorld = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface = BoatSurface.BLUE_ICE
            override fun passable(x: Int, z: Int): Boolean = true
        }
        val waterWorld = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface = BoatSurface.WATER_SOURCE
            override fun passable(x: Int, z: Int): Boolean = true
        }
        val fastIce = BoatPhysicsState(0.5, 0.5, 1.5, 0.0, -90f, 0f, BoatSurface.BLUE_ICE)
        val fastWater = BoatPhysicsState(0.5, 0.5, 0.4, 0.0, -90f, 0f, BoatSurface.WATER_SOURCE)

        val (iceStopTicks, iceStopDist) = BoatVelocitySimulator.simulateBraking(fastIce, blueIceWorld)
        val (waterStopTicks, waterStopDist) = BoatVelocitySimulator.simulateBraking(fastWater, waterWorld)

        assertTrue(iceStopTicks > waterStopTicks, "Blue ice stopping ticks ($iceStopTicks) must exceed water ($waterStopTicks)")
        assertTrue(iceStopDist > 20.0, "At 30 m/s on blue ice, stopping distance ($iceStopDist) should exceed 20 blocks")
        assertTrue(waterStopDist < 3.0, "In water, stopping distance ($waterStopDist) should be under 3 blocks")
    }

    @Test
    fun `forward trajectory simulator detects upcoming wall collision tick`() {
        val blockedWorld = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface = if (x < 10) BoatSurface.BLUE_ICE else BoatSurface.LAND
            override fun passable(x: Int, z: Int): Boolean = x < 10
        }
        val state = BoatPhysicsState(0.5, 0.5, 1.0, 0.0, -90f, 0f, BoatSurface.BLUE_ICE)
        val sim = BoatVelocitySimulator.simulateForward(state, -90f, 20, blockedWorld)
        assertTrue(sim.firstCollisionTick in 0..12, "Expected wall collision within 12 ticks, got ${sim.firstCollisionTick}")
        assertTrue(sim.frames.any { it.collided })
    }

    @Test
    fun `corner entry speed estimator recommends lower entry speed for sharper turns on blue ice`() {
        val gentle = BoatVelocitySimulator.recommendedCornerEntrySpeedBps(20f, BoatSurface.BLUE_ICE)
        val rightAngle = BoatVelocitySimulator.recommendedCornerEntrySpeedBps(90f, BoatSurface.BLUE_ICE)
        val hairpin = BoatVelocitySimulator.recommendedCornerEntrySpeedBps(135f, BoatSurface.BLUE_ICE)

        assertTrue(gentle > rightAngle, "Gentle turn speed ($gentle) must exceed 90° corner speed ($rightAngle)")
        assertTrue(rightAngle > hairpin, "90° corner speed ($rightAngle) must exceed hairpin speed ($hairpin)")
    }

    @Test
    fun `evaluateCornerBraking advises braking when approaching a 90 degree blue ice corner above safe entry speed`() {
        val world = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface = BoatSurface.BLUE_ICE
            override fun passable(x: Int, z: Int): Boolean = true
        }
        val cornerWaypoints = (0..20 step 4).map { PathPoint(it, 64, 0) } +
            (4..24 step 4).map { PathPoint(20, 64, it) }

        val overspeedState = BoatPhysicsState(8.5, 0.5, 2.2, 0.0, -90f, 0f, BoatSurface.BLUE_ICE)
        val advice = BoatVelocitySimulator.evaluateCornerBraking(overspeedState, cornerWaypoints, world)
        assertTrue(advice.turnAngleDeg > 60f, "Expected detected corner angle > 60°, got ${advice.turnAngleDeg}")
        assertTrue(advice.shouldBrake, "Expected shouldBrake=true when entering 90° corner at 44 m/s")

        val straightWaypoints = (0..40 step 4).map { PathPoint(it, 64, 0) }
        val straightAdvice = BoatVelocitySimulator.evaluateCornerBraking(overspeedState, straightWaypoints, world)
        assertTrue(!straightAdvice.shouldBrake, "Expected shouldBrake=false on straight corridor")
    }

    @Test
    fun `followYawInput turns 90 degrees on blue ice and brakes rotation without overspin`() {
        val blueIceWorld = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface = BoatSurface.BLUE_ICE
            override fun passable(x: Int, z: Int): Boolean = true
        }
        val start = BoatPhysicsState(0.5, 0.5, 0.0, 0.8, 0f, 0f, BoatSurface.BLUE_ICE)
        val sim = BoatVelocitySimulator.simulateForward(start, targetYaw = 90f, ticks = 45, world = blueIceWorld)

        val maxYaw = sim.frames.maxOf { it.state.yaw }
        val maxRate = sim.frames.maxOf { kotlin.math.abs(it.state.deltaRotation) }
        val endState = sim.finalState

        assertTrue(maxYaw <= 92.5f, "Expected no overspin past 92.5° when turning 0° -> 90° on blue ice, got maxYaw=$maxYaw")
        assertTrue(maxRate <= 8.0f, "Expected capped angular velocity <= 8°/tick on blue ice, got maxRate=$maxRate")
        assertEquals(90f, endState.yaw, 2.0f, "Expected final yaw settled at 90° ± 2°, got ${endState.yaw}")
        assertTrue(kotlin.math.abs(endState.deltaRotation) <= 1.0f, "Expected final spin rate damped <= 1°/tick, got ${endState.deltaRotation}")
    }

    @Test
    fun `followYawInput arrests an existing 14 deg per tick spin on blue ice without spinning out`() {
        val blueIceWorld = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface = BoatSurface.BLUE_ICE
            override fun passable(x: Int, z: Int): Boolean = true
        }
        val spinning = BoatPhysicsState(0.5, 0.5, 0.0, 0.8, 0f, 14f, BoatSurface.BLUE_ICE)
        // First tick must immediately counter-paddle left to fight the +14 deg/tick right spin
        val firstInput = BoatVelocitySimulator.followYawInput(spinning, desiredYaw = 0f)
        assertTrue(firstInput.left && !firstInput.right, "Expected immediate left counter-paddle against +14°/tick spin, got $firstInput")

        val sim = BoatVelocitySimulator.simulateForward(spinning, targetYaw = 0f, ticks = 60, world = blueIceWorld)
        assertEquals(0f, sim.finalState.yaw, 2.5f, "Expected recovery back to 0° heading, got ${sim.finalState.yaw}")
        assertTrue(kotlin.math.abs(sim.finalState.deltaRotation) <= 1.0f, "Expected spin rate arrested, got ${sim.finalState.deltaRotation}")
    }

    @Test
    fun `exactCounterSteerDegrees cancels lateral velocity over the simulated horizon`() {
        // Boat sliding +X (vx = 0.28) while entering a +Z (0°) blue-ice corridor
        var state = BoatPhysicsState(0.5, 0.5, 0.28, 0.65, 0f, 0f, BoatSurface.BLUE_ICE)
        val counterDeg = BoatModel.exactCounterSteerDegrees(state, targetHeadingYaw = 0f, horizonTicks = 18, maxCounterSteerDeg = 35f)
        assertTrue(counterDeg > 5f, "Expected positive counter-steer angle to cancel +X drift, got $counterDeg")
        // Stepping 18 ticks fixed at yaw = counterDeg should reduce lateral velocity vx near 0
        repeat(18) {
            state = BoatModel.step(state.copy(yaw = counterDeg, deltaRotation = 0f), up = true, down = false, left = false, right = false)
        }
        assertEquals(0.0, state.vx, 0.02, "Expected exact counter-steer angle to cancel lateral vx over 18 ticks, got vx=${state.vx}")
    }
}
