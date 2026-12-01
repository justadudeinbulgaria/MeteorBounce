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

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.floor

class BoatDriftControllerTest {

    @Test
    fun `on blue ice turning changes yaw before velocity producing a slip angle`() {
        // Heading +Z (yaw = 0° in Minecraft: -sin(0)=0, cos(0)=1) at 1.2 b/t on blue ice
        var state = BoatPhysicsState(
            x = 0.0,
            z = 0.0,
            vx = 0.0,
            vz = 1.2,
            yaw = 0f,
            deltaRotation = 0f,
            surface = BoatSurface.BLUE_ICE
        )
        repeat(8) {
            state = BoatModel.step(state, up = true, down = false, left = false, right = true)
        }
        val slip = abs(BoatModel.slipAngleDegrees(state))
        assertTrue(slip > 15f, "expected significant slip angle on blue ice turn, got $slip")
    }

    @Test
    fun `around a 90 degree blue ice corner the Tokyo Drift controller counter-steers early and completes the turn without hitting walls`() {
        // 7-wide blue-ice L-corridor:
        // Leg 1: x in -3..3, z in 0..40
        // Leg 2: x in 0..40, z in 34..40 (90° left turn toward +X, yaw = -90°)
        val world = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface =
                if (passable(x, z)) BoatSurface.BLUE_ICE else BoatSurface.LAND

            override fun passable(x: Int, z: Int): Boolean {
                val inLeg1 = x in -3..3 && z in 0..40
                val inLeg2 = x in -3..40 && z in 34..40
                return inLeg1 || inLeg2
            }
        }
        val waypoints = (0..37 step 3).map { PathPoint(0, 64, it) } +
            (3..38 step 3).map { PathPoint(it, 64, 37) }

        val controller = BoatDriftController(aggressionPercent = 100)
        var state = BoatPhysicsState(
            x = 0.5,
            z = 2.0,
            vx = 0.0,
            vz = 0.9,
            yaw = 0f,
            deltaRotation = 0f,
            surface = BoatSurface.BLUE_ICE
        )
        var hitWall = false
        var reachedExit = false
        var maxSlip = 0f
        var maxSpinRate = 0f

        for (tick in 0 until 180) {
            val input = controller.control(state, waypoints, world)
            state = BoatModel.step(state, input.up, input.down, input.left, input.right, BoatSurface.BLUE_ICE)
            val bx = floor(state.x).toInt()
            val bz = floor(state.z).toInt()
            if (!world.passable(bx, bz)) {
                hitWall = true
                break
            }
            val slip = abs(BoatModel.slipAngleDegrees(state))
            if (slip > maxSlip) maxSlip = slip
            val spin = abs(state.deltaRotation)
            if (spin > maxSpinRate) maxSpinRate = spin
            if (state.x >= 32.0 && state.z in 34.0..40.0) {
                reachedExit = true
                break
            }
        }

