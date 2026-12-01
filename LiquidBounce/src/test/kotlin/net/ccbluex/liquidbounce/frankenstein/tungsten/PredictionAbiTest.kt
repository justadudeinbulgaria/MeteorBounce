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

import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.world.level.block.Blocks
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout

class PredictionAbiTest {

    private val sprint = NativeControlInput(1, 0, false, false, true, false, false, false, 0f, 0f)

    private fun stoneContext(block: (Long) -> Unit) {
        assertTrue(TungstenNative.isPredictionAvailable, "prediction-core native ABI must load in JUnit")
        val ctx = TungstenNative.createContext(-64, 384)
        try {
            Arena.ofConfined().use { arena ->
                val props = arena.allocate(TungstenNative.VOXEL_PROPS_BYTES * 2, 64L)
                props.fill(0)
                val s1 = TungstenNative.VOXEL_PROPS_BYTES
                props.set(ValueLayout.JAVA_BYTE, s1, 1)
                props.set(ValueLayout.JAVA_FLOAT, s1 + 16L, 0.6f)
                props.set(ValueLayout.JAVA_FLOAT, s1 + 20L, 1.0f)
                props.set(ValueLayout.JAVA_FLOAT, s1 + 24L, 1.0f)
                TungstenNative.setArchetypes(ctx, props, 2)
            }
            for (x in -8..8) for (z in -8..8) TungstenNative.setBlock(ctx, x, 63, z, 1)
            block(ctx)
        } finally {
            TungstenNative.destroyContext(ctx)
        }
    }

    @Test
    fun `batch job layout is 80 bytes with spec offsets`() {
        Arena.ofConfined().use { arena ->
            val buf = arena.allocate(TungstenAbi.BATCH_JOB_BYTES, 8L)
            val job = BatchJobSpec(
                startIndex = 3, model = 2, ticks = 40, inputOffset = 5, inputCount = 7, ignoreEntityId = 99,
                outOffset = 11,
                overrides = SimOverridesAbi(jumpImpulse = 0.3f, stepHeight = 1.0f, velX = 0.1f, velY = 0.2f, velZ = 0.3f),
                ballistic = BallisticAbi(gravity = 0.04f, drag = 0.98f, groundFriction = 0.6f, halfWidth = 0.125f, height = 0.25f),
            )
            TungstenAbi.writeBatchJob(buf, 0L, job)
            assertEquals(80L, TungstenAbi.BATCH_JOB_BYTES)
            assertEquals(3, buf.get(ValueLayout.JAVA_INT, 0L))
            assertEquals(2, buf.get(ValueLayout.JAVA_INT, 4L))
            assertEquals(40, buf.get(ValueLayout.JAVA_INT, 8L))
            assertEquals(5, buf.get(ValueLayout.JAVA_INT, 12L))
            assertEquals(7, buf.get(ValueLayout.JAVA_INT, 16L))
            assertEquals(99, buf.get(ValueLayout.JAVA_INT, 20L))
            assertEquals(11, buf.get(ValueLayout.JAVA_INT, 24L))
            assertEquals(1 or 2 or 4, buf.get(ValueLayout.JAVA_INT, 28L))
            assertEquals(0.3f, buf.get(ValueLayout.JAVA_FLOAT, 32L))
            assertEquals(1.0f, buf.get(ValueLayout.JAVA_FLOAT, 36L))
            assertEquals(0.2f, buf.get(ValueLayout.JAVA_FLOAT, 44L))
            assertEquals(0.04f, buf.get(ValueLayout.JAVA_FLOAT, 52L))
            assertEquals(0.25f, buf.get(ValueLayout.JAVA_FLOAT, 68L))
        }
    }

