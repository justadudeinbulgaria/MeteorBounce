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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

/**
 * Spec §9.1 golden traces (R1): a recorded trace's sections and archetypes go into a fresh native context and its
 * FINAL_INPUT controls are replayed through `tungsten_simulate_batch`; every 20-tick window must stay within 1e-3 of the
 * recorded POST_MOVE positions.
 */
class GoldenTraceReplayTest {

    @Test
    fun `kernel flat sprint replays within 1e-3 over 20 ticks`() {
        val report = TraceReplay.replay(TraceFiles.kernel("flat-sprint"))
        assertEquals(KERNEL_TICKS, report.ticks)
        assertTrue(report.maxError < MAX_ERROR, "max error ${report.maxError}")
        assertTrue(report.travel > 3.0, "the sprint fixture must actually move (${report.travel})")
    }

    @Test
    fun `kernel standing jump replays within 1e-3 over 20 ticks`() {
        val trace = TraceFiles.kernel("standing-jump")
        val report = TraceReplay.replay(trace)
        assertEquals(KERNEL_TICKS, report.ticks)
        assertTrue(report.maxError < MAX_ERROR, "max error ${report.maxError}")
        assertTrue(trace.ticks.maxOf { it.post.y } > trace.ticks[0].pre!!.y + 1.0, "the jump fixture must rise")
    }

    @Test
    fun `a recorded position perturbed by 0_01 fails the replay`() {
        for (name in KERNEL_FIXTURES) {
            val trace = TraceFiles.kernel(name)
            val bad = trace.copy(ticks = trace.ticks.mapIndexed { i, t -> if (i == 10) t.copy(post = t.post.copy(y = t.post.y + 0.01)) else t })
            val error = TraceReplay.replay(bad).maxError
            assertTrue(error >= MAX_ERROR, "$name: a 0.01 offset must be caught (max error $error)")
        }
    }

    @Test
    fun `a start perturbed by 0_01 fails the replay`() {
        for (name in KERNEL_FIXTURES) {
            val trace = TraceFiles.kernel(name)
            val first = trace.ticks[0]
            val pre = first.pre!!
            val bad = trace.copy(ticks = listOf(first.copy(pre = pre.copy(vx = pre.vx + 0.01f))) + trace.ticks.drop(1))
            val error = TraceReplay.replay(bad).maxError
            assertTrue(error >= MAX_ERROR, "$name: a 0.01 start velocity offset must be caught (max error $error)")
        }
    }

    /**
     * Live fixtures come from `scripts/record_prediction_traces.py`. Until they are recorded this test is skipped with
     * [TraceFiles.LIVE_TRACES_PENDING]; Task 10 must not treat that skip as a pass.
     */
    @Test
    fun `live golden traces replay within 1e-3 over 20 ticks`() {
        val live = TraceFiles.liveGolden()
        assumeTrue(live.isNotEmpty(), TraceFiles.LIVE_TRACES_PENDING)
        val missing = TraceFiles.REQUIRED_GOLDEN - live.keys
        assertTrue(missing.isEmpty(), "missing live golden scenarios: $missing")
        val failures = live.mapNotNull { (name, trace) -> replayFailure(name, trace) }
        assertTrue(failures.isEmpty(), failures.joinToString("\n"))
    }

    /** Pinned on their own: they once failed on native gaps (diagonal input magnitude, fluid surface height). */
    @Test
    fun `live correction-silent replays within 1e-3 over 20 ticks`() = assertLiveReplays("correction-silent")

    @Test
    fun `live water replays within 1e-3 over 20 ticks`() = assertLiveReplays("water")

    private fun assertLiveReplays(name: String) {
        val trace = TraceFiles.liveGolden()[name]
        assumeTrue(trace != null, TraceFiles.LIVE_TRACES_PENDING)
        val failure = replayFailure(name, trace!!)
        assertTrue(failure == null, failure)
    }

    private fun replayFailure(name: String, trace: PredictionTrace): String? {
        val report = TraceReplay.replay(trace)
        return "$name: max ${report.maxError} at tick ${report.worstTick}".takeIf { report.maxError >= MAX_ERROR }
    }

    private companion object {
        const val MAX_ERROR = 1e-3
        const val KERNEL_TICKS = 20
        val KERNEL_FIXTURES = listOf("flat-sprint", "standing-jump")
    }
}
