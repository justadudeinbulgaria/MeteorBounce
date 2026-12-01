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

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.InstanceCreator
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** FINAL_INPUT control of one traced tick; `s` is the native strafe sign (-1 left, +1 right). */
internal data class TraceControl(
    val f: Int,
    val s: Int,
    val jump: Boolean,
    val sneak: Boolean,
    val sprint: Boolean,
    val safeWalk: Boolean = false,
    val ignoreClip: Boolean = false,
) {
    fun toNative(yawDelta: Float = 0f) = NativeControlInput(
        f, s, jump, sneak, sprint, paddleLeft = false, paddleRight = false, boost = false,
        yawDelta = yawDelta, pitchDelta = 0f, forceSafeWalk = safeWalk, ignoreLedgeClip = ignoreClip,
    )

    companion object {
        fun of(c: NativeControlInput) =
            TraceControl(c.forward, c.strafe, c.jump, c.sneak, c.sprint, c.forceSafeWalk, c.ignoreLedgeClip)
    }
}

/** The local player's state after the tick's move (POST_MOVE). */
internal data class TracePost(
    val x: Double, val y: Double, val z: Double,
    val vx: Double, val vy: Double, val vz: Double,
    val onGround: Boolean,
)

/** One mirrored 16³ section: archetype ids (idx = ly * 256 + lz * 16 + lx) as little-endian u16, base64. */
internal data class TraceSection(val cx: Int, val cz: Int, val sec: Int, val ids: String) {
    fun idArray(): ShortArray {
        val buf = ByteBuffer.wrap(Base64.getDecoder().decode(ids)).order(ByteOrder.LITTLE_ENDIAN)
        return ShortArray(SECTION_VOXELS) { buf.getShort() }
    }

    companion object {
        const val SECTION_VOXELS = 4096

        fun of(cx: Int, cz: Int, sec: Int, ids: ShortArray): TraceSection {
            val buf = ByteBuffer.allocate(SECTION_VOXELS * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (id in ids) buf.putShort(id)
            return TraceSection(cx, cz, sec, Base64.getEncoder().encodeToString(buf.array()))
        }
    }
}

/** One `SceneFluidFlowCell` as [net.ccbluex.liquidbounce.frankenstein.tungsten.WorldScenePacker] uploads it. */
internal data class TraceFluidCell(
    val x: Int, val y: Int, val z: Int,
    /** `FluidState.getFlow` x / z, normalized and scaled by 100 (native reads `raw * 0.01`). */
    val flowX: Int, val flowZ: Int,
    val level: Int,
    val lava: Boolean,
)

/**
 * The scene scalars and fluid currents the live engine uploads with `tungsten_update_scene`: horizontal fluid flow
 * comes only from these cells (the archetype table carries flow 0). Entities (colliders, pushers, projectiles,
 * players) are not traced.
 */
internal data class TraceScene(
    val borderMinX: Double, val borderMaxX: Double, val borderMinZ: Double, val borderMaxZ: Double,
    val ultrawarm: Boolean,
    val fluids: List<TraceFluidCell>,
) {
    fun toJson(): JsonObject = JsonObject().apply {
        add("border", JsonArray().apply { listOf(borderMinX, borderMaxX, borderMinZ, borderMaxZ).forEach(::add) })
        addProperty("ultrawarm", ultrawarm)
        add("fluids", JsonArray().apply {
            for (c in fluids) listOf(c.x, c.y, c.z, c.flowX, c.flowZ, c.level, if (c.lava) 1 else 0).forEach(::add)
        })
    }

    companion object {
        private const val BORDER = 30_000_000.0
        private const val CELL_INTS = 7

        /** What a trace without a recorded scene replays with: the vanilla border, no currents. */
        val NONE = TraceScene(-BORDER, BORDER, -BORDER, BORDER, ultrawarm = false, fluids = emptyList())

        /** `{border:[minX,maxX,minZ,maxZ], ultrawarm, fluids:[x,y,z,flowX,flowZ,level,lava, ...]}`. */
        fun of(o: JsonObject): TraceScene {
            val b = o.getAsJsonArray("border").map { it.asDouble }
            val f = o.getAsJsonArray("fluids").map { it.asInt }
            require(f.size % CELL_INTS == 0) { "fluids must hold $CELL_INTS ints per cell" }
            val cells = f.chunked(CELL_INTS) { TraceFluidCell(it[0], it[1], it[2], it[3], it[4], it[5], it[6] != 0) }
            return TraceScene(b[0], b[1], b[2], b[3], o.get("ultrawarm").asBoolean, cells)
        }
    }
}

/**
 * One traced tick. [pre] is the full start state the service would use (the epoch-bump snapshot); it is recorded on
 * the first tick and whenever the world moved the player between ticks (knockback, teleports), so a replay restarts
 * from it. [updates] are sections re-sent before this tick because blocks changed; [scene] is the scene from this tick
 * on when it differs from the previous tick's.
 */
internal data class TraceTick(
    val epoch: Long,
    val control: TraceControl,
    val yaw: Float,
    val post: TracePost,
    val pre: PlayerPhysicsSnapshot? = null,
    val updates: List<TraceSection> = emptyList(),
    val scene: TraceScene? = null,
)

internal data class TraceHeader(
    val scenario: String,
    val correction: String,
    val minY: Int,
    val height: Int,
    val localId: Int,
    val sections: List<TraceSection>,
    /** The `VoxelPhysicsProps` table as uploaded to native (64 bytes per archetype), base64. */
    val archetypes: String,
    /** The scene at the first tick; null in traces recorded before scenes were traced (replayed as [TraceScene.NONE]). */
    val scene: TraceScene? = null,
) {
    fun archetypeBytes(): ByteArray = Base64.getDecoder().decode(archetypes)
}

internal data class PredictionTrace(val header: TraceHeader, val ticks: List<TraceTick>)

/**
 * JSON-lines trace format (spec §9.2): a header line `{version:1, scenario, correction, minY, height, localId,
 * sections, archetypes, scene?}`, then one line per tick `{epoch, control, yaw, post, pre?}`; a line
 * `{epoch, sections?, scene?}` without `control` re-sends sections that changed and / or replaces the scene, and applies
 * before the next tick line.
 */
internal object PredictionTraceCodec {
    const val VERSION = 1

