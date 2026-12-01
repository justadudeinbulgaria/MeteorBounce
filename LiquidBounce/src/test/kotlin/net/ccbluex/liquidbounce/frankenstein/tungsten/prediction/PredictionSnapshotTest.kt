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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

class PredictionSnapshotTest {

    @Test
    fun `interest expires after ttl and refresh extends it`() {
        val epochs = EpochState()
        val interests = PredictionInterests(epochs)
        interests.declare(PredictionInterest(Subject.Local, 20, ttlTicks = 3))
        repeat(3) { epochs.bumpTick(0L) }
        assertEquals(1, interests.active().size, "epoch 3 is not past declared 0 + ttl 3")
        epochs.bumpTick(0L)
        assertTrue(interests.active().isEmpty(), "epoch 4 > 0 + 3 expires it")

        interests.declare(PredictionInterest(Subject.Local, 20, ttlTicks = 3))
        epochs.bumpTick(0L)
        epochs.bumpTick(0L)
        interests.declare(PredictionInterest(Subject.Local, 10, ttlTicks = 3))
        repeat(3) { epochs.bumpTick(0L) }
        val refreshed = interests.active().single()
        assertEquals(20, refreshed.horizon, "re-declaring keeps the larger horizon")
        epochs.bumpTick(0L)
        assertTrue(interests.active().isEmpty())
    }

    @Test
    fun `snapshot carries declared interest at its horizon`() = fixture {
        world.addPlayer(5, groundState.copy(x = 4.5f), guess = back)
        world.addPlayer(6, groundState.copy(z = 4.5f))
        engine.declareInterest(PredictionInterest(Subject.Local, 20))
        engine.declareInterest(PredictionInterest(Subject.Entity(5), 40))
        engine.declareInterest(PredictionInterest(Subject.Entity(6), 20, ttlTicks = 0))
        epochs.bumpTick(1L)
        engine.declareInterest(PredictionInterest(Subject.Entity(5), 40))
        engine.declareInterest(PredictionInterest(Subject.Local, 20))

        val snapshot = engine.publishSnapshot()
        assertEquals(1, stats.nativeCalls, "every memo-missing entry goes out in one batch")
        assertEquals(1L, snapshot.epoch)
        assertTrue(engine.snapshot() === snapshot, "the published snapshot is what any thread reads")
        val local = requireNotNull(snapshot.trajectory(Subject.Local))
        assertEquals(20, local.ticks)
        assertSamePositions(direct(groundState, listOf(sprint), 20), local, 20)
        val remote = requireNotNull(snapshot.trajectory(Subject.Entity(5)))
        assertEquals(40, remote.ticks)
        assertSamePositions(direct(groundState.copy(x = 4.5f), listOf(back), 40, ignoreId = 5), remote, 40)
        assertNull(snapshot.trajectory(Subject.Entity(6)), "an expired interest is not carried")

        engine.publishSnapshot()
        assertEquals(1, stats.nativeCalls, "a second publish in the same epoch is all memo hits")
    }

    @Test
    fun `stale shifted only when subject generation unchanged`() = fixture {
        world.addPlayer(5, groundState.copy(x = 4.5f))
        engine.declareInterest(PredictionInterest(Subject.Local, 20))
        engine.declareInterest(PredictionInterest(Subject.Entity(5), 20))
        val published = engine.publishSnapshot()
        epochs.bumpTick(1L)
        world.gameThread = false

        // The shifted 20-tick entry holds 19 ticks: 19-tick reads are what it can serve.
        val local = engine.local(PredictionPhase.PRE_TICK, 19)
        assertEquals(TrajectorySource.STALE_SHIFTED, local.source)
        assertEquals(published.trajectory(Subject.Local)!!.pos(2), local.pos(1))

        epochs.bumpSubject(Subject.Local)
        val afterSetback = engine.local(PredictionPhase.PRE_TICK, 19)
        assertEquals(TrajectorySource.CONSTANT, afterSetback.source)
        assertEquals(TrajectorySource.STALE_SHIFTED, engine.entity(5, 19).source, "only Local was bumped")

        epochs.bumpTick(2L)
        assertEquals(TrajectorySource.CONSTANT, engine.entity(5, 19).source, "two epochs old is never served")
        assertEquals(1, stats.nativeCalls, "off-thread reads never simulate")
    }

