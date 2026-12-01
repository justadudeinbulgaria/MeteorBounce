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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenPredictionNative
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention

/**
 * The engine-level prediction API (spec §4). All logic lives in [PredictionEngine]; this object binds it to the game
 * and keeps the epoch and input capture listeners registered from startup on.
 */
internal object TungstenPredictionService : EventListener {

    init {
        @Suppress("UNUSED_EXPRESSION")
        PredictionEpoch
        @Suppress("UNUSED_EXPRESSION")
        PredictionInputTracker
    }

    private val engine = PredictionEngine(
        GamePredictionWorld, GameJvmPrediction, PredictionEpoch,
        PredictionTuning(
            tickBudgetMicros = { TungstenPredictionSettings.tickBudgetMicros },
            compareSampleEvery = { TungstenPredictionSettings.compareSampleEvery },
        ),
    ) {
        TungstenPredictionSettings.backend
    }

    init {
        // Snapshot B right after FINAL_INPUT capture, for the SprintEvent capture and the network-tick fallback alike.
        PredictionInputTracker.capture.listener = { engine.publishSnapshot() }
        PredictionInputTracker.postMoveListener = PostMoveListener { engine.compare.onPostMove(it.epoch, it.pos) }
    }

    val stats: PredictionStats get() = engine.stats

    /**
     * Right after the epoch bump: closes the previous tick's ledger and republishes the position table off-thread
     * queries read.
     */
    @Suppress("unused")
    private val positionHandler = handler<GameTickEvent>(priority = (PredictionEpoch.EPOCH_PRIORITY - 1).toShort()) {
        engine.publishPositions()
    }

    /** Snapshot A (spec §5.4), after every rotation handler has run. */
    @Suppress("unused")
    private val snapshotAHandler = handler<RotationUpdateEvent>(priority = EventPriorityConvention.READ_FINAL_STATE) {
        engine.publishSnapshot()
    }

    fun local(
        phase: PredictionPhase,
        horizon: Int,
        plan: ControlPlan = ControlPlan.Observed,
        ov: SimOverrides = SimOverrides.NONE,
    ): Trajectory = engine.local(phase, horizon, plan, ov)

    fun entity(id: Int, horizon: Int, model: EntityModel = EntityModel.AUTO): Trajectory =
        engine.entity(id, horizon, model)

    fun entities(ids: IntArray, horizon: Int): Array<Trajectory> = engine.entities(ids, horizon)

    fun ensemble(id: Int, horizon: Int, k: Int = TungstenPredictionNative.MAX_HYP_K): Ensemble =
        engine.ensemble(id, horizon, k)

    fun candidates(
        start: StartRef,
        plans: List<ControlPlan>,
        horizon: Int,
        ov: SimOverrides = SimOverrides.NONE,
    ): Array<CandidateSummary> = engine.candidates(start, plans, horizon, ov)

    fun landing(start: StartRef, plan: ControlPlan, maxTicks: Int): Landing = engine.landing(start, plan, maxTicks)

    fun declareInterest(
        subject: Subject,
        horizon: Int,
        minHorizon: Int = horizon,
        phase: PredictionPhase = PredictionPhase.PRE_TICK,
        priority: InterestPriority = InterestPriority.NORMAL,
        ttlTicks: Int = 20,
    ) = engine.declareInterest(PredictionInterest(subject, horizon, minHorizon, phase, priority, ttlTicks))

    fun snapshot(): PredictionSnapshot = engine.snapshot()

    /** Game thread (REST status and HUD). */
    fun telemetry(): PredictionTelemetrySnapshot = engine.telemetry(PredictionInputTracker.finalInputSource)
}