        assertFalse(hitWall, "Tokyo Drift controller hit corridor wall at (${state.x}, ${state.z})")
        assertTrue(reachedExit, "Tokyo Drift controller did not reach exit; ended at (${state.x}, ${state.z})")
        assertTrue(maxSlip > 10f, "expected drift slip angle during cornering, got $maxSlip")
        assertTrue(maxSpinRate <= 10.0f, "expected controlled spin rate without overspin (<= 10°/t), got $maxSpinRate")
        val exitYawError = abs(BoatModel.wrapDegrees(state.yaw - (-90f)))
        assertTrue(exitYawError <= 35f, "expected exit yaw aligned with -90° corridor without overspin, got yaw=${state.yaw}")
    }

    @Test
    fun `through an S-bend ice corridor the controller drifts both apexes without touching walls`() {
        // S-bend on ice:
        // Segment 1: x in -3..3, z in 0..25
        // Segment 2: x in -3..20, z in 19..25
        // Segment 3: x in 14..20, z in 19..45
        val world = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface =
                if (passable(x, z)) BoatSurface.ICE else BoatSurface.LAND

            override fun passable(x: Int, z: Int): Boolean {
                val seg1 = x in -3..3 && z in 0..25
                val seg2 = x in -3..20 && z in 19..25
                val seg3 = x in 14..20 && z in 19..45
                return seg1 || seg2 || seg3
            }
        }
        val waypoints = listOf(
            PathPoint(0, 64, 10),
            PathPoint(0, 64, 22),
            PathPoint(9, 64, 22),
            PathPoint(17, 64, 22),
            PathPoint(17, 64, 32),
            PathPoint(17, 64, 42)
        )
        val controller = BoatDriftController(aggressionPercent = 100)
        var state = BoatPhysicsState(
            x = 0.5,
            z = 2.0,
            vx = 0.0,
            vz = 0.7,
            yaw = 0f,
            deltaRotation = 0f,
            surface = BoatSurface.ICE
        )
        var hitWall = false
        var reachedEnd = false

        for (tick in 0 until 220) {
            val input = controller.control(state, waypoints, world)
            state = BoatModel.step(state, input.up, input.down, input.left, input.right, BoatSurface.ICE)
            if (!world.passable(floor(state.x).toInt(), floor(state.z).toInt())) {
                hitWall = true
                break
            }
            if (state.z >= 39.0 && state.x in 14.0..20.0) {
                reachedEnd = true
                break
            }
        }

        assertFalse(hitWall, "S-bend drift hit wall at (${state.x}, ${state.z})")
        assertTrue(reachedEnd, "S-bend drift did not reach end; stopped at (${state.x}, ${state.z})")
    }

    @Test
    fun `TrackScanner finds waypoints around a curved ice track without a coordinate goal`() {
        val world = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface =
                if (passable(x, z)) BoatSurface.BLUE_ICE else BoatSurface.LAND

            override fun passable(x: Int, z: Int): Boolean {
                val seg1 = x in -3..3 && z in 0..25
                val seg2 = x in -3..25 && z in 19..25
                return seg1 || seg2
            }
        }
        val pts = TrackScanner.scanCorridor(0.0, 5.0, 0f, world, maxRange = 36)
        assertTrue(pts.isNotEmpty(), "TrackScanner should produce corridor waypoints")
        assertTrue(pts.last().x > 5 || pts.last().z > 18, "TrackScanner should follow the curve ahead, got $pts")
    }

    @Test
    fun `TrackScanner recovers when initial boat yaw faces a dead-end wall`() {
        val world = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface =
                if (passable(x, z)) BoatSurface.BLUE_ICE else BoatSurface.LAND

            override fun passable(x: Int, z: Int): Boolean = x in 0..30 && z in -2..2
        }
        // Track runs along +X (yaw = -90°), but boat initially faces -X (yaw = +90°) at x = 1.5
        val pts = TrackScanner.scanCorridor(1.5, 0.0, 90f, world, maxRange = 24)
        assertTrue(pts.isNotEmpty(), "TrackScanner should find the open +X corridor even when facing +90°")
        assertTrue(pts.last().x >= 10, "Expected corridor along +X, got $pts")
    }

    @Test
    fun `with 1-block spaced Baritone waypoints on blue ice controller accelerates forward from rest`() {
        val world = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface =
                if (passable(x, z)) BoatSurface.BLUE_ICE else BoatSurface.LAND

            override fun passable(x: Int, z: Int): Boolean = x in 0..90 && z in -2..2
        }
        val waypoints = (2..87).map { PathPoint(it, 200, 0) }
        val controller = BoatDriftController(aggressionPercent = 100)
        val state = BoatPhysicsState(
            x = 2.7,
            z = 0.5,
            vx = 0.0,
            vz = 0.0,
            yaw = -90f,
            deltaRotation = 0f,
            surface = BoatSurface.BLUE_ICE
        )
        val input = controller.control(state, waypoints, world)
        assertTrue(input.up, "Expected forward thrust (up=true) on straight blue-ice corridor, got $input")
        assertFalse(input.down, "Expected no braking (down=false) on straight blue-ice corridor, got $input")
    }

    @Test
    fun `when brakeAtSpanEnd is enabled on blue ice controller brakes using velocity simulator near span end`() {
        val world = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface =
                if (passable(x, z)) BoatSurface.BLUE_ICE else BoatSurface.LAND

            override fun passable(x: Int, z: Int): Boolean = x in 0..95 && z in -2..2
        }
        val waypoints = (2..87).map { PathPoint(it, 200, 0) }
        val controller = BoatDriftController(aggressionPercent = 100, brakeAtSpanEnd = true)
        val fastNearEnd = BoatPhysicsState(
            x = 77.5,
            z = 0.5,
            vx = 1.35,
            vz = 0.0,
            yaw = -90f,
            deltaRotation = 0f,
            surface = BoatSurface.BLUE_ICE
        )
        val input = controller.control(fastNearEnd, waypoints, world)
        assertFalse(input.up, "Expected forward thrust cut when braking near span end, got $input")
        assertTrue(input.down, "Expected reverse braking (down=true) near span end on blue ice, got $input")
    }

    @Test
    fun `closed-loop TrackScanner and BoatDriftController rounds 90 degree blue-ice corner without overspin`() {
        // Exact geometry from test_racecar_blue_ice_drift:
        // Entry leg: x in -2..39, z in -2..2 (heading -90° / +X)
        // Exit leg:  x in 34..39, z in 3..40 (heading 0° / +Z)
        val world = object : DriftWorld {
            override fun surfaceAt(x: Int, z: Int): BoatSurface =
                if (passable(x, z)) BoatSurface.BLUE_ICE else BoatSurface.LAND

            override fun passable(x: Int, z: Int): Boolean {
                val entryLeg = x in -2..39 && z in -2..2
                val exitLeg = x in 34..39 && z in 3..40
                return entryLeg || exitLeg
            }
        }
        val controller = BoatDriftController(aggressionPercent = 100)
        var state = BoatPhysicsState(
            x = 3.5,
            z = 0.5,
            vx = 0.0,
            vz = 0.0,
            yaw = -90f,
            deltaRotation = 0f,
            surface = BoatSurface.BLUE_ICE
        )
        var trackYaw = state.yaw
        var maxZ = 0.0
        var maxOverspinYaw = -90f

        for (tick in 0 until 160) {
            val pts = TrackScanner.scanCorridor(state.x, state.z, trackYaw, world, maxRange = 48)
            if (pts.size >= 2) {
                val dx = (pts[1].x + 0.5) - state.x
                val dz = (pts[1].z + 0.5) - state.z
                if (kotlin.math.hypot(dx, dz) > 1.0) {
                    trackYaw = Math.toDegrees(kotlin.math.atan2(-dx, dz)).toFloat()
                }
            }
            val input = controller.control(state, pts, world)
            state = BoatModel.step(state, input.up, input.down, input.left, input.right, BoatSurface.BLUE_ICE)
            if (state.z > maxZ) maxZ = state.z
            if (state.yaw > maxOverspinYaw) maxOverspinYaw = state.yaw
            if (state.z >= 12.0) break
        }

        assertTrue(maxZ >= 10.0, "Expected boat to drift into +Z exit leg (z >= 10), got maxZ=$maxZ")
        assertTrue(maxOverspinYaw <= 45f, "Expected boat yaw not to overspin past +45°, got maxOverspinYaw=$maxOverspinYaw")
    }
}
