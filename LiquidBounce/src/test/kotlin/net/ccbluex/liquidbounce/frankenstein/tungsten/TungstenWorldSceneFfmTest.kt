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
package net.ccbluex.liquidbounce.frankenstein.tungsten

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout

class TungstenWorldSceneFfmTest {

    private fun withStoneContext(block: (Long) -> Unit) {
        assertTrue(TungstenNative.isSceneAvailable, "Native library with the WorldScene ABI must load in JUnit")
        val ctx = TungstenNative.createContext(-64, 384)
        assertTrue(ctx != 0L)
        try {
            Arena.ofConfined().use { arena ->
                val props = arena.allocate(TungstenNative.VOXEL_PROPS_BYTES * 2, 64L)
                props.fill(0)
                val stoneOff = TungstenNative.VOXEL_PROPS_BYTES
                props.set(ValueLayout.JAVA_BYTE, stoneOff + 0L, 1) // FULL_CUBE
                props.set(ValueLayout.JAVA_FLOAT, stoneOff + 16L, 0.6f)
                props.set(ValueLayout.JAVA_FLOAT, stoneOff + 20L, 1.0f)
                props.set(ValueLayout.JAVA_FLOAT, stoneOff + 24L, 1.0f)
                TungstenNative.setArchetypes(ctx, props, 2)
            }
            block(ctx)
        } finally {
            TungstenNative.destroyContext(ctx)
        }
    }

    private val idle = NativeControlInput(0, 0, false, false, false, false, false, false, 0f, 0f)

    @Test
    fun `scene blob layout matches SceneSnapshot hpp`() {
        assertEquals(64L, WorldScenePacker.HEADER_BYTES)
        assertEquals(32L, WorldScenePacker.COLLIDER_BYTES)
        assertEquals(16L, WorldScenePacker.FLUID_CELL_BYTES)
        assertEquals(32L, WorldScenePacker.PUSH_ENTITY_BYTES)
        assertEquals(48L, WorldScenePacker.PROJECTILE_BYTES)
        assertEquals(32L, WorldScenePacker.EXPLOSIVE_BYTES)
        assertEquals(64L, WorldScenePacker.TRACKED_PLAYER_BYTES)
        assertEquals(15_424L, WorldScenePacker.CAPACITY_BYTES)
        // Owner id rides in the upper 24 bits (signed), kind in the low byte
        assertEquals((7 shl 8) or 1, WorldScenePacker.packOwnerAndKind(7, 1))
        assertEquals(-1, WorldScenePacker.packOwnerAndKind(-1, 0xFF) shr 8)
    }

    @Test
    fun `forward tick simulation respects safeWalk clipLedged and round-trips state flags`() = withStoneContext { ctx ->
        TungstenNative.setBlock(ctx, 0, 63, 0, 1)

        val start = PlayerPhysicsSnapshot(x = 0.5f, y = 64f, z = 0.95f, yaw = 0f, onGround = true)
        val safeWalkIn = NativeControlInput(
            forward = 1, strafe = 0, jump = false, sneak = false, sprint = false,
            paddleLeft = false, paddleRight = false, boost = false,
            yawDelta = 0f, pitchDelta = 0f, forceSafeWalk = true,
        )
        val states = TungstenNative.simulatePlayerTicks(ctx, start, listOf(safeWalkIn), tickCount = 6)
        assertEquals(6, states.size)
        assertTrue(states.any { it.clipLedged }, "forceSafeWalk must set clipLedged at pillar edge")
        assertFalse(states.last().sneaking, "forceSafeWalk must not force sneak pose")
        assertTrue(states.all { it.y >= 63.999f }, "SafeWalk must keep the player on the pillar")

        // Without SafeWalk the same input walks off the 1x1 pillar
        val plain = safeWalkIn.copy(forceSafeWalk = false)
        val falling = TungstenNative.simulatePlayerTicks(ctx, start, listOf(plain), tickCount = 12)
        assertTrue(falling.last().y < 63.5f, "Plain walking must fall off the pillar edge")

        // Levitation round-trips through PSF_HAS_LEVITATION + levitationAmp
        val lev = TungstenNative.simulatePlayerTicks(
            ctx, start.copy(z = 0.5f, levitationAmp = 1), listOf(idle), tickCount = 3,
        )
        assertEquals(1, lev.last().levitationAmp)
        assertTrue(lev.last().y > 64.0f, "Levitation II must lift the player")
    }