    @Test
    fun `stale shifted serves at least the requested horizon`() = fixture {
        world.addPlayer(5, groundState.copy(x = 4.5f))
        engine.declareInterest(PredictionInterest(Subject.Local, 20))
        engine.declareInterest(PredictionInterest(Subject.Entity(5), 20))
        val published = engine.publishSnapshot()
        assertEquals(20, published.trajectory(Subject.Local)!!.ticks, "a horizon-20 interest stores exactly 20 ticks")
        epochs.bumpTick(1L)
        world.gameThread = false

        // Last epoch's 20-tick entry shifted is 19 ticks: it can serve 19, never 20 (spec §5.4, at least the horizon).
        for (read in listOf(engine.local(PredictionPhase.PRE_TICK, 20), engine.entity(5, 20))) {
            assertTrue(read.ticks >= 20, "${read.source} answer has ${read.ticks} ticks for a 20-tick request")
            read.velocity(20); read.flags(20); read.fallDistance(20); read.hazardBits(20)
            assertEquals(TrajectorySource.CONSTANT, read.source, "a too-short stale entry is not served")
        }
        val local = engine.local(PredictionPhase.PRE_TICK, 19)
        assertEquals(TrajectorySource.STALE_SHIFTED, local.source)
        assertEquals(19, local.ticks)
        assertEquals(TrajectorySource.STALE_SHIFTED, engine.entity(5, 19).source)
        assertEquals(1, stats.nativeCalls, "off-thread reads never simulate")
    }

    @Test
    fun `consistency hash matches entries`() = fixture {
        world.addPlayer(5, groundState.copy(x = 4.5f))
        engine.declareInterest(PredictionInterest(Subject.Local, 20))
        engine.declareInterest(PredictionInterest(Subject.Local, 20, phase = PredictionPhase.FINAL_INPUT))
        engine.declareInterest(PredictionInterest(Subject.Entity(5), 20))
        val snapshot = engine.publishSnapshot()
        assertEquals(3, snapshot.size)
        assertEquals(snapshot.consistencyHash, snapshot.recomputeHash())

        val entries = snapshot.keys.associateWith { requireNotNull(snapshot.entry(it)) }
        assertEquals(snapshot.consistencyHash,
            PredictionSnapshot.of(snapshot.epoch, snapshot.globalGeneration, entries).consistencyHash)
        val forged = PredictionSnapshot(snapshot.epoch + 1, snapshot.globalGeneration, snapshot.consistencyHash, entries)
        assertNotEquals(forged.consistencyHash, forged.recomputeHash(), "the hash covers the epoch")
        val empty = PredictionSnapshot.of(snapshot.epoch, snapshot.globalGeneration, emptyMap())
        assertNotEquals(snapshot.consistencyHash, empty.consistencyHash, "the hash covers the entries")
        assertEquals(empty.consistencyHash, PredictionSnapshot.of(snapshot.epoch, snapshot.globalGeneration,
            emptyMap()).consistencyHash, "deterministic")
    }

    @Test
    fun `off-thread lookup goes by phase and horizon`() = fixture {
        world.inputOf = { phase ->
            val control = if (phase == PredictionPhase.FINAL_INPUT) sprintJump else sprint
            LocalInput(control, groundState.yaw, phase)
        }
        engine.declareInterest(PredictionInterest(Subject.Local, 20))
        engine.declareInterest(PredictionInterest(Subject.Local, 40, phase = PredictionPhase.FINAL_INPUT))
        val snapshot = engine.publishSnapshot()
        assertEquals(20, snapshot.trajectory(Subject.Local)!!.ticks, "trajectory(Local) is the PRE_TICK entry")
        val calls = stats.nativeCalls
        val misses = stats.misses
        world.gameThread = false

        val final = engine.local(PredictionPhase.FINAL_INPUT, 40)
        assertSamePositions(direct(groundState, listOf(sprintJump), 40), final, 40)
        val pre = engine.local(PredictionPhase.PRE_TICK, 7)
        assertEquals(TrajectorySource.NATIVE, pre.source)
        assertSamePositions(direct(groundState, listOf(sprint), 20), pre, 20)

        assertEquals(TrajectorySource.CONSTANT, engine.local(PredictionPhase.PRE_TICK, 40).source,
            "the PRE_TICK entry is too short; another phase never stands in")
        assertEquals(TrajectorySource.CONSTANT, engine.local(PredictionPhase.IN_INPUT, 20).source)
        assertEquals(TrajectorySource.CONSTANT,
            engine.local(PredictionPhase.PRE_TICK, 20, ControlPlan.Constant(back)).source,
            "only the observed plan is in the snapshot")
        assertEquals(calls, stats.nativeCalls)
        assertEquals(misses + 5L, stats.misses, "every off-thread read is counted as a miss")
    }

