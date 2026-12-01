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
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.WorldScenePacker
import net.ccbluex.liquidbounce.frankenstein.tungsten.isPredictionAvailable
import net.ccbluex.liquidbounce.frankenstein.tungsten.simulateBatch
import net.minecraft.util.Mth
import org.junit.jupiter.api.Assertions.assertTrue
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.nameWithoutExtension
import kotlin.math.sqrt

/** Where the committed traces live: `kernel/` (generated from the kernel), `live/` (recorded in the client). */
internal object TraceFiles {
    /** Skip message while `scripts/record_prediction_traces.py` has not been run: a skip is not a pass. */
    const val LIVE_TRACES_PENDING =
        "LIVE_TRACES_PENDING: no live traces under src/test/resources/prediction-traces/live " +
            "(run scripts/record_prediction_traces.py); this is not a pass"
    const val REMOTE_PREFIX = "remote-"

    val REQUIRED_GOLDEN = setOf(
        "sprint-jump", "knockback", "step-up", "water", "ladder", "jump-boost", "slow-falling",
        "correction-silent", "correction-strict",
    )
    val REQUIRED_REMOTE = setOf(
        "remote-straight-sprint", "remote-stop-and-go", "remote-strafe-reversals", "remote-jump-spam",
        "remote-zig-zag", "remote-random-wasd",
    )

    fun kernel(name: String): PredictionTrace = load(requireNotNull(dir("kernel")) { "no kernel fixtures" }.resolve("$name.jsonl"))

    fun liveGolden(): Map<String, PredictionTrace> = live().filterKeys { !it.startsWith(REMOTE_PREFIX) }

    fun liveRemote(): Map<String, PredictionTrace> = live().filterKeys { it.startsWith(REMOTE_PREFIX) }

    private fun live(): Map<String, PredictionTrace> {
        val dir = dir("live") ?: return emptyMap()
        return Files.list(dir).use { files ->
            files.filter { it.extension == "jsonl" }.sorted().toList().associate { it.nameWithoutExtension to load(it) }
        }
    }

    private fun dir(name: String): Path? =
        TraceFiles::class.java.getResource("/prediction-traces/$name")?.toURI()?.let(Path::of)

    fun load(path: Path): PredictionTrace = PredictionTraceCodec.parse(Files.readAllLines(path))
}

internal class ReplayReport(val ticks: Int, val maxError: Double, val worstTick: Int, val travel: Double)

/** Replays a trace's FINAL_INPUT controls through `tungsten_simulate_batch` in a fresh native context. */
internal object TraceReplay {
    /** Error is measured over windows of this many ticks; each window restarts from the recorded state. */
    const val WINDOW = 20

    /** A fresh context holding exactly the trace's archetypes, header sections and header scene. */
    fun <T> withContext(trace: PredictionTrace, block: (Long) -> T): T {
        assertTrue(TungstenNative.isPredictionAvailable, "prediction-core native ABI must load in JUnit")
        val h = trace.header
        val ctx = TungstenNative.createContext(h.minY, h.height)
        try {
            Arena.ofConfined().use { arena ->
                val bytes = h.archetypeBytes()
                val table = arena.allocate(bytes.size.toLong(), 64L)
                MemorySegment.copy(bytes, 0, table, ValueLayout.JAVA_BYTE, 0L, bytes.size)
                TungstenNative.setArchetypes(ctx, table, bytes.size / TungstenNative.VOXEL_PROPS_BYTES.toInt())
            }
            h.sections.forEach { put(ctx, it) }
            upload(ctx, h.scene ?: TraceScene.NONE)
            return block(ctx)
        } finally {
            TungstenNative.destroyContext(ctx)
        }
    }

    fun put(ctx: Long, s: TraceSection) = TungstenNative.putSection(ctx, s.cx, s.cz, s.sec, s.idArray())