    @Test
    fun `wall-clipped arrow is reported by queryProjectiles and never triggers evasion`() = withStoneContext { ctx ->
        for (x in -3..3) for (z in -3..8) TungstenNative.setBlock(ctx, x, 63, z, 1)
        TungstenNative.setBlock(ctx, 0, 64, 4, 1)
        TungstenNative.setBlock(ctx, 0, 65, 4, 1)

        Arena.ofConfined().use { arena ->
            val buf = arena.allocate(64L + 48L, 8L)
            buf.fill(0)
            WorldScenePacker.writeHeader(
                buf, borderMinX = -50.0, borderMaxX = 50.0, borderMinZ = -50.0, borderMaxZ = 50.0,
                colliderCount = 0, fluidCellCount = 0, projectileCount = 1,
                explosiveCount = 0, trackedPlayerCount = 0, pushEntityCount = 0, ultrawarm = false,
            )
            WorldScenePacker.writeProjectile(
                buf, offset = 64L,
                x = 0.5f, y = 65.0f, z = 7.5f, vx = 0f, vy = 0.02f, vz = -1.5f,
                gravity = 0.05f, drag = 0.99f, waterDrag = 0.6f, radius = 0.3f,
                entityId = 42, ownerId = 7, kind = WorldScenePacker.KIND_ARROW,
            )
            TungstenNative.updateScene(ctx, buf, 112)
        }

        val projs = TungstenNative.queryProjectiles(ctx, maxProjectiles = 4, maxTicksPerProj = 20)
        assertEquals(1, projs.size)
        assertEquals(42, projs[0].entityId)
        assertEquals(7, projs[0].ownerId)
        assertEquals(WorldScenePacker.KIND_ARROW, projs[0].kind)
        assertTrue(projs[0].stopTick in 1..4, "Arrow must stop at wall z=4..5, was ${projs[0].stopTick}")
        assertEquals(21, projs[0].ticks + 1)
        assertTrue(projs[0].z(20) > 4.5f, "Path must end at the wall impact point")

        val start = PlayerPhysicsSnapshot(x = 0.5f, y = 64f, z = 0.5f, onGround = true)
        val decision = TungstenNative.planEvasion(
            ctx, startState = start, currentInput = idle,
            allowRotations = true, allowJump = true, allowSprint = true, safeMargin = 1.5f,
        )
        assertNotNull(decision)
        assertFalse(decision!!.threatened, "Wall-blocked arrow must not trigger evasion")
    }

    @Test
    fun `open arrow triggers a dodge away from the world border`() = withStoneContext { ctx ->
        for (x in -6..6) for (z in -6..12) TungstenNative.setBlock(ctx, x, 63, z, 1)
        Arena.ofConfined().use { arena ->
            val buf = arena.allocate(64L + 48L, 8L)
            buf.fill(0)
            // Border right next to the player on -X: the only safe dodge direction is +X
            WorldScenePacker.writeHeader(
                buf, borderMinX = -0.2, borderMaxX = 50.0, borderMinZ = -50.0, borderMaxZ = 50.0,
                colliderCount = 0, fluidCellCount = 0, projectileCount = 1,
                explosiveCount = 0, trackedPlayerCount = 0, pushEntityCount = 0, ultrawarm = false,
            )
            WorldScenePacker.writeProjectile(
                buf, offset = 64L,
                x = 0.5f, y = 65.0f, z = 10.0f, vx = 0f, vy = 0.05f, vz = -1.6f,
                gravity = 0.05f, drag = 0.99f, waterDrag = 0.6f, radius = 0.3f,
                entityId = 43, ownerId = 0, kind = WorldScenePacker.KIND_ARROW,
            )
            TungstenNative.updateScene(ctx, buf, 112)
        }
        val start = PlayerPhysicsSnapshot(x = 0.5f, y = 64f, z = 0.5f, onGround = true)
        val decision = TungstenNative.planEvasion(ctx, start, idle, true, true, true, 1.5f)
        assertNotNull(decision)
        assertTrue(decision!!.threatened)
        assertTrue(decision.evaded)
        assertTrue(decision.terminalX > 1.0f, "Dodge must go +X, away from the border; terminalX=${decision.terminalX}")
    }
}
