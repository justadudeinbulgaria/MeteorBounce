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

import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync
import net.ccbluex.liquidbounce.frankenstein.tungsten.WorldScenePacker
import net.ccbluex.liquidbounce.utils.world.waterEvaporates
import net.minecraft.util.Mth
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.phys.Vec3
import java.util.Base64
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor

/** One step of a scripted input (spec §9.2), held for [ticks] ticks. */
internal data class TraceScriptStep(
    val ticks: Int = 1,
    val forward: Boolean = false,
    val back: Boolean = false,
    val left: Boolean = false,
    val right: Boolean = false,
    val jump: Boolean = false,
    val sneak: Boolean = false,
    val sprint: Boolean = false,
)

/** Scripted steps consumed one tick at a time. Game thread only. */
internal class TraceScript {
    private val steps = ArrayDeque<TraceScriptStep>()
    private var left = 0

    /** The step for the tick being dispatched; null when the script ran out. */
    var current: TraceScriptStep? = null
        private set

    val remainingTicks: Int get() = left + steps.sumOf { it.ticks.coerceIn(0, MAX_STEP_TICKS) }

    fun replace(next: List<TraceScriptStep>) {
        steps.clear()
        next.filter { it.ticks > 0 }.forEach(steps::addLast)
        left = 0
        current = null
    }

    /** Advances to this tick's step (once per MovementInputEvent). */
    fun advance(): TraceScriptStep? {
        if (left == 0) {
            current = steps.removeFirstOrNull()
            left = current?.ticks?.coerceIn(0, MAX_STEP_TICKS) ?: 0
        }
        if (left > 0) left--
        return current
    }

    companion object {
        const val MAX_STEP_TICKS = 20 * 60 * 10
    }
}

/** Mirrored sections around the player, packed with the same archetype ids [TungstenWorldSync] uploads. */
internal object TraceSectionPacker {
    const val RADIUS_CHUNKS = 2

    /** Every mirrored, non-air section within [RADIUS_CHUNKS] chunks of ([cx], [cz]). */
    fun around(level: ClientLevel, cx: Int, cz: Int): List<TraceSection> {
        val out = ArrayList<TraceSection>()
        for (x in cx - RADIUS_CHUNKS..cx + RADIUS_CHUNKS) for (z in cz - RADIUS_CHUNKS..cz + RADIUS_CHUNKS) {
            if (!TungstenWorldSync.isChunkMirrored(x, z)) continue
            val count = level.chunkSource.getChunk(x, z, false)?.sections?.size ?: continue
            for (sec in 0 until count) section(level, x, z, sec, keepAir = false)?.let(out::add)
        }
        return out
    }

    /** One section; null when its chunk is not loaded, or when it is all air and [keepAir] is false. */
    fun section(level: ClientLevel, cx: Int, cz: Int, sec: Int, keepAir: Boolean): TraceSection? {
        val section = level.chunkSource.getChunk(cx, cz, false)?.sections?.getOrNull(sec) ?: return null
        if (section.hasOnlyAir() && !keepAir) return null
        val registry = TungstenWorldSync.archetypes
        registry.ensureAllRegistered()
        val ids = ShortArray(TraceSection.SECTION_VOXELS)
        if (!section.hasOnlyAir()) {
            for (idx in ids.indices) {
                ids[idx] = registry.registeredArchetypeIdOf(section.getBlockState(idx and 15, idx shr 8, (idx shr 4) and 15))
                    .toShort()
            }
        }
        return TraceSection.of(cx, cz, sec, ids)
    }

    fun archetypes(): String = Base64.getEncoder().encodeToString(TungstenWorldSync.archetypes.tableBytes())

    /** The scene [WorldScenePacker] would upload for a player at [pos]: border, ultrawarm, fluid currents. */
    fun scene(level: ClientLevel, pos: Vec3): TraceScene {
        val fluids = ArrayList<TraceFluidCell>()
        WorldScenePacker.scanFluidFlow(level, Mth.floor(pos.x), Mth.floor(pos.y), Mth.floor(pos.z)) { c ->
            fluids += TraceFluidCell(c.x, c.y, c.z, c.flowX, c.flowZ, c.level, c.lava)
        }
        val border = level.worldBorder
        return TraceScene(
            floor(border.minX), ceil(border.maxX), floor(border.minZ), ceil(border.maxZ), level.waterEvaporates, fluids,
        )
    }
}

/** The lines of one recording, buffered until it stops. Game thread only. */
internal class TraceSession(
    val name: String,
    header: TraceHeader,
    private val level: ClientLevel,
    private val centerX: Int,
    private val centerZ: Int,
) {
    val lines = ArrayList<String>().apply { add(PredictionTraceCodec.headerLine(header)) }
    var ticks = 0
        private set
    var truncated = false
        private set
    private var lastPost: TracePost? = null
    private var lastScene: TraceScene? = header.scene
    private val dirty = LinkedHashSet<Triple<Int, Int, Int>>()

    /** A block changed: its section is re-sent before the next tick when it lies within the header radius. */
    fun markDirty(x: Int, y: Int, z: Int) {
        val cx = x shr 4
        val cz = z shr 4
        if (abs(cx - centerX) > TraceSectionPacker.RADIUS_CHUNKS || abs(cz - centerZ) > TraceSectionPacker.RADIUS_CHUNKS) {
            return
        }
        val sec = (y - level.minY) shr 4
        if (sec >= 0) dirty += Triple(cx, cz, sec)
    }

    /**
     * [pre] / [prePos]: the epoch-bump start; it is kept when the world moved the player since the last post. The
     * scene around [prePos] is re-sent with the section updates whenever it differs from the last one.
     */
    fun record(epoch: Long, control: TraceControl, yaw: Float, pre: PlayerPhysicsSnapshot, prePos: Vec3, post: TracePost) {
        if (ticks >= MAX_TICKS) {
            truncated = true
            return
        }
        val sections = dirty.mapNotNull { (cx, cz, sec) -> TraceSectionPacker.section(level, cx, cz, sec, keepAir = true) }
        dirty.clear()
        val scene = TraceSectionPacker.scene(level, prePos).takeIf { it != lastScene }
        if (sections.isNotEmpty() || scene != null) lines += PredictionTraceCodec.updateLine(epoch, sections, scene)
        if (scene != null) lastScene = scene
        val keepPre = lastPost?.let { moved(it, prePos, pre) } ?: true
        lines += PredictionTraceCodec.tickLine(TraceTick(epoch, control, yaw, post, pre.takeIf { keepPre }))
        lastPost = post
        ticks++
    }

    private fun moved(last: TracePost, prePos: Vec3, pre: PlayerPhysicsSnapshot): Boolean =
        abs(last.x - prePos.x) > EPS || abs(last.y - prePos.y) > EPS || abs(last.z - prePos.z) > EPS ||
            abs(last.vx - pre.vx) > VEL_EPS || abs(last.vy - pre.vy) > VEL_EPS || abs(last.vz - pre.vz) > VEL_EPS

    companion object {
        const val MAX_TICKS = 20 * 60 * 10
        private const val EPS = 1e-7
        /** The snapshot velocity is float: compare at float resolution. */
        private const val VEL_EPS = 1e-6
    }
}