    @Test
    fun `snapshot B is published after FINAL_INPUT capture including the network-tick fallback`() = fixture {
        val capture = FinalInputState()
        capture.listener = { engine.publishSnapshot() }
        world.inputOf = { phase ->
            val control = if (phase == PredictionPhase.FINAL_INPUT) sprintJump else sprint
            LocalInput(control, groundState.yaw, phase)
        }
        engine.declareInterest(PredictionInterest(Subject.Local, 20, phase = PredictionPhase.FINAL_INPUT, ttlTicks = 5))

        epochs.bumpTick(1L)
        capture.beginEpoch(epochs.epoch)
        capture.markInput()
        assertFalse(capture.networkFallbackDue, "a MovementInputEvent fired: SprintEvent owns FINAL_INPUT")
        capture.publish(sprintJump, groundState.yaw, "sprint-event")
        assertFalse(capture.networkFallbackDue, "captured once per epoch")
        val b = engine.snapshot()
        assertEquals(1L, b.epoch)
        assertEquals("sprint-event", capture.source)
        assertSamePositions(direct(groundState, listOf(sprintJump), 20),
            b.trajectory(Subject.Local, PredictionPhase.FINAL_INPUT)!!, 20)

        epochs.bumpTick(2L)
        capture.beginEpoch(epochs.epoch)
        assertTrue(capture.networkFallbackDue, "no MovementInputEvent this epoch (Baritone owns the input)")
        capture.publish(sprintJump, groundState.yaw, "network-tick")
        assertEquals(2L, engine.snapshot().epoch, "the network-tick fallback publishes snapshot B too")
        assertEquals("network-tick", capture.source)
        assertEquals(sprintJump, capture.current)
        assertNotNull(engine.snapshot().trajectory(Subject.Local, PredictionPhase.FINAL_INPUT))
    }

    @Test
    fun `off-thread reader stress`() = fixture {
        world.addPlayer(5, groundState.copy(x = 4.5f))
        world.addPlayer(6, groundState.copy(z = 4.5f))
        world.gameThreadOwner = Thread.currentThread()
        val failures = ConcurrentLinkedQueue<String>()
        val writing = AtomicBoolean(true)
        val seenEpochs = ConcurrentHashMap.newKeySet<Long>()
        val started = CountDownLatch(READERS)
        val readers = List(READERS) {
            Thread {
                started.countDown()
                try {
                    read(engine, writing, seenEpochs, failures)
                } catch (e: Throwable) {
                    failures += "reader threw $e"
                }
            }.apply { start() }
        }
        started.await()
        for (i in 1..WRITES) {
            epochs.bumpTick(i.toLong())
            world.localState = groundState.copy(x = xOf(epochs.epoch).toFloat())
            engine.declareInterest(PredictionInterest(Subject.Local, 20))
            engine.declareInterest(PredictionInterest(Subject.Entity(5), 20))
            engine.declareInterest(PredictionInterest(Subject.Entity(6), 20))
            engine.publishSnapshot()
        }
        writing.set(false)
        readers.forEach { it.join() }
        assertTrue(failures.isEmpty(), failures.take(5).joinToString())
        assertEquals(WRITES.toLong(), engine.snapshot().epoch)
        assertTrue(seenEpochs.size > 2, "readers ran while the writer published (saw ${seenEpochs.size} epochs)")
    }

    private fun read(
        engine: PredictionEngine,
        writing: AtomicBoolean,
        seenEpochs: MutableSet<Long>,
        failures: MutableCollection<String>,
    ) {
        var lastEpoch = Long.MIN_VALUE
        var reads = 0
        while (reads++ < READS || writing.get()) {
            val s = engine.snapshot()
            seenEpochs += s.epoch
            if (s.consistencyHash != s.recomputeHash()) failures += "hash mismatch at ${s.epoch}"
            if (s.epoch < lastEpoch) failures += "epoch went back ${s.epoch} < $lastEpoch"
            lastEpoch = s.epoch
            val local = s.trajectory(Subject.Local)
            if (local != null && local.startX != xOf(s.epoch)) failures += "mixed epochs in ${s.epoch}"
            val read = engine.local(PredictionPhase.PRE_TICK, 20)
            if (read.source == TrajectorySource.JVM) failures += "simulated off-thread"
            engine.entity(5, 20)
        }
    }

    private fun xOf(epoch: Long): Double = (0.5f + (epoch % 100) * 0.01f).toDouble()

    private companion object {
        const val READERS = 8
        const val READS = 10_000
        const val WRITES = 1_000
    }
}
