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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import net.ccbluex.liquidbounce.frankenstein.tungsten.BatchJobSpec
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenAbi
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.VoxelFlags
import net.ccbluex.liquidbounce.frankenstein.tungsten.WorldScenePacker
import net.ccbluex.liquidbounce.frankenstein.tungsten.simulateBatch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * Horizontal fluid flow reaches the kernel only through the scene's fluid-flow cells, so a trace carries the scene and
 * the replay uploads it: a kernel-generated drift through a current (which reverses mid-trace) must replay within 1e-3.
 */
class GoldenTraceSceneTest {

    @Test
    fun `a trace's scene round-trips through the codec`() {
        val trace = currentTrace()
        val lines = listOf(PredictionTraceCodec.headerLine(trace.header)) + trace.ticks.flatMap { t ->
            listOfNotNull(t.scene?.let { PredictionTraceCodec.updateLine(t.epoch, emptyList(), it) }, PredictionTraceCodec.tickLine(t))
        }
        val parsed = PredictionTraceCodec.parse(lines)
        assertEquals(trace.header.scene, parsed.header.scene)
        assertEquals(trace.ticks.map { it.scene }, parsed.ticks.map { it.scene })
    }

    @Test
    fun `a drift through a recorded current replays within 1e-3`() {
        val trace = currentTrace()
        val still = TraceReplay.replay(trace.copy(header = trace.header.copy(scene = null), ticks = trace.ticks.map { it.copy(scene = null) }))
        assertTrue(still.maxError > DRIFT, "the current must matter (replay without it is off by ${still.maxError})")
        val report = TraceReplay.replay(trace)
        assertTrue(report.maxError < MAX_ERROR, "max error ${report.maxError} at tick ${report.worstTick}")
    }

    /** A player standing in a 2-deep pool, pushed by a +x current that turns to -z at [TURN]. */
    private fun currentTrace(): PredictionTrace {
        val header = TraceHeader(
            "current", "OFF", -64, 384, LOCAL_ID, sections(), Base64.getEncoder().encodeToString(archetypes()), scene(100, 0),
        )
        val start = groundState.copy(vy = 0f)
        val turned = scene(0, -100)
        val posts = TraceReplay.withContext(PredictionTrace(header, emptyList())) { ctx ->
            upload(ctx, header.scene!!)
            val first = simulate(ctx, start, TURN)
            upload(ctx, turned)
            val second = simulate(ctx, first.last().second, TICKS - TURN)
            (first + second).map { it.first }
        }
        val ticks = posts.mapIndexed { i, post ->
            TraceTick(
                i + 1L, TraceControl.of(neutral), start.yaw, post,
                pre = start.takeIf { i == 0 }, scene = turned.takeIf { i == TURN },
            )
        }
        return PredictionTrace(header, ticks)
    }

    private fun simulate(ctx: Long, start: PlayerPhysicsSnapshot, ticks: Int): List<Pair<TracePost, PlayerPhysicsSnapshot>> {
        val out = requireNotNull(TungstenNative.simulateBatch(
            ctx, listOf(start), listOf(BatchJobSpec(0, 0, ticks, 0, ticks, ignoreEntityId = LOCAL_ID)), List(ticks) { neutral },
        ))
        return (0 until ticks).map { t ->
            val post = TracePost(
                out.x(0, t).toDouble(), out.y(0, t).toDouble(), out.z(0, t).toDouble(),
                out.vx(0, t).toDouble(), out.vy(0, t).toDouble(), out.vz(0, t).toDouble(),
                (out.flags(0, t) and TungstenAbi.PSF_ON_GROUND) != 0,
            )
            post to out.lastStates[0]
        }
    }

    private fun scene(fx: Int, fz: Int) = TraceScene.NONE.copy(
        fluids = (-POOL..POOL).flatMap { x -> (-POOL..POOL).flatMap { z -> listOf(64, 65).map { y -> TraceFluidCell(x, y, z, fx, fz, 8, false) } } },
    )

    /** Written with [WorldScenePacker] directly, independent of the replay's upload. */
    private fun upload(ctx: Long, scene: TraceScene) = Arena.ofConfined().use { arena ->
        val size = WorldScenePacker.HEADER_BYTES + scene.fluids.size * WorldScenePacker.FLUID_CELL_BYTES
        val buf = arena.allocate(size, 8L)
        buf.fill(0)
        WorldScenePacker.writeHeader(
            buf, scene.borderMinX, scene.borderMaxX, scene.borderMinZ, scene.borderMaxZ,
            colliderCount = 0, fluidCellCount = scene.fluids.size, projectileCount = 0, explosiveCount = 0,
            trackedPlayerCount = 0, pushEntityCount = 0, ultrawarm = scene.ultrawarm,
        )
        scene.fluids.forEachIndexed { i, c ->
            WorldScenePacker.writeFluidCell(
                buf, WorldScenePacker.HEADER_BYTES + i * WorldScenePacker.FLUID_CELL_BYTES, c.x, c.y, c.z, c.flowX, c.flowZ, c.level, c.lava,
            )
        }
        TungstenNative.updateScene(ctx, buf, size.toInt())
    }

    /** Stone at y = 63 (section 7, local y 15) under water at y = 64..65 (section 8, local y 0..1). */
    private fun sections(): List<TraceSection> = (-1..0).flatMap { cx ->
        (-1..0).flatMap { cz ->
            listOf(
                TraceSection.of(cx, cz, 7, ShortArray(TraceSection.SECTION_VOXELS) { if (it shr 8 == 15) STONE.toShort() else 0 }),
                TraceSection.of(cx, cz, 8, ShortArray(TraceSection.SECTION_VOXELS) { if (it shr 8 <= 1) WATER.toShort() else 0 }),
            )
        }
    }

    /** Air, stone, water source (as [fixture] lays them out). */
    private fun archetypes(): ByteArray {
        val size = TungstenNative.VOXEL_PROPS_BYTES.toInt()
        val buf = ByteBuffer.allocate(size * 3).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(size, 1)
        buf.putFloat(size + 16, 0.6f)
        buf.putFloat(size + 20, 1.0f)
        buf.putFloat(size + 24, 1.0f)
        buf.put(size * 2 + 2, 8)
        buf.putInt(size * 2 + 12, VoxelFlags.WATER)
        return buf.array()
    }

    private companion object {
        const val TICKS = 30
        const val TURN = 12
        /** 7 x 7 x 2 cells: native keeps at most 256 (`MAX_SCENE_FLUID_CELLS`). */
        const val POOL = 3
        const val MAX_ERROR = 1e-3
        const val DRIFT = 0.01
    }
}
