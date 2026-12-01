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
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout

class ModuleTickRolloutLogicTest {

    private fun withContext(slipperiness: Float = 0.6f, block: (Long) -> Unit) {
        val ctx = TungstenNative.createContext(-64, 384)
        assertTrue(ctx != 0L)
        try {
            Arena.ofConfined().use { arena ->
                val props = arena.allocate(TungstenNative.VOXEL_PROPS_BYTES * 2, 64L)
                props.fill(0)
                val s1 = TungstenNative.VOXEL_PROPS_BYTES
                props.set(ValueLayout.JAVA_BYTE, s1 + 0L, 1)
                props.set(ValueLayout.JAVA_FLOAT, s1 + 16L, slipperiness)
                props.set(ValueLayout.JAVA_FLOAT, s1 + 20L, 1.0f)
                props.set(ValueLayout.JAVA_FLOAT, s1 + 24L, 1.0f)
                TungstenNative.setArchetypes(ctx, props, 2)
            }
            block(ctx)
        } finally {
            TungstenNative.destroyContext(ctx)
        }
    }

    @Test
    fun `SafeWalkReentrancyGuard blocks nested PlayerSafeWalkEvent recursion`() {
        // Review Focus #4
        var outerRan = false
        var innerRan = false
        val first = SafeWalkReentrancyGuard.runIfNotEntered {
            outerRan = true
            innerRan = SafeWalkReentrancyGuard.runIfNotEntered { true } ?: false
            true
        }
        assertEquals(true, first)
        assertTrue(outerRan)
        assertFalse(innerRan, "Nested SafeWalk evaluation must short-circuit to prevent recursion")
        // The guard is released afterwards
        assertEquals(1, SafeWalkReentrancyGuard.runIfNotEntered { 1 })
    }

    @Test
    fun `steerControl maps target bearing to WASD and brakes inside stopping distance`() {
        // Facing south (+Z, yaw 0): east (+X) is to the left, west (-X) to the right
        val atOrigin = PlayerPhysicsSnapshot(x = 0.5f, y = 64f, z = 0.5f, yaw = 0f, onGround = true)
        val ahead = HoleSnapPlanner.steerControl(atOrigin, 0.5, 4.5)
        assertEquals(1, ahead.forward)
        assertEquals(0, ahead.strafe)
        val east = HoleSnapPlanner.steerControl(atOrigin, 4.5, 0.5)
        assertEquals(0, east.forward)
        assertEquals(-1, east.strafe)
        val westBehind = HoleSnapPlanner.steerControl(atOrigin, -3.5, -3.5)
        assertEquals(-1, westBehind.forward)
        assertEquals(1, westBehind.strafe)
        // Moving fast 0.3 m from the target: release keys and let friction stop the player
        val fast = atOrigin.copy(vz = 0.2f)
        val brake = HoleSnapPlanner.steerControl(fast, 0.5, 0.8)
        assertEquals(0, brake.forward)
        assertEquals(0, brake.strafe)
    }

    @Test
    fun `HoleSnapPlanner prefers physically reachable hole over closer walled-off hole`() = withContext { ctx ->
        for (x in -6..6) for (z in -6..6) TungstenNative.setBlock(ctx, x, 63, z, 1)
        // Hole A (2, 63, 0) is closer (2 m) but a 2-high wall at x=1 blocks it
        TungstenNative.setBlock(ctx, 2, 63, 0, 0)
        TungstenNative.setBlock(ctx, 2, 62, 0, 1)
        for (z in -2..2) {
            TungstenNative.setBlock(ctx, 1, 64, z, 1)
            TungstenNative.setBlock(ctx, 1, 65, z, 1)
        }
        // Hole B (-3, 63, 0) is open
        TungstenNative.setBlock(ctx, -3, 63, 0, 0)
        TungstenNative.setBlock(ctx, -3, 62, 0, 1)

        val start = PlayerPhysicsSnapshot(x = 0.5f, y = 64f, z = 0.5f, onGround = true)
        val holeA = BlockPos(2, 63, 0)
        val holeB = BlockPos(-3, 63, 0)
        assertNull(HoleSnapPlanner.estimateTicksToHole(ctx, start, holeA, maxTicks = 30))
        val ticksB = HoleSnapPlanner.estimateTicksToHole(ctx, start, holeB, maxTicks = 30)
        assertNotNull(ticksB)
        assertTrue(ticksB!! in 8..30, "Open hole 3 m away should take 8..30 ticks, took $ticksB")

        val chosen = HoleSnapPlanner.rankCandidateHoles(ctx, start, listOf(holeA, holeB), predictTicks = 30)
        assertEquals(holeB, chosen)
        // Nothing reachable -> null so the module falls back to the nearest hole
        assertNull(HoleSnapPlanner.rankCandidateHoles(ctx, start, listOf(holeA), predictTicks = 30))
    }

    @Test
    fun `SafeWalkTrajectoryEvaluator catches a blue-ice slide 1_4 m before a void edge`() =
        withContext(slipperiness = 0.989f) { ctx ->
            // Blue-ice runway ending at z = 3 (z >= 3 is void down to the world floor)
            for (x in -2..2) for (z in -2..2) TungstenNative.setBlock(ctx, x, 63, z, 1)

            // 1.4 m from the edge, beyond the old 0.65 m static probe, sliding at 0.42 b/t
            val sliding = PlayerPhysicsSnapshot(x = 0.5f, y = 64f, z = 1.6f, vz = 0.42f, yaw = 0f, onGround = true)
            val coast = NativeControlInput(0, 0, false, false, false, false, false, false, 0f, 0f, ignoreLedgeClip = true)
            assertTrue(SafeWalkTrajectoryEvaluator.wouldEnterLethalDropOrHazard(ctx, sliding, coast, minY = -64, lookaheadTicks = 6))

            // Standing still at the same spot is safe
            val still = sliding.copy(vz = 0f)
            assertFalse(SafeWalkTrajectoryEvaluator.wouldEnterLethalDropOrHazard(ctx, still, coast, minY = -64, lookaheadTicks = 6))
        }

    @Test
    fun `SafeWalkTrajectoryEvaluator allows a short step down`() = withContext { ctx ->
        // Two-level floor: y=63 for z<=1, y=61 (2 blocks lower) for z>=2 -> landing is harmless
        for (x in -2..2) {
            for (z in -2..1) TungstenNative.setBlock(ctx, x, 63, z, 1)
            for (z in 2..6) TungstenNative.setBlock(ctx, x, 61, z, 1)
        }
        val walking = PlayerPhysicsSnapshot(x = 0.5f, y = 64f, z = 1.4f, vz = 0.2f, yaw = 0f, onGround = true)
        val forward = NativeControlInput(1, 0, false, false, false, false, false, false, 0f, 0f, ignoreLedgeClip = true)
        assertFalse(SafeWalkTrajectoryEvaluator.wouldEnterLethalDropOrHazard(ctx, walking, forward, minY = -64, lookaheadTicks = 6))
    }
}