    /** Missing snapshot fields keep their Kotlin defaults. */
    private val gson: Gson = GsonBuilder()
        .registerTypeAdapter(PlayerPhysicsSnapshot::class.java, InstanceCreator { PlayerPhysicsSnapshot(0f, 0f, 0f) })
        .create()

    fun headerLine(h: TraceHeader): String = JsonObject().apply {
        addProperty("version", VERSION)
        addProperty("scenario", h.scenario)
        addProperty("correction", h.correction)
        addProperty("minY", h.minY)
        addProperty("height", h.height)
        addProperty("localId", h.localId)
        add("sections", sectionsJson(h.sections))
        addProperty("archetypes", h.archetypes)
        h.scene?.let { add("scene", it.toJson()) }
    }.toString()

    fun tickLine(t: TraceTick): String = JsonObject().apply {
        addProperty("epoch", t.epoch)
        add("control", gson.toJsonTree(t.control))
        addProperty("yaw", t.yaw)
        add("post", gson.toJsonTree(t.post))
        t.pre?.let { add("pre", gson.toJsonTree(it)) }
    }.toString()

    fun updateLine(epoch: Long, sections: List<TraceSection>, scene: TraceScene? = null): String = JsonObject().apply {
        addProperty("epoch", epoch)
        add("sections", sectionsJson(sections))
        scene?.let { add("scene", it.toJson()) }
    }.toString()

    private fun sectionsJson(sections: List<TraceSection>) = JsonArray().apply { sections.forEach { add(gson.toJsonTree(it)) } }

    fun parse(lines: List<String>): PredictionTrace {
        val content = lines.filter { it.isNotBlank() }
        require(content.isNotEmpty()) { "empty trace" }
        val head = JsonParser.parseString(content[0]).asJsonObject
        val version = head.get("version")?.asInt
        require(version == VERSION) { "unsupported trace version $version" }
        val header = TraceHeader(
            head.get("scenario").asString, head.get("correction")?.asString ?: "OFF",
            head.get("minY").asInt, head.get("height").asInt, head.get("localId")?.asInt ?: 0,
            sectionsOf(head), head.get("archetypes").asString, sceneOf(head),
        )
        val ticks = ArrayList<TraceTick>(content.size)
        var pending = emptyList<TraceSection>()
        var pendingScene: TraceScene? = null
        for (line in content.drop(1)) {
            val o = JsonParser.parseString(line).asJsonObject
            if (!o.has("control")) {
                pending = pending + sectionsOf(o)
                pendingScene = sceneOf(o) ?: pendingScene
                continue
            }
            ticks += TraceTick(
                o.get("epoch").asLong, gson.fromJson(o.get("control"), TraceControl::class.java),
                o.get("yaw").asFloat, gson.fromJson(o.get("post"), TracePost::class.java),
                o.get("pre")?.let { gson.fromJson(it, PlayerPhysicsSnapshot::class.java) }, pending, pendingScene,
            )
            pending = emptyList()
            pendingScene = null
        }
        return PredictionTrace(header, ticks)
    }

    private fun sceneOf(o: JsonObject): TraceScene? = o.getAsJsonObject("scene")?.let(TraceScene::of)

    private fun sectionsOf(o: JsonObject): List<TraceSection> =
        o.getAsJsonArray("sections")?.map { gson.fromJson(it, TraceSection::class.java) } ?: emptyList()
}