    /** Replaces the context's scene with [scene]'s border, ultrawarm flag and fluid-flow cells (no entities). */
    fun upload(ctx: Long, scene: TraceScene) = Arena.ofConfined().use { arena ->
        val cells = scene.fluids.take(WorldScenePacker.MAX_FLUID_CELLS)
        val size = WorldScenePacker.HEADER_BYTES + cells.size * WorldScenePacker.FLUID_CELL_BYTES
        val buf = arena.allocate(size, 8L)
        WorldScenePacker.writeHeader(
            buf, scene.borderMinX, scene.borderMaxX, scene.borderMinZ, scene.borderMaxZ,
            colliderCount = 0, fluidCellCount = cells.size, projectileCount = 0, explosiveCount = 0,
            trackedPlayerCount = 0, pushEntityCount = 0, ultrawarm = scene.ultrawarm,
        )
        var offset = WorldScenePacker.HEADER_BYTES
        for (c in cells) {
            WorldScenePacker.writeFluidCell(buf, offset, c.x, c.y, c.z, c.flowX, c.flowZ, c.level, c.lava)
            offset += WorldScenePacker.FLUID_CELL_BYTES
        }
        TungstenNative.updateScene(ctx, buf, size.toInt())
    }

    fun replay(trace: PredictionTrace): ReplayReport = withContext(trace) { ctx ->
        val ticks = trace.ticks
        require(ticks.isNotEmpty() && ticks[0].pre != null) { "${trace.header.scenario}: the first tick needs a start" }
        var worst = 0.0
        var worstTick = 0
        var carry: PlayerPhysicsSnapshot? = null
        var i = 0
        while (i < ticks.size) {
            ticks[i].updates.forEach { put(ctx, it) }
            ticks[i].scene?.let { upload(ctx, it) }
            val start = (ticks[i].pre ?: anchored(requireNotNull(carry), ticks[i - 1].post)).copy(yaw = ticks[i].yaw)
            val end = windowEnd(ticks, i)
            val window = ticks.subList(i, end)
            val out = requireNotNull(TungstenNative.simulateBatch(
                ctx, listOf(start),
                listOf(BatchJobSpec(0, 0, window.size, 0, window.size, ignoreEntityId = trace.header.localId)),
                controls(ticks, i, end),
            )) { "native batch failed" }
            window.forEachIndexed { k, t ->
                val dx = out.x(0, k) - t.post.x; val dy = out.y(0, k) - t.post.y; val dz = out.z(0, k) - t.post.z
                val error = sqrt(dx * dx + dy * dy + dz * dz)
                if (error > worst) {
                    worst = error
                    worstTick = i + k
                }
            }
            carry = out.lastStates[0]
            i = end
        }
        val first = ticks[0].pre!!
        val last = ticks.last().post
        ReplayReport(ticks.size, worst, worstTick, Mth.length(last.x - first.x, last.z - first.z))
    }

    /** A window ends after [WINDOW] ticks, or before a tick that restarts (recorded start) or changes the world. */
    private fun windowEnd(ticks: List<TraceTick>, from: Int): Int {
        var end = from + 1
        while (end < ticks.size && end - from < WINDOW && continues(ticks[end])) end++
        return end
    }

    private fun continues(t: TraceTick) = t.pre == null && t.updates.isEmpty() && t.scene == null

    /** The movement yaw is applied at the start of each tick: the delta to the previous tick's yaw. */
    private fun controls(ticks: List<TraceTick>, from: Int, to: Int) = (from until to).map { k ->
        ticks[k].control.toNative(if (k == from) 0f else Mth.wrapDegrees(ticks[k].yaw - ticks[k - 1].yaw))
    }

    /** Continues the kernel's own state from the recorded POST_MOVE position, velocity and ground flag. */
    private fun anchored(carry: PlayerPhysicsSnapshot, post: TracePost) = carry.copy(
        x = post.x.toFloat(), y = post.y.toFloat(), z = post.z.toFloat(),
        vx = post.vx.toFloat(), vy = post.vy.toFloat(), vz = post.vz.toFloat(), onGround = post.onGround,
    )
}
