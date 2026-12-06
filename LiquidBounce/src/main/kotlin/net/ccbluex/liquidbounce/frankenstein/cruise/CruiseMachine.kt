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
package net.ccbluex.liquidbounce.frankenstein.cruise

/**
 * Who has the view and the controls during a trip.
 *
 * @property holdsView true while the mouse moves the cruise camera instead of the body.
 */
internal enum class CruisePhase(val holdsView: Boolean) {
    /** No cruise: nothing drives, Cruise is switched off or another feature owns the camera. */
    OFF(false),

    /** A task drives and the mouse moves the cruise camera. */
    ENGAGED(true),

    /** The task is paused: the user has the controls until it resumes. */
    PAUSED(false),

    /** Between two legs of one trip: the view is kept for up to [CruiseMachine.HOLD_MS]. */
    HOLDING(true),

    /** Disengaged in the air: the view is kept until the elytra pilot has landed. */
    LANDING(true),

    /** Disengaged: the user has the controls even if the stopped task still reports active. */
    STOPPED(false),
}

/**
 * What [CruiseMachine.next] reads on one tick.
 *
 * @property enabled the Cruise setting.
 * @property blockedBy the feature that owns the camera (FreeLook, FreeCam), or null.
 * @property driving an automation is active.
 * @property paused that automation is paused.
 * @property elytraActive the elytra pilot is still steering; false once it waits on the ground.
 * @property legPending the trip has another leg after the one that just ended.
 * @property disengage the user asked to disengage on this tick.
 * @property phaseMs time already spent in the current phase.
 */
internal data class CruiseInputs(
    val enabled: Boolean,
    val blockedBy: String?,
    val driving: Boolean,
    val paused: Boolean,
    val elytraActive: Boolean,
    val legPending: Boolean,
    val disengage: Boolean,
    val phaseMs: Long,
    val newTaskStarted: Boolean = false,
)

/** The cruise phase machine. Pure: it decides, the controller acts. */
internal object CruiseMachine {
    /** Longest wait for the next leg of a trip, and longest time a stop is trusted over a task that stays active. */
    const val HOLD_MS = 3000L

    /** The phase for this tick. The first matching rule wins. */
    fun next(phase: CruisePhase, i: CruiseInputs): CruisePhase = when {
        !i.enabled || i.blockedBy != null -> CruisePhase.OFF
        i.disengage && phase != CruisePhase.OFF -> if (i.elytraActive) CruisePhase.LANDING else CruisePhase.STOPPED
        phase == CruisePhase.LANDING -> landing(i)
        phase == CruisePhase.STOPPED && i.driving && i.phaseMs <= HOLD_MS && !i.newTaskStarted -> CruisePhase.STOPPED
        else -> following(phase, i)
    }

    /** Whether eating may go on without pausing the trip: only while cruise has the trip. */
    fun suppressesEatPause(enabled: Boolean, phase: CruisePhase): Boolean =
        enabled && phase != CruisePhase.OFF && phase != CruisePhase.STOPPED

    /**
     * Whether cruise takes the trip on this tick: the user still has it, and [next] will take it when it runs.
     * That is a task while cruise is off, and a stopped task that has outlived the cap ([phaseMs] is the
     * value [next] gets) or been replaced by a brand-new task ([newTaskStarted]). The eat pause is decided
     * earlier in the tick than the phase, so without this a task that starts or is taken back in the middle
     * of a bite is paused for a tick.
     */
    fun engagesThisTick(
        enabled: Boolean,
        blocked: Boolean,
        driving: Boolean,
        phase: CruisePhase,
        phaseMs: Long,
        newTaskStarted: Boolean = false,
    ): Boolean {
        if (!enabled || blocked || !driving) return false
        return phase == CruisePhase.OFF || (phase == CruisePhase.STOPPED && (phaseMs > HOLD_MS || newTaskStarted))
    }

    /**
     * Whether a hand-back may write the cruise angles into the body: only when the user gets the controls.
     * Never while an automation still steers the body (Cruise, FreeLook or FreeCam switched mid-trip).
     */
    fun handBackWrites(phase: CruisePhase, driving: Boolean): Boolean = when (phase) {
        CruisePhase.PAUSED, CruisePhase.STOPPED -> true
        CruisePhase.OFF -> !driving
        else -> false
    }

    /**
     * Whether a cruise that goes off from [phase] ends its trip for good: after a disengage, which ends
     * the whole trip. A task that follows within the trip's gap is then a new trip.
     */
    fun endsTrip(phase: CruisePhase): Boolean = phase == CruisePhase.STOPPED || phase == CruisePhase.LANDING

    /** After a disengage in the air: keep the view until the pilot is down, then stop. */
    private fun landing(i: CruiseInputs): CruisePhase = when {
        i.elytraActive -> CruisePhase.LANDING
        i.driving -> CruisePhase.STOPPED
        else -> CruisePhase.OFF
    }

    /** Follows the task: hold between legs, hand the controls back on a pause, engage otherwise. */
    private fun following(phase: CruisePhase, i: CruiseInputs): CruisePhase = when {
        !i.driving -> if (holdsForNextLeg(phase, i)) CruisePhase.HOLDING else CruisePhase.OFF
        i.paused && !i.elytraActive -> CruisePhase.PAUSED
        else -> CruisePhase.ENGAGED
    }

    private fun holdsForNextLeg(phase: CruisePhase, i: CruiseInputs): Boolean = i.legPending &&
        (phase == CruisePhase.ENGAGED || phase == CruisePhase.HOLDING && i.phaseMs <= HOLD_MS)
}
