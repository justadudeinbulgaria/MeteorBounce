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
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenAbi
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.random.Random

/**
 * Spec §9.1 remote accuracy (R2). Positions of a scripted local track are fed, as a remote player is seen, to KEEP
 * (`entity()`), to the hypothesis ensemble and to the `SimulatedPlayer.guessInput` baseline; weighted-mean errors at
 * t = 1, 5, 10, 20 are reported. Hard gate: KEEP <= guessInput-JVM at every horizon. The ensemble default for
 * sub-projects 1-4 is on only if it is >= 20 % better than KEEP at t = 10; the live run writes that decision to
 * `docs/superpowers/specs/2026-11-15-tungsten-prediction-core-r2.md`.
 *
 * The guessInput baseline keeps `SimulatedPlayer.fromOtherPlayer`'s semantics (guessed input held, raw position delta
 * as velocity) but steps on the native kernel: `SimulatedPlayer` needs a live `Level`, and the golden traces bound the
 * kernel to vanilla physics.
 */
class RemoteAccuracyEvaluator {

    @Test
    fun `kernel-generated tracks run through the evaluator`() = fixture {
        val total = AccuracyTable()
        for ((name, controls) in syntheticTracks()) {
            val track = kernelTrack(name, controls)
            val table = RemoteAccuracy(this) { STONE_SLIP }.evaluate(track)
            System.out.println(table.render(name))
            total.merge(table)
        }
        System.out.println(total.render("kernel-generated (pooled)"))
        for (h in AccuracyTable.HORIZONS) {
            assertTrue(total.samples(AccuracyTable.KEEP, h) > 0, "no samples at t = $h")
            assertTrue(total.mean(AccuracyTable.ENSEMBLE, h).isFinite(), "ensemble error at t = $h")
        }
        assertGate(total)
        val straight = RemoteAccuracy(this) { STONE_SLIP }.evaluate(kernelTrack("straight", List(TRACK_TICKS) { sprint }))
        assertTrue(straight.mean(AccuracyTable.KEEP, 10) < STRAIGHT_KEEP_T10, "KEEP on a straight sprint: ${straight.render("straight")}")
    }

    /** Skipped with [TraceFiles.LIVE_TRACES_PENDING] until the live tracks exist; Task 10 must not count that skip as a pass. */
    @Test
    fun `live remote tracks decide the ensemble default`() {
        val live = TraceFiles.liveRemote()
        assumeTrue(live.isNotEmpty(), TraceFiles.LIVE_TRACES_PENDING)
        val missing = TraceFiles.REQUIRED_REMOTE - live.keys
        assertTrue(missing.isEmpty(), "missing live remote tracks: $missing")
        val total = AccuracyTable()
        val perTrack = live.map { (name, trace) ->
            val table = TraceReplay.withContext(trace) { ctx ->
                RemoteAccuracy(Fixture(ctx), RemoteAccuracy.slipperinessOf(trace)).evaluate(RemoteTrack.of(trace))
            }
            total.merge(table)
            table.render(name)
        }
        val report = R2Report(total, perTrack)
        System.out.println(report.markdown())
        // Regenerate the committed decision document only on request: WRITE_R2_REPORT=1 ./gradlew test --tests '*RemoteAccuracyEvaluator*'
        if (System.getenv("WRITE_R2_REPORT") == "1") Files.writeString(R2_DOC, report.markdown())
        assertGate(total)
    }

    private fun assertGate(table: AccuracyTable) {
        for (h in AccuracyTable.HORIZONS) {
            val keep = table.mean(AccuracyTable.KEEP, h)
            val jvm = table.mean(AccuracyTable.GUESS_JVM, h)
            assertTrue(keep <= jvm, "hard gate: KEEP $keep > guessInput-JVM $jvm at t = $h")
        }
    }

