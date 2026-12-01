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

import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PredictionGovernorTest {

    private val low = PredictionInterest(Subject.Entity(1), 40, 10, priority = InterestPriority.LOW)
    private val normal = PredictionInterest(Subject.Entity(2), 40, 10, priority = InterestPriority.NORMAL)
    private val high = PredictionInterest(Subject.Entity(3), 40, 10, priority = InterestPriority.HIGH)

    private fun PredictionGovernor.tick(micros: Long) {
        beginTick()
        endTick(micros)
    }

    private fun PredictionGovernor.expect(level: Int, low: Int, k: Int, normal: Int) {
        assertEquals(level, this.level)
        assertEquals(low, interestTicks(this@PredictionGovernorTest.low), "LOW at level $level")
        assertEquals(k, ensembleK(6), "ensemble k at level $level")
        assertEquals(normal, interestTicks(this@PredictionGovernorTest.normal), "NORMAL at level $level")
        assertEquals(40, interestTicks(high), "HIGH is never degraded")
    }

    @Test
    fun `governor degrades in order and restores after 20 ticks under 80 %`() {
        var now = 0L
        val governor = PredictionGovernor({ now }, { 1000 })
        governor.beginTick()
        governor.service { now += 1_200_000L }
        assertEquals(1200L, governor.tickServiceMicros, "the ledger measures with the injected clock")
        governor.endTick(governor.tickServiceMicros)

        val stale = PredictionGovernor.STALE
        governor.expect(1, low = 10, k = 6, normal = 40)
        governor.tick(1500); governor.expect(2, low = 10, k = 3, normal = 40)
        governor.tick(1500); governor.expect(3, low = 10, k = 1, normal = 40)
        governor.tick(1500); governor.expect(4, low = 10, k = 1, normal = 10)
        governor.tick(1500); governor.expect(5, low = stale, k = 1, normal = 10)
        governor.tick(1500); governor.expect(5, low = stale, k = 1, normal = 10)

        repeat(19) { governor.tick(700) }
        assertEquals(5, governor.level, "19 calm ticks are not enough")
        governor.tick(900)
        repeat(19) { governor.tick(700) }
        assertEquals(5, governor.level, "a tick at 90 % restarts the count")
        governor.tick(700)
        governor.expect(4, low = 10, k = 1, normal = 10)
        repeat(20) { governor.tick(0) }
        governor.expect(3, low = 10, k = 1, normal = 40)
        repeat(20) { governor.tick(0) }
        governor.expect(2, low = 10, k = 3, normal = 40)
        repeat(20) { governor.tick(0) }
        governor.expect(1, low = 10, k = 6, normal = 40)
        repeat(20) { governor.tick(0) }
        governor.expect(0, low = 40, k = 6, normal = 40)
        repeat(20) { governor.tick(0) }
        assertEquals(0, governor.level)
    }

    @Test
    fun `governor never touches direct queries`() = fixture {
        world.addPlayer(5, groundState.copy(x = 4.5f))
        val plans = listOf(ControlPlan.Constant(sprint), ControlPlan.Constant(back), ControlPlan.Constant(neutral))
        val start = StartRef.Local(PredictionPhase.PRE_TICK)
        val candidatesBefore = engine.candidates(start, plans, 30).map { it.endPos }
        val landingBefore = engine.landing(start, ControlPlan.Constant(sprintJump), 30)
        repeat(10) { engine.governor.tick(100_000) }
        assertEquals(PredictionGovernor.MAX_LEVEL, engine.governor.level)

        val local = engine.local(PredictionPhase.PRE_TICK, 40)
        assertEquals(40, local.ticks)
        assertSamePositions(direct(groundState, listOf(sprint), 40), local, 40)
        assertEquals(40, engine.entity(5, 40).ticks)
        assertEquals(40, engine.entities(intArrayOf(5), 40)[0].ticks)
        assertEquals(candidatesBefore, engine.candidates(start, plans, 30).map { it.endPos })
        val landing = engine.landing(start, ControlPlan.Constant(sprintJump), 30)
        assertEquals(landingBefore.kind, landing.kind)
        assertEquals(landingBefore.tick, landing.tick)
        assertEquals(1, engine.ensemble(5, 20, 6).trajectories.size, "ensemble k is governed")

        engine.declareInterest(PredictionInterest(Subject.Entity(5), 40, 10, priority = InterestPriority.LOW))
        engine.declareInterest(PredictionInterest(Subject.Local, 40, 10, priority = InterestPriority.NORMAL))
        val snapshot = engine.publishSnapshot()
        assertEquals(10, snapshot.trajectory(Subject.Local)!!.ticks, "NORMAL degraded to exactly minHorizon 10")
        val low = requireNotNull(snapshot.trajectory(Subject.Entity(5))) { "LOW with no previous entry is computed fresh" }
        assertEquals(80, low.ticks, "a LOW entry that cannot be carried is refreshed at bucket(horizon 40 + slack 20)")
    }

    @Test
    fun `service time feeds the next tick and compare JVM time is excluded`() = fixture {
        backend = PredictionBackend.COMPARE
        compareEvery = 1
        jvm.onCall = { nanos += 5_000_000L }
        engine.local(PredictionPhase.FINAL_INPUT, 20)
        assertEquals(1, jvm.localCalls, "Compare duplicated the memoised local query on the JVM side")
        engine.local(PredictionPhase.FINAL_INPUT, 20)
        assertEquals(1, jvm.localCalls, "a memo hit is not duplicated again")
        epochs.bumpTick(1L)
        engine.publishPositions()
        assertEquals(0, engine.governor.level, "the duplicate's 5 ms are not service time")

        backend = PredictionBackend.JVM
        engine.local(PredictionPhase.PRE_TICK, 20)
        epochs.bumpTick(2L)
        engine.publishPositions()
        assertEquals(1, engine.governor.level, "a 5 ms JVM fallback is service time over the 1.5 ms budget")
    }

    @Test
    fun `compare duplicates only sampled epochs and returns native`() = fixture {
        backend = PredictionBackend.COMPARE
        compareEvery = 2
        world.addPlayer(5, groundState.copy(x = 4.5f))
        epochs.bumpTick(1L)
        assertEquals(TrajectorySource.NATIVE, engine.local(PredictionPhase.FINAL_INPUT, 20).source)
        engine.entity(5, 20)
        assertEquals(0, jvm.localCalls + jvm.entityCalls, "epoch 1 is not a sample epoch")
        epochs.bumpTick(2L)
        assertEquals(TrajectorySource.NATIVE, engine.local(PredictionPhase.FINAL_INPUT, 20).source)
        assertEquals(TrajectorySource.NATIVE, engine.entity(5, 20).source)
        engine.local(PredictionPhase.PRE_TICK, 20, ControlPlan.Constant(back))
        assertEquals(1, jvm.localCalls, "only the observed FINAL_INPUT local query is compared")
        assertEquals(1, jvm.entityCalls)
        assertEquals(1, engine.compare.stats().getValue("remoteJvm").getValue("t1").count)
    }

    @Test
    fun `compare records local error per horizon h in 1, 5, 10, 20`() {
        val epochs = EpochState()
        val compare = PredictionCompare(epochs)
        val native = line(25, 0.0)
        val jvm = line(25, 0.5)
        compare.recordLocal(10L, native, jvm)
        for (h in 1..25) compare.onPostMove(10L + h - 1, Vec3(h + 0.1, 64.0, 0.0))
        val stats = compare.stats()
        for (h in PredictionCompare.HORIZONS) {
            val local = stats.getValue("local").getValue("t$h")
            assertEquals(1, local.count, "local t$h")
            assertEquals(0.1, local.p95, 1e-6)
            assertEquals(0.4, stats.getValue("localJvm").getValue("t$h").p95, 1e-6)
        }

        compare.recordLocal(40L, native, jvm)
        epochs.bumpGlobal()
        compare.onPostMove(40L, Vec3(1.0, 64.0, 0.0))
        assertEquals(1, compare.stats().getValue("local").getValue("t1").count, "dropped on a generation change")

        compare.recordLocal(60L, native, jvm)
        compare.onPostMove(60L + 1 + 5 + 1, Vec3(1.0, 64.0, 0.0))
        compare.onPostMove(60L, Vec3(1.0, 64.0, 0.0))
        assertEquals(1, compare.stats().getValue("local").getValue("t1").count, "aged past h + 5")
    }

    @Test
    fun `compare records remote error against JVM and the actual position`() {
        val compare = PredictionCompare(EpochState())
        compare.recordRemote(10L, 7, line(20, 0.0), line(20, 0.25))
        for (h in 1..20) compare.onEpoch(10L + h) { id -> if (id == 7) Vec3(h + 0.3, 64.0, 0.0) else null }
        val stats = compare.stats()
        assertEquals(0.25, stats.getValue("remoteJvm").getValue("t10").p95, 1e-6)
        assertEquals(0.3, stats.getValue("remote").getValue("t10").p95, 1e-6)
        assertEquals(1, stats.getValue("remote").getValue("t20").count)
    }

    @Test
    fun `telemetry JSON has the names the live suite reads`() = fixture {
        MinecraftBootstrap.ensureInitialized()
        world.addPlayer(5, groundState.copy(x = 4.5f))
        backend = PredictionBackend.COMPARE
        engine.local(PredictionPhase.PRE_TICK, 20)
        engine.local(PredictionPhase.PRE_TICK, 20)
        engine.entity(404, 20)
        epochs.bumpTick(1L)
        engine.publishPositions()

        val telemetry = engine.telemetry("network-tick")
        assertEquals(1, telemetry.nativeCalls, "per-tick native calls of the last finished tick")
        assertEquals(20L, telemetry.simTicks)
        assertEquals(0.5, telemetry.hitRate, 1e-9)
        val json = interopGson.toJsonTree(telemetry).asJsonObject
        for (name in listOf("epoch", "serviceMicros", "nativeMicros", "serviceMicrosP50", "serviceMicrosP99",
            "nativeMicrosP50", "nativeMicrosP99", "simTicks", "nativeCalls", "hits", "misses", "hitRate",
            "governorLevel", "backend", "snapshotEpoch", "interestCount")) {
            assertTrue(json.has(name), name)
        }
        assertEquals("network-tick", json["finalInputSource"].asString)
        assertEquals("Compare", json["backend"].asString)
        assertEquals(1, json["fallbacks"].asJsonObject["unknown-entity"].asInt)
        val compare = json["compare"].asJsonObject
        for (metric in listOf("local", "localJvm", "remote", "remoteJvm")) {
            for (h in PredictionCompare.HORIZONS) {
                val entry = compare[metric].asJsonObject["t$h"].asJsonObject
                for (field in listOf("p50", "p95", "max", "count")) assertTrue(entry.has(field), "$metric.t$h.$field")
            }
        }
        assertEquals(0.0, compare["local"].asJsonObject["t10"].asJsonObject["p95"].asDouble)
    }

    private fun line(ticks: Int, offset: Double): Trajectory = Trajectory.of(
        TrajectorySource.NATIVE, offset, 64.0, 0.0,
        FloatArray(ticks + 1) { (it + offset).toFloat() }, FloatArray(ticks + 1) { 64f }, FloatArray(ticks + 1),
    )
}
