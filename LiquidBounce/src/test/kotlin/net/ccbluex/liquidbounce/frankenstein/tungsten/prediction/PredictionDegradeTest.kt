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
import org.junit.jupiter.api.Test

/** What the governor's interest degrade steps (spec §7.6) do to the published snapshots. */
class PredictionDegradeTest {

    private fun PredictionGovernor.raiseTo(target: Int) {
        while (level < target) {
            beginTick()
            endTick(1_000_000L)
        }
        assertEquals(target, level)
    }

    /** Simulated ticks of one publish in a fresh epoch (so nothing is a memo hit). */
    private fun Fixture.publishTicks(epoch: Long): Long {
        epochs.bumpTick(epoch)
        val before = stats.simulatedTicks
        engine.publishSnapshot()
        return stats.simulatedTicks - before
    }

    @Test
    fun `level 5 carries a LOW entry shifted without simulating`() = fixture {
        world.addPlayer(5, groundState.copy(x = 4.5f))
        val low = PredictionInterest(Subject.Entity(5), 40, 20, priority = InterestPriority.LOW, ttlTicks = 100)
        engine.declareInterest(low)
        val first = requireNotNull(engine.publishSnapshot().trajectory(Subject.Entity(5)))
        assertEquals(40, first.ticks)
        engine.governor.raiseTo(PredictionGovernor.MAX_LEVEL)

        epochs.bumpTick(1L)
        val calls = stats.nativeCalls
        val carried = requireNotNull(engine.publishSnapshot().trajectory(Subject.Entity(5))) { "carried, not dropped" }
        assertEquals(TrajectorySource.STALE_SHIFTED, carried.source)
        assertEquals(39, carried.ticks)
        assertEquals(first.pos(2), carried.pos(1))
        assertEquals(calls, stats.nativeCalls, "a carried entry is not simulated")
    }

    @Test
    fun `level 5 LOW entries refresh with slack, are mostly carried and never absent`() = fixture {
        world.addPlayer(5, groundState.copy(x = 4.5f))
        val low = PredictionInterest(Subject.Entity(5), 40, 20, priority = InterestPriority.LOW, ttlTicks = 1000)
        engine.declareInterest(low)
        engine.governor.raiseTo(PredictionGovernor.MAX_LEVEL)

        val fresh = requireNotNull(engine.publishSnapshot().trajectory(Subject.Entity(5))) { "no previous entry: fresh" }
        assertEquals(TrajectorySource.NATIVE, fresh.source)
        assertEquals(80, fresh.ticks, "a level-5 refresh runs at bucket(horizon + slack) so it can be carried")

        var refreshes = 0
        for (epoch in 1L..120L) {
            epochs.bumpTick(epoch)
            val calls = stats.nativeCalls
            val entry = requireNotNull(engine.publishSnapshot().trajectory(Subject.Entity(5))) { "absent at $epoch" }
            assertTrue(entry.ticks >= 20, "${entry.ticks} ticks at epoch $epoch")
            if (entry.source == TrajectorySource.STALE_SHIFTED) {
                assertEquals(calls, stats.nativeCalls, "carried at $epoch without simulating")
            } else {
                refreshes++
            }
        }
        // An 80-tick refresh holds >= minHorizon (20) for 60 shifted epochs, so 120 epochs need one or two refreshes
        assertTrue(refreshes in 1..2, "carried for ~60 epochs per refresh, got $refreshes refreshes in 120")

        epochs.bumpTick(121L)
        engine.publishSnapshot()
        epochs.bumpTick(122L)
        epochs.bumpSubject(Subject.Entity(5))
        val afterBump = requireNotNull(engine.publishSnapshot().trajectory(Subject.Entity(5)))
        assertEquals(TrajectorySource.NATIVE, afterBump.source, "a generation change recomputes instead of carrying")
    }

    @Test
    fun `level 5 carries even when minHorizon equals horizon`() = fixture {
        world.addPlayer(5, groundState.copy(x = 4.5f))
        engine.declareInterest(PredictionInterest(Subject.Entity(5), 40, 40, priority = InterestPriority.LOW, ttlTicks = 1000))
        engine.governor.raiseTo(PredictionGovernor.MAX_LEVEL)
        engine.publishSnapshot()
        var carried = 0
        for (epoch in 1L..40L) {
            epochs.bumpTick(epoch)
            if (engine.publishSnapshot().trajectory(Subject.Entity(5))?.source == TrajectorySource.STALE_SHIFTED) carried++
        }
        assertTrue(carried >= 30, "level 5 must save work in the default config, carried $carried of 40")
    }

    @Test
    fun `degraded interests simulate fewer ticks`() = fixture {
        world.addPlayer(5, groundState.copy(x = 4.5f))
        engine.declareInterest(PredictionInterest(Subject.Entity(5), 80, 20, priority = InterestPriority.LOW, ttlTicks = 100))
        engine.declareInterest(PredictionInterest(Subject.Local, 80, 20, priority = InterestPriority.NORMAL, ttlTicks = 100))
        assertEquals(160L, publishTicks(1L), "level 0 runs both at horizon 80")
        engine.governor.raiseTo(1)
        assertEquals(100L, publishTicks(2L), "level 1 runs LOW at minHorizon 20")
        engine.governor.raiseTo(4)
        assertEquals(40L, publishTicks(3L), "level 4 runs NORMAL at minHorizon 20 too")
    }

    @Test
    fun `a minHorizon in the same bucket as the horizon still simulates fewer ticks`() = fixture {
        world.addPlayer(5, groundState.copy(x = 4.5f))
        engine.declareInterest(PredictionInterest(Subject.Entity(5), 40, 25, priority = InterestPriority.LOW, ttlTicks = 100))
        val full = publishTicks(1L)
        engine.governor.raiseTo(1)
        val reduced = publishTicks(2L)
        assertTrue(reduced < full, "level 1 simulated $reduced ticks, level 0 $full")
        assertTrue(engine.snapshot().trajectory(Subject.Entity(5))!!.ticks >= 25, "still at least minHorizon")
    }
}
