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

import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.WorldScenePacker
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.ccbluex.liquidbounce.utils.movement.getDegreesRelativeToView
import net.ccbluex.liquidbounce.utils.movement.getDirectionalInputForDegrees
import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import java.lang.foreign.Arena
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/** A remote player as another client sees it: positions, ground flag and yaw per tick, nothing else. */
internal class RemoteTrack(val name: String, val positions: List<Vec3>, val onGround: List<Boolean>, val yaws: List<Float>) {
    val size: Int get() = positions.size

    companion object {
        fun of(trace: PredictionTrace) = RemoteTrack(
            trace.header.scenario,
            trace.ticks.map { Vec3(it.post.x, it.post.y, it.post.z) },
            trace.ticks.map { it.post.onGround },
            trace.ticks.map { it.yaw },
        )
    }
}

/** `SimulatedPlayer.SimulatedPlayerInput.guessInput` on an observed delta (it needs a live `Player` otherwise). */
internal object RemoteGuess {
    /** `SimulatedPlayerInput.MAX_WALKING_SPEED`. */
    private const val MAX_WALKING_SPEED = 0.121
    private const val MOVING_SPEED = 0.05

    fun control(delta: Vec3, yaw: Float, onGround: Boolean): NativeControlInput {
        val h2 = delta.horizontalDistanceSqr()
        val dir = if (h2 > MOVING_SPEED * MOVING_SPEED) {
            getDirectionalInputForDegrees(DirectionalInput.NONE, Mth.wrapDegrees(getDegreesRelativeToView(delta, yaw)))
        } else {
            DirectionalInput.NONE
        }
        return neutral.copy(
            forward = (if (dir.forwards) 1 else 0) - (if (dir.backwards) 1 else 0),
            strafe = (if (dir.right) 1 else 0) - (if (dir.left) 1 else 0),
            jump = !onGround,
            sprint = h2 >= MAX_WALKING_SPEED * MAX_WALKING_SPEED,
        )
    }

    /** `WorldScenePacker.observedSnapshot` of a remote player: the velocity is the raw position delta. */
    fun observed(track: RemoteTrack, t: Int, guess: NativeControlInput): PlayerPhysicsSnapshot {
        val p = track.positions[t]
        val d = p.subtract(track.positions[t - 1])
        return PlayerPhysicsSnapshot(
            x = p.x.toFloat(), y = p.y.toFloat(), z = p.z.toFloat(),
            vx = d.x.toFloat(), vy = d.y.toFloat(), vz = d.z.toFloat(),
            yaw = track.yaws[t], onGround = track.onGround[t], sprinting = guess.sprint,
        )
    }
}

/** Per method and horizon: summed error and sample count. */
internal class AccuracyTable {
    private val sums = HashMap<Pair<String, Int>, Double>()
    private val counts = HashMap<Pair<String, Int>, Int>()

    fun add(method: String, horizon: Int, error: Double) {
        val key = method to horizon
        sums[key] = (sums[key] ?: 0.0) + error
        counts[key] = (counts[key] ?: 0) + 1
    }

    fun mean(method: String, horizon: Int): Double {
        val n = counts[method to horizon] ?: return Double.NaN
        return sums.getValue(method to horizon) / n
    }

    fun samples(method: String, horizon: Int): Int = counts[method to horizon] ?: 0

    fun merge(other: AccuracyTable) {
        for ((k, v) in other.sums) sums[k] = (sums[k] ?: 0.0) + v
        for ((k, v) in other.counts) counts[k] = (counts[k] ?: 0) + v
    }

    fun render(title: String): String = buildString {
        append("| $title | ").append(HORIZONS.joinToString(" | ") { "t = $it" }).append(" |\n")
        append("|---|").append(HORIZONS.joinToString("") { "---|" }).append('\n')
        for (m in METHODS) {
            append("| $m | ").append(HORIZONS.joinToString(" | ") { "%.4f".format(mean(m, it)) }).append(" |\n")
        }
    }

    companion object {
        const val KEEP = "KEEP (entity())"
        const val ENSEMBLE = "ensemble (weighted mean)"
        const val GUESS_JVM = "guessInput-JVM"
        val METHODS = listOf(KEEP, ENSEMBLE, GUESS_JVM)
        val HORIZONS = listOf(1, 5, 10, 20)
    }
}

/**
 * Spec §9.1 remote accuracy: each tick the track's position goes into the native scene as a tracked player (so the
 * hypotheses see its history) and, past a warm-up, KEEP (`entity()`), the ensemble and the guessInput baseline predict
 * 20 ticks that are scored against the track's later positions.
 */
internal class RemoteAccuracy(private val f: Fixture, private val slipperinessBelow: (Vec3) -> Float) {

