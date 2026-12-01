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
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.WorldScenePacker
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import java.lang.foreign.Arena
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * Spec §8: the synthetic worst tick (local 2 x 40, 32 remote x 40, 2 ensembles x 6 x 30, 16 candidates x 10,
 * landing x 60) end to end through the prediction engine with the native library loaded, p99 <= 1.5 ms.
 *
 * The timing assertion only runs when the benchmark is selected explicitly (`--tests '*PredictionBenchmarkTest*'`
 * or `-Pbenchmark`; build.gradle.kts then sets `liquidbounce.benchmark`). In the normal suite it runs a short
 * smoke pass that checks every query is answered natively, so a loaded CI machine cannot make `test` flaky.
 */
@Tag("benchmark")
class PredictionBenchmarkTest {

    @Test
    fun `worst tick through the service`() = fixture {
        val selected = System.getProperty(SELECTED_PROPERTY).toBoolean()
        val remotes = IntArray(REMOTES) { FIRST_REMOTE + it }
        remotes.forEachIndexed { i, id -> world.addPlayer(id, remoteState(i, HISTORY_TICKS - 1)) }
        uploadScene(remotes)
        budgetMicros = Int.MAX_VALUE

        val warmup = if (selected) WARMUP else 5
        val runs = if (selected) RUNS else 10
        var gameTime = 0L
        repeat(warmup) { worstTick(remotes, ++gameTime) }
        val micros = DoubleArray(runs) {
            val start = System.nanoTime()
            worstTick(remotes, ++gameTime)
            (System.nanoTime() - start) / NANOS_PER_MICRO
        }
        micros.sort()
        val p50 = percentile(micros, 0.50)
        val p99 = percentile(micros, 0.99)
        println("PredictionBenchmark: worst tick over $runs runs p50 %.1f us, p99 %.1f us, max %.1f us"
            .format(p50, p99, micros.last()))
        if (selected) assertTrue(p99 <= P99_BUDGET_MICROS, "worst tick p99 $p99 us > $P99_BUDGET_MICROS us")
    }

    /** One tick: a fresh epoch, then every query kind of the spec §8 worst tick. */
    private fun Fixture.worstTick(remotes: IntArray, gameTime: Long) {
        epochs.bumpTick(gameTime)
        engine.publishPositions()
        val inInput = engine.local(PredictionPhase.IN_INPUT, HORIZON)
        val final = engine.local(PredictionPhase.FINAL_INPUT, HORIZON)
        val all = engine.entities(remotes, HORIZON)
        val e1 = engine.ensemble(remotes[0], ENSEMBLE_HORIZON, 6)
        val e2 = engine.ensemble(remotes[1], ENSEMBLE_HORIZON, 6)
        val summaries = engine.candidates(StartRef.Local(PredictionPhase.PRE_TICK), PLANS, CANDIDATE_HORIZON)
        val landing = engine.landing(StartRef.Snapshot(FALL, 0), ControlPlan.Constant(neutral), LANDING_TICKS)
        assertEquals(TrajectorySource.NATIVE, inInput.source)
        assertEquals(TrajectorySource.NATIVE, final.source)
        assertTrue(all.all { it.source == TrajectorySource.NATIVE })
        assertTrue(e1.trajectories.size > 1 && e2.trajectories.size > 1, "tracked players must have hypotheses")
        assertEquals(PLANS.size, summaries.size)
        assertEquals(LandingKind.SOLID, landing.kind)
    }

    private fun Fixture.uploadScene(remotes: IntArray) = Arena.ofConfined().use { arena ->
        val size = WorldScenePacker.HEADER_BYTES + WorldScenePacker.TRACKED_PLAYER_BYTES * remotes.size
        val buf = arena.allocate(size, 8L)
        for (t in 0 until HISTORY_TICKS) {
            buf.fill(0)
            WorldScenePacker.writeHeader(
                buf, borderMinX = -500.0, borderMaxX = 500.0, borderMinZ = -500.0, borderMaxZ = 500.0,
                colliderCount = 0, fluidCellCount = 0, projectileCount = 0, explosiveCount = 0,
                trackedPlayerCount = remotes.size, pushEntityCount = 0, ultrawarm = false,
            )
            remotes.forEachIndexed { i, id ->
                val offset = WorldScenePacker.HEADER_BYTES + WorldScenePacker.TRACKED_PLAYER_BYTES * i
                WorldScenePacker.writeTrackedPlayer(buf, offset, id, remoteState(i, t), sprint)
            }
            TungstenNative.updateScene(ctx, buf, size.toInt())
        }
    }

    private companion object {
        const val SELECTED_PROPERTY = "liquidbounce.benchmark"
        const val WARMUP = 200
        const val RUNS = 500
        const val P99_BUDGET_MICROS = 1500.0
        const val NANOS_PER_MICRO = 1000.0
        const val REMOTES = 32
        const val FIRST_REMOTE = 100
        const val HISTORY_TICKS = 6
        const val HORIZON = 40
        const val ENSEMBLE_HORIZON = 30
        const val CANDIDATE_HORIZON = 10
        const val LANDING_TICKS = 60
        const val SPRINT_SPEED = 0.28f

        val PLANS: List<ControlPlan> = List(16) { i ->
            ControlPlan.Constant(neutral.copy(forward = i % 3 - 1, strafe = i / 3 % 3 - 1, jump = i % 2 == 1))
        }
        val FALL = PlayerPhysicsSnapshot(x = 0.5f, y = 90f, z = 0.5f, onGround = false)

        /** Remote players on a 8 x 4 grid inside the fixture's stone floor, sprinting along varied yaws. */
        fun remoteState(i: Int, tick: Int): PlayerPhysicsSnapshot {
            val yaw = (i * 47 % 360 - 180).toFloat()
            val rad = Math.toRadians(yaw.toDouble())
            val vx = (-sin(rad) * SPRINT_SPEED).toFloat()
            val vz = (cos(rad) * SPRINT_SPEED).toFloat()
            return groundState.copy(
                x = -21.5f + i % 8 * 6f + vx * tick, z = -18.5f + i / 8 * 12f + vz * tick,
                vx = vx, vy = 0f, vz = vz, yaw = yaw,
            )
        }

        fun percentile(sorted: DoubleArray, q: Double): Double =
            sorted[(ceil(q * sorted.size).toInt() - 1).coerceIn(0, sorted.size - 1)]
    }
}
