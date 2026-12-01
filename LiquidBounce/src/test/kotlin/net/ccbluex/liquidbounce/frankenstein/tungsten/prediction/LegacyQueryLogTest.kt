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
import net.ccbluex.liquidbounce.utils.entity.LegacyJvm
import net.ccbluex.liquidbounce.utils.entity.SimulatedPlayer
import net.ccbluex.liquidbounce.utils.entity.SimulatedPlayerCache
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The live suite reads which source answered each legacy adapter route (KillAura reach, CrystalAura off-thread). */
class LegacyQueryLogTest {

    private class Port(private val f: Fixture) : LegacyPredictionPort {
        override val epochs: EpochView get() = f.epochs
        override fun isGameThread() = f.world.isGameThread()
        override fun local(phase: PredictionPhase, horizon: Int) = f.engine.local(phase, horizon)
        override fun localInput(phase: PredictionPhase) = f.world.localInput(phase)
        override fun entity(id: Int, horizon: Int) = f.engine.entity(id, horizon, EntityModel.GUESSED_INPUT)
        override fun declareInterest(subject: Subject, horizon: Int, phase: PredictionPhase) =
            f.engine.declareInterest(PredictionInterest(subject, horizon, phase = phase))
        override fun snapshot() = f.engine.snapshot()
    }

    private object NoJvm : LegacyJvm {
        val marker = SimulatedPlayerCache(Trajectory.constant(0.0, 0.0, 0.0, 1, "marker"))
        override fun cache(allowNative: Boolean): SimulatedPlayerCache = marker
        override fun continueFrom(state: PlayerPhysicsSnapshot, ticksAdvanced: Int): SimulatedPlayer? = null
    }

    @Test
    fun `game-thread local query is logged with its source and epoch`() = fixture {
        val log = LegacyQueryLog()
        val predictor = LegacyPredictor(Port(this), log)
        epochs.bumpTick(1L)
        predictor.localCache(PredictionPhase.PRE_TICK, NoJvm)
        predictor.localCache(PredictionPhase.PRE_TICK, NoJvm)

        val entry = log.view().getValue("game.local.PRE_TICK")
        assertEquals("NATIVE", entry.source)
        assertFalse(entry.fromSnapshot)
        assertEquals(epochs.epoch, entry.epoch)
        assertEquals(2L, entry.count)
    }

    @Test
    fun `off-thread reads log whether the snapshot served them`() = fixture {
        val log = LegacyQueryLog()
        val predictor = LegacyPredictor(Port(this), log)
        world.gameThread = false
        predictor.localCache(PredictionPhase.FINAL_INPUT, NoJvm)
        val miss = log.view().getValue("offThread.local.FINAL_INPUT")
        assertEquals("JVM", miss.source, "no snapshot entry: today's JVM simulation")
        assertFalse(miss.fromSnapshot)

        world.gameThread = true
        engine.declareInterest(PredictionInterest(Subject.Local, 4, phase = PredictionPhase.FINAL_INPUT))
        engine.publishSnapshot()
        world.gameThread = false
        predictor.localCache(PredictionPhase.FINAL_INPUT, NoJvm)
        val served = log.view()["offThread.local.FINAL_INPUT"]!!
        assertEquals("NATIVE", served.source)
        assertTrue(served.fromSnapshot)
        assertEquals(2L, served.count)
    }
}