    fun evaluate(track: RemoteTrack): AccuracyTable {
        val table = AccuracyTable()
        val horizon = AccuracyTable.HORIZONS.max()
        Arena.ofConfined().use { arena ->
            val size = WorldScenePacker.HEADER_BYTES + WorldScenePacker.TRACKED_PLAYER_BYTES
            val buf = arena.allocate(size, 8L)
            for (t in 1 until track.size) {
                val guess = RemoteGuess.control(track.positions[t].subtract(track.positions[t - 1]), track.yaws[t], track.onGround[t])
                val seen = RemoteGuess.observed(track, t, guess)
                upload(buf, size.toInt(), seen, guess)
                if (t >= WARM_UP && t + horizon < track.size) sample(track, t, seen, guess, table)
            }
        }
        return table
    }

    private fun upload(buf: java.lang.foreign.MemorySegment, size: Int, seen: PlayerPhysicsSnapshot, guess: NativeControlInput) {
        buf.fill(0)
        WorldScenePacker.writeHeader(
            buf, borderMinX = -BORDER, borderMaxX = BORDER, borderMinZ = -BORDER, borderMaxZ = BORDER,
            colliderCount = 0, fluidCellCount = 0, projectileCount = 0, explosiveCount = 0,
            trackedPlayerCount = 1, pushEntityCount = 0, ultrawarm = false,
        )
        WorldScenePacker.writeTrackedPlayer(buf, WorldScenePacker.HEADER_BYTES, REMOTE_ID, seen, guess)
        TungstenNative.updateScene(f.ctx, buf, size)
    }

    private fun sample(track: RemoteTrack, t: Int, seen: PlayerPhysicsSnapshot, guess: NativeControlInput, table: AccuracyTable) {
        val horizon = AccuracyTable.HORIZONS.max()
        f.epochs.bumpTick(t.toLong())
        val pos = track.positions[t]
        f.world.addPlayer(REMOTE_ID, seen.withStoredVelocity(slipperinessBelow(pos)), guess)
        val keep = f.engine.entity(REMOTE_ID, horizon)
        val ensemble = f.engine.ensemble(REMOTE_ID, horizon, ENSEMBLE_K)
        val jvm = f.direct(seen, listOf(guess), horizon, ignoreId = REMOTE_ID)
        for (h in AccuracyTable.HORIZONS) {
            val actual = track.positions[t + h]
            table.add(AccuracyTable.KEEP, h, keep.pos(h).distanceTo(actual))
            table.add(AccuracyTable.ENSEMBLE, h, ensembleError(ensemble.trajectories.map { it.pos(h) }, ensemble.weights, actual))
            val dx = jvm.x(0, h - 1) - actual.x; val dy = jvm.y(0, h - 1) - actual.y; val dz = jvm.z(0, h - 1) - actual.z
            table.add(AccuracyTable.GUESS_JVM, h, sqrt(dx * dx + dy * dy + dz * dz))
        }
    }

    companion object {
        const val REMOTE_ID = 7
        /** Ticks of history before the first sample (the hypotheses replay their last few observed ticks). */
        const val WARM_UP = 6
        const val ENSEMBLE_K = 6
        private const val BORDER = 30_000_000.0

        /**
         * Error of the ensemble's weighted-mean prediction (`|sum w_i p_i / sum w_i - actual|`), a point error like KEEP's.
         * Not the weighted mean of the members' errors, which by Jensen's inequality is never smaller and would bias R2.
         */
        fun ensembleError(positions: List<Vec3>, weights: FloatArray, actual: Vec3): Double {
            var x = 0.0; var y = 0.0; var z = 0.0; var wSum = 0.0
            positions.forEachIndexed { i, p -> val w = weights[i].toDouble(); x += p.x * w; y += p.y * w; z += p.z * w; wSum += w }
            return Vec3(x / wSum, y / wSum, z / wSum).distanceTo(actual)
        }

        /** The slipperiness of the archetype under [pos] in [trace]'s header sections (0.6 when unknown). */
        fun slipperinessOf(trace: PredictionTrace): (Vec3) -> Float {
            val table = ByteBuffer.wrap(trace.header.archetypeBytes()).order(ByteOrder.LITTLE_ENDIAN)
            val sections = trace.header.sections.associateBy({ Triple(it.cx, it.cz, it.sec) }) { it.idArray() }
            val stride = TungstenNative.VOXEL_PROPS_BYTES.toInt()
            return { pos ->
                val x = Mth.floor(pos.x); val y = Mth.floor(pos.y - PROBE_DEPTH); val z = Mth.floor(pos.z)
                val ids = sections[Triple(x shr 4, z shr 4, (y - trace.header.minY) shr 4)]
                val id = ids?.get(((y and 15) shl 8) or ((z and 15) shl 4) or (x and 15))?.toInt()?.and(0xFFFF) ?: 0
                val slip = if ((id + 1) * stride <= table.capacity()) table.getFloat(id * stride + SLIP_OFFSET) else 0f
                if (slip > 0f) slip else DEFAULT_SLIP
            }
        }

        private const val PROBE_DEPTH = 0.500001
        private const val SLIP_OFFSET = 16
        private const val DEFAULT_SLIP = 0.6f
    }
}