    @Test
    fun `player state prediction fields round trip`() {
        Arena.ofConfined().use { arena ->
            val buf = arena.allocate(TungstenNative.SIM_STATE_BYTES, 64L)
            TungstenAbi.writeSimState(buf, PlayerPhysicsSnapshot(x = 1f, y = 2f, z = 3f, boostTicks = 7))
            assertEquals(7, buf.get(ValueLayout.JAVA_BYTE, 50L).toInt())
            buf.set(ValueLayout.JAVA_SHORT, 48L, 0x0041.toShort())
            buf.set(ValueLayout.JAVA_FLOAT, 52L, 1.27f)
            buf.set(ValueLayout.JAVA_INT, 36L, buf.get(ValueLayout.JAVA_INT, 36L) or (1 shl 17))
            val s = TungstenAbi.readPlayerState(buf, 0L)
            assertEquals(0x0041, s.hazardBits)
            assertEquals(1.27f, s.eyeHeight)
            assertTrue(s.supported)
            assertEquals(7, s.boostTicks)
        }
    }

    @Test
    fun `simulateBatch matches simulatePlayerTicks`() = stoneContext { ctx ->
        val start = PlayerPhysicsSnapshot(x = 0.5f, y = 64f, z = 0.5f, vy = -0.0784f, yaw = -90f, onGround = true)
        val single = TungstenNative.simulatePlayerTicks(ctx, start, listOf(sprint), 12)
        val batch = TungstenNative.simulateBatch(
            ctx, listOf(start), listOf(BatchJobSpec(startIndex = 0, model = 0, ticks = 12, inputOffset = 0, inputCount = 1)),
            listOf(sprint),
        )
        assertTrue(batch != null)
        for (t in 0 until 12) {
            assertEquals(single[t].x, batch!!.x(0, t))
            assertEquals(single[t].z, batch.z(0, t))
            assertEquals(single[t].vx, batch.vx(0, t))
        }
        assertTrue((batch!!.flags(0, 11) and (1 shl 17)) != 0, "PSF_SUPPORTED on the floor")
        assertEquals(1.62f, batch.eyeHeight(0, 11), 1e-4f)
    }

    @Test
    fun `invalid batch returns null`() = stoneContext { ctx ->
        val start = PlayerPhysicsSnapshot(x = 0.5f, y = 64f, z = 0.5f)
        assertNull(TungstenNative.simulateBatch(ctx, listOf(start), listOf(BatchJobSpec(0, 0, 0, 0, 1)), listOf(sprint)))
    }

    @Test
    fun `queryHypotheses unknown id returns empty set and world version tracks edits`() = stoneContext { ctx ->
        val sets = TungstenNative.queryHypotheses(ctx, intArrayOf(12345), k = 6)
        assertTrue(sets != null && sets.size == 1 && sets[0].controls.isEmpty())
        val v = TungstenNative.worldVersion(ctx)
        TungstenNative.setBlock(ctx, 2, 64, 2, 1)
        assertTrue(TungstenNative.worldChangedSince(ctx, v, 0, 60, 0, 4, 70, 4))
        assertTrue(!TungstenNative.worldChangedSince(ctx, TungstenNative.worldVersion(ctx), 0, 60, 0, 4, 70, 4))
    }

    @Test
    fun `registry marks fine-grained hazard archetypes`() {
        MinecraftBootstrap.ensureInitialized()
        val registry = VoxelArchetypeRegistry()
        fun flags(block: net.minecraft.world.level.block.Block) = registry.propsOf(block.defaultBlockState()).flags
        assertTrue(flags(Blocks.CACTUS) and VoxelFlags.CACTUS != 0)
        assertTrue(flags(Blocks.SWEET_BERRY_BUSH) and VoxelFlags.BERRY_BUSH != 0)
        assertTrue(flags(Blocks.FIRE) and VoxelFlags.FIRE != 0)
        assertTrue(flags(Blocks.STONE_PRESSURE_PLATE) and VoxelFlags.PRESSURE_PLATE != 0)
        assertTrue(flags(Blocks.MAGMA_BLOCK) and VoxelFlags.MAGMA != 0)
        assertTrue(flags(Blocks.WITHER_ROSE) and VoxelFlags.WITHER_ROSE != 0)
        assertEquals(0, flags(Blocks.STONE) and (VoxelFlags.CACTUS or VoxelFlags.MAGMA or VoxelFlags.FIRE))
    }
}