    private fun syntheticTracks(): Map<String, List<NativeControlInput>> {
        val random = Random(SEED)
        val wasd = listOf(sprint, back, neutral.copy(strafe = -1), neutral.copy(strafe = 1), sprint.copy(strafe = 1), neutral)
        val randomTrack = ArrayList<NativeControlInput>()
        while (randomTrack.size < TRACK_TICKS) {
            val c = wasd.random(random)
            repeat(random.nextInt(MIN_HOLD, MAX_HOLD + 1)) { randomTrack += c }
        }
        return mapOf(
            "stop-and-go" to List(TRACK_TICKS) { if ((it / PHASE) % 2 == 0) sprint else neutral },
            "strafe-reversals" to List(TRACK_TICKS) { sprint.copy(strafe = if ((it / PHASE) % 2 == 0) -1 else 1) },
            "jump-spam" to List(TRACK_TICKS) { sprintJump },
            "random-wasd" to randomTrack.take(TRACK_TICKS),
        )
    }

    /** The kernel's own rollout of [controls] from the middle of the stone floor, seen only as positions. */
    private fun Fixture.kernelTrack(name: String, controls: List<NativeControlInput>): RemoteTrack {
        val start = groundState.copy(x = START_X)
        val out = direct(start, controls, controls.size, ignoreId = RemoteAccuracy.REMOTE_ID)
        val positions = listOf(Vec3(start.x.toDouble(), start.y.toDouble(), start.z.toDouble())) +
            controls.indices.map { Vec3(out.x(0, it).toDouble(), out.y(0, it).toDouble(), out.z(0, it).toDouble()) }
        val ground = listOf(true) + controls.indices.map { (out.flags(0, it) and TungstenAbi.PSF_ON_GROUND) != 0 }
        return RemoteTrack(name, positions, ground, List(positions.size) { start.yaw })
    }

    private companion object {
        const val TRACK_TICKS = 60
        const val PHASE = 10
        const val MIN_HOLD = 5
        const val MAX_HOLD = 15
        const val SEED = 0x5EED
        const val START_X = -15.5f
        const val STONE_SLIP = 0.6f
        /** A held sprint is the case KEEP models exactly. */
        const val STRAIGHT_KEEP_T10 = 0.05
        val R2_DOC: Path = Path.of("docs/superpowers/specs/2026-11-15-tungsten-prediction-core-r2.md")
    }
}

/** The R2 decision document (spec §10): ensemble default on only if >= 20 % better than KEEP at t = 10. */
internal class R2Report(private val total: AccuracyTable, private val perTrack: List<String>) {
    val keep10: Double get() = total.mean(AccuracyTable.KEEP, 10)
    val ensemble10: Double get() = total.mean(AccuracyTable.ENSEMBLE, 10)
    val ensembleOn: Boolean get() = ensemble10 <= keep10 * (1.0 - REQUIRED_GAIN)

    fun markdown(): String = buildString {
        append("# Tungsten Prediction Core — R2 remote-accuracy measurement\n\n")
        append("Generated by `RemoteAccuracyEvaluator` from the live tracks in ")
        append("`src/test/resources/prediction-traces/live/remote-*.jsonl` (spec §9.1, §10 R2). ")
        append("Errors are mean position errors in blocks over all samples; the ensemble's is the error of its ")
        append("hypothesis-weighted mean position.\n\n## Pooled\n\n")
        append(total.render("all tracks")).append('\n')
        append("## Decision\n\n")
        append("KEEP t = 10: %.4f; ensemble t = 10: %.4f; gain %.1f %% (required 20 %%).\n\n".format(
            keep10, ensemble10, (1.0 - ensemble10 / keep10) * PERCENT,
        ))
        append("**Ensemble default for sub-projects 1-4: ${if (ensembleOn) "ON" else "OFF"}.** ")
        append("`entity()` stays KEEP regardless.\n\n## Per track\n\n")
        perTrack.forEach { append(it).append('\n') }
    }

    private companion object {
        const val REQUIRED_GAIN = 0.20
        const val PERCENT = 100.0
    }
}
