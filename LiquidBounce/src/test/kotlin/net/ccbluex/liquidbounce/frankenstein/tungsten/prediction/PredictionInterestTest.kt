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

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The interest table's bounds and clamps, and how lookups are counted. */
class PredictionInterestTest {

    private fun PredictionInterests.subjects(): Set<Subject> = active().map { it.subject }.toSet()

    @Test
    fun `a full interest table evicts the lowest priority then the oldest entry`() {
        val epochs = EpochState()
        val interests = PredictionInterests(epochs)
        interests.declare(PredictionInterest(Subject.Local, 20, priority = InterestPriority.HIGH, ttlTicks = 100))
        interests.declare(PredictionInterest(Subject.Entity(1), 20, priority = InterestPriority.NORMAL, ttlTicks = 100))
        interests.declare(PredictionInterest(Subject.Entity(2), 20, priority = InterestPriority.LOW, ttlTicks = 100))
        epochs.bumpTick(1L)
        interests.declare(PredictionInterest(Subject.Entity(3), 20, priority = InterestPriority.LOW, ttlTicks = 0))
        for (id in 4 until 4 + MAX - 4) {
            interests.declare(PredictionInterest(Subject.Entity(id), 20, priority = InterestPriority.LOW, ttlTicks = 100))
        }
        assertEquals(MAX, interests.size)
        epochs.bumpTick(2L)

        interests.declare(PredictionInterest(Subject.Entity(9000), 20, priority = InterestPriority.LOW, ttlTicks = 100))
        var live = interests.subjects()
        assertEquals(MAX, live.size)
        assertFalse(Subject.Entity(3) in live, "the expired entry is pruned first")
        assertTrue(Subject.Entity(2) in live, "nothing live is evicted while an expired entry can go")
        interests.declare(PredictionInterest(Subject.Entity(9001), 20, priority = InterestPriority.LOW, ttlTicks = 100))
        interests.declare(PredictionInterest(Subject.Entity(9002), 20, priority = InterestPriority.LOW, ttlTicks = 100))
        live = interests.subjects()
        assertEquals(MAX, live.size)
        assertFalse(Subject.Entity(2) in live, "the oldest LOW entry is evicted")
        assertFalse(Subject.Entity(4) in live, "then the oldest declared of one epoch")
        assertTrue(Subject.Entity(5) in live, "younger LOW entries stay")
        assertTrue(Subject.Local in live, "HIGH Local is never evicted while LOW entries exist")
        assertTrue(Subject.Entity(1) in live, "NORMAL stays while LOW entries exist")
        assertTrue(Subject.Entity(9002) in live)
    }

    @Test
    fun `a full table of HIGH entries gives up its NORMAL entry first`() {
        val epochs = EpochState()
        val interests = PredictionInterests(epochs)
        interests.declare(PredictionInterest(Subject.Local, 20, priority = InterestPriority.HIGH))
        for (id in 1 until MAX - 1) {
            interests.declare(PredictionInterest(Subject.Entity(id), 20, priority = InterestPriority.HIGH))
        }
        epochs.bumpTick(1L)
        interests.declare(PredictionInterest(Subject.Entity(MAX), 20, priority = InterestPriority.NORMAL))
        assertEquals(MAX, interests.size)
        interests.declare(PredictionInterest(Subject.Entity(MAX + 1), 20, priority = InterestPriority.HIGH))
        val live = interests.subjects()
        assertEquals(MAX, live.size)
        assertFalse(Subject.Entity(MAX) in live, "the only non-HIGH entry goes, though it is the newest")
        assertTrue(Subject.Local in live)
    }

    @Test
    fun `a full table of HIGH entries rejects a lower-priority newcomer`() {
        val epochs = EpochState()
        val interests = PredictionInterests(epochs)
        interests.declare(PredictionInterest(Subject.Local, 20, priority = InterestPriority.HIGH))
        for (id in 1 until MAX) {
            interests.declare(PredictionInterest(Subject.Entity(id), 20, priority = InterestPriority.HIGH))
        }
        epochs.bumpTick(1L)
        interests.declare(PredictionInterest(Subject.Entity(MAX + 5), 20, priority = InterestPriority.LOW))
        val live = interests.subjects()
        assertEquals(MAX, live.size)
        assertTrue(Subject.Local in live, "a LOW newcomer never evicts a live HIGH interest")
        assertFalse(Subject.Entity(MAX + 5) in live)
    }

    @Test
    fun `minHorizon is clamped to 1 to horizon on every path`() {
        val epochs = EpochState()
        val interests = PredictionInterests(epochs)
        interests.declare(PredictionInterest(Subject.Local, 20, 50, ttlTicks = 1))
        assertEquals(20, interests.active().single().minHorizon, "first declaration")
        interests.declare(PredictionInterest(Subject.Local, 10, 0, ttlTicks = 1))
        assertEquals(20, interests.active().single().minHorizon, "merge keeps the larger minimum, within the horizon")
        repeat(3) { epochs.bumpTick(0L) }
        interests.declare(PredictionInterest(Subject.Local, 10, 30, ttlTicks = 1))
        assertEquals(10, interests.active().single().minHorizon, "declaration after expiry")
        interests.declare(PredictionInterest(Subject.Entity(1), 20, 0))
        assertEquals(1, interests.active().single { it.subject == Subject.Entity(1) }.minHorizon, "at least 1")
    }

    @Test
    fun `a native failure is one lookup`() = fixture {
        val s = groundState.copy(x = 4.5f, onGround = false)
        world.entities[7] = EntityObservation(
            StartState(s, 4.5, 64.0, 0.5, 7), Vec3(4.5, 64.0, 0.5), null, EntityModel.BALLISTIC, null,
            ITEM_BALLISTIC.copy(halfWidth = 0f),
        )
        val misses = stats.misses
        val hits = stats.hits
        val trajectory = engine.entity(7, 20)
        assertEquals(TrajectorySource.JVM, trajectory.source)
        assertEquals(1L, stats.fallbacks[PredictionCore.NATIVE_FAILED])
        assertEquals(misses + 1L, stats.misses, "one lookup, one miss")
        assertEquals(hits, stats.hits)
    }

    @Test
    fun `off-thread snapshot serves are not counted as off-thread fallbacks`() = fixture {
        engine.declareInterest(PredictionInterest(Subject.Local, 20))
        engine.publishSnapshot()
        world.gameThread = false
        val misses = stats.misses
        assertEquals(TrajectorySource.NATIVE, engine.local(PredictionPhase.PRE_TICK, 20).source)
        epochs.bumpTick(1L)
        assertEquals(TrajectorySource.STALE_SHIFTED, engine.local(PredictionPhase.PRE_TICK, 19).source)
        assertEquals(TrajectorySource.CONSTANT, engine.local(PredictionPhase.PRE_TICK, 40).source)
        assertEquals(misses + 3L, stats.misses, "every off-thread read is a miss")
        assertEquals(1L, stats.fallbacks[PredictionCore.OFF_THREAD], "only the CONSTANT answer is a fallback")
        assertEquals(2L, stats.offThreadServed)
        world.gameThread = true
        engine.publishPositions()
        assertEquals(2L, engine.telemetry("none").offThreadServed)
    }

    private companion object {
        const val MAX = 1024
    }
}
