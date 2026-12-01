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
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import net.ccbluex.liquidbounce.frankenstein.tungsten.BatchResult
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenAbi
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64

/**
 * Writes the two kernel-generated golden fixtures (`src/test/resources/prediction-traces/kernel/`) with an encoder of
 * its own, so the trace loader is checked against a second implementation of the format. Runs only on request:
 * `REGEN_PREDICTION_FIXTURES=1 ./gradlew test --tests '*KernelTraceFixtureGenerator*'`.
 */
@EnabledIfEnvironmentVariable(named = "REGEN_PREDICTION_FIXTURES", matches = "1")
class KernelTraceFixtureGenerator {

    @Test
    fun `write flat sprint and standing jump`() = fixture {
        val ticks = 20
        write("flat-sprint", groundState, List(ticks) { sprint }, ticks)
        write("standing-jump", groundState, List(ticks) { if (it == 0) neutral.copy(jump = true) else neutral }, ticks)
    }

    private fun Fixture.write(name: String, start: PlayerPhysicsSnapshot, controls: List<NativeControlInput>, ticks: Int) {
        val out = direct(start, controls, ticks)
        val lines = ArrayList<String>(ticks + 1)
        lines += header(name).toString()
        for (t in 0 until ticks) lines += tickLine(t, controls[t], start, out).toString()
        val dir = Path.of("src/test/resources/prediction-traces/kernel")
        Files.createDirectories(dir)
        Files.write(dir.resolve("$name.jsonl"), lines)
    }

    private fun header(name: String) = JsonObject().apply {
        addProperty("version", 1)
        addProperty("scenario", name)
        addProperty("correction", "OFF")
        addProperty("minY", -64)
        addProperty("height", 384)
        addProperty("localId", LOCAL_ID)
        add("sections", JsonArray().apply { for (cx in -1..0) for (cz in -1..0) add(floorSection(cx, cz)) })
        addProperty("archetypes", Base64.getEncoder().encodeToString(archetypeTable()))
    }

    /** The stone floor of [fixture] at y = 63: section 7 of a minY = -64 world, local y 15. */
    private fun floorSection(cx: Int, cz: Int) = JsonObject().apply {
        val buf = ByteBuffer.allocate(4096 * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (idx in 0 until 4096) buf.putShort((if (idx shr 8 == 15) STONE else 0).toShort())
        addProperty("cx", cx)
        addProperty("cz", cz)
        addProperty("sec", 7)
        addProperty("ids", Base64.getEncoder().encodeToString(buf.array()))
    }

    /** Air and stone, laid out as [fixture] uploads them (`VoxelPhysicsProps`, 64 bytes each). */
    private fun archetypeTable(): ByteArray {
        val size = TungstenNative.VOXEL_PROPS_BYTES.toInt()
        val buf = ByteBuffer.allocate(size * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(size, 1)
        buf.putFloat(size + 16, 0.6f)
        buf.putFloat(size + 20, 1.0f)
        buf.putFloat(size + 24, 1.0f)
        return buf.array()
    }

    private fun tickLine(t: Int, c: NativeControlInput, start: PlayerPhysicsSnapshot, out: BatchResult) = JsonObject().apply {
        addProperty("epoch", t + 1)
        add("control", JsonObject().apply {
            addProperty("f", c.forward)
            addProperty("s", c.strafe)
            addProperty("jump", c.jump)
            addProperty("sneak", c.sneak)
            addProperty("sprint", c.sprint)
            addProperty("safeWalk", c.forceSafeWalk)
            addProperty("ignoreClip", c.ignoreLedgeClip)
        })
        addProperty("yaw", start.yaw)
        add("post", JsonObject().apply {
            addProperty("x", out.x(0, t).toDouble())
            addProperty("y", out.y(0, t).toDouble())
            addProperty("z", out.z(0, t).toDouble())
            addProperty("vx", out.vx(0, t).toDouble())
            addProperty("vy", out.vy(0, t).toDouble())
            addProperty("vz", out.vz(0, t).toDouble())
            addProperty("onGround", (out.flags(0, t) and TungstenAbi.PSF_ON_GROUND) != 0)
        })
        if (t == 0) add("pre", Gson().toJsonTree(start))
    }
}
