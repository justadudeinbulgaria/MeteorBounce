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

import kotlin.math.sqrt

/**
 * The trip counters. In a [TripSample] they are the raw cumulative values of their sources; in a
 * [TripView] they are the totals of the trip.
 */
internal data class TripCounters(
    val rockets: Int = 0,
    val replans: Int = 0,
    val blocksBroken: Int = 0,
    val blocksPlaced: Int = 0,
    val lagbacks: Int = 0,
    val groundContacts: Int = 0,
)

/**
 * One reading of the trip. It must be taken exactly once per client tick while a task drives: the
 * speed is derived from the step per tick.
 *
 * @property remaining blocks left to the goal, when the driver knows it.
 * @property etaTicks the driver's own estimate of the ticks left, when it has one.
 */
internal data class TripSample(
    val nowMs: Long,
    val x: Double,
    val y: Double,
    val z: Double,
    val paused: Boolean,
    val remaining: Double?,
    val etaTicks: Int?,
    val counters: TripCounters,
)

/**
 * What the Cruise card shows.
 *
 * @property speed smoothed speed in blocks per second.
 * @property progress share of the way done, 0 to 1, when the remaining distance is known.
 */
internal data class TripView(
    val cruisedMs: Long,
    val pausedMs: Long,
    val travelled: Double,
    val speed: Double,
    val averageSpeed: Double,
    val remaining: Double?,
    val timeLeftSeconds: Int?,
    val progress: Float?,
    val pauses: Int,
    val counters: TripCounters,
)

/**
 * Adds up one trip from per-tick samples. A trip spans chained tasks: a task that begins at most
 * [GAP_MS] after the previous one ended, with the same owner, continues the running totals. A trip
 * the user disengaged from is over: nothing continues it.
 */
internal class CruiseTrip {
    private var owner: String? = null
    private var endedAtMs: Long? = null
    private var previous: TripSample? = null
    private var cruisedMs = 0L
    private var pausedMs = 0L
    private var travelled = 0.0
    private var speed = 0.0
    private var speedSeeded = false
    private var pauses = 0
    private var totals = TripCounters()
    private var remaining: Double? = null
    private var etaTicks: Int? = null

    /**
     * Starts a task. The trip goes on when the previous task ended at most [GAP_MS] ago and had the
     * same [owner]; otherwise everything starts from zero. Either way the next sample is only the baseline.
     * Returns whether the trip goes on.
     */
    fun begin(owner: String?, nowMs: Long): Boolean {
        val ended = endedAtMs
        val continues = ended != null && nowMs - ended in 0..GAP_MS && owner == this.owner
        if (!continues) {
            reset()
        }
        this.owner = owner
        endedAtMs = null
        previous = null
        return continues
    }

    /**
     * Ends the running task; the totals stay readable. [begin] can continue them, unless the trip is
     * over for good ([final]: the user disengaged): then the next task starts from zero however soon it comes.
     */
    fun end(nowMs: Long, final: Boolean = false) {
        endedAtMs = nowMs.takeUnless { final }
        previous = null
    }

    fun sample(s: TripSample) {
        val last = previous
        previous = s
        remaining = s.remaining
        etaTicks = s.etaTicks
        if (last == null) {
            return
        }
        totals = fold(totals, last.counters, s.counters)
        val dt = (s.nowMs - last.nowMs).coerceAtLeast(0L)
        if (s.paused) {
            pausedMs += dt
            if (!last.paused) {
                pauses++
            }
        } else {
            cruisedMs += dt
            cruiseStep(last, s)
        }
    }

    fun view(): TripView {
        val left = remaining
        val seconds = cruisedMs / MS_PER_SECOND
        val total = travelled + (left ?: 0.0)
        return TripView(
            cruisedMs = cruisedMs,
            pausedMs = pausedMs,
            travelled = travelled,
            speed = speed,
            averageSpeed = if (seconds > 0.0) travelled / seconds else 0.0,
            remaining = left,
            timeLeftSeconds = timeLeftSeconds(etaTicks, left, speed),
            progress = if (left != null && total > 0.0) (travelled / total).toFloat().coerceIn(0f, 1f) else null,
            pauses = pauses,
            counters = totals,
        )
    }

    /**
     * Distance and speed of one unpaused step. A step over [MAX_STEP] is a teleport: it counts for neither.
     *
     * The speed reading is the step of one tick times the tick rate, not the step over the wall-clock
     * time between the two samples: after a frame hitch the catch-up ticks run a few milliseconds
     * apart (or in the same one), and a normal step over such a gap would read as a huge speed.
     */
    private fun cruiseStep(last: TripSample, s: TripSample) {
        val dx = s.x - last.x
        val dy = s.y - last.y
        val dz = s.z - last.z
        val step = sqrt(dx * dx + dy * dy + dz * dz)
        // A NaN step fails this comparison too, so it can reach neither total.
        if (!(step <= MAX_STEP)) {
            return
        }
        travelled += step
        val instant = step * TICKS_PER_SECOND
        speed = if (speedSeeded) speed + SPEED_ALPHA * (instant - speed) else instant
        speedSeeded = true
    }

    private fun reset() {
        cruisedMs = 0L
        pausedMs = 0L
        travelled = 0.0
        speed = 0.0
        speedSeeded = false
        pauses = 0
        totals = TripCounters()
        remaining = null
        etaTicks = null
    }

    companion object {
        /** Longest gap between two tasks of one trip. */
        const val GAP_MS = 3000L

        /** Weight of a new speed reading in the smoothed speed. */
        const val SPEED_ALPHA = 0.1

        /** Below this speed (blocks per second) no time left is derived from the distance. */
        const val MIN_SPEED = 0.5

        /** A step longer than this many blocks in one sample is a teleport, lagback or dimension change. */
        const val MAX_STEP = 10.0

        private const val MS_PER_SECOND = 1000.0
        private const val TICKS_PER_SECOND = 20

        /** The driver's own ETA when it has one, else distance over speed, else nothing. */
        fun timeLeftSeconds(etaTicks: Int?, remaining: Double?, speed: Double): Int? = when {
            etaTicks != null -> (etaTicks / TICKS_PER_SECOND).coerceAtLeast(0)
            remaining != null && speed >= MIN_SPEED -> (remaining / speed).toInt().coerceAtLeast(0)
            else -> null
        }

        /** Adds the growth of every source since [before] to [total]. */
        private fun fold(total: TripCounters, before: TripCounters, now: TripCounters) = TripCounters(
            rockets = total.rockets + grown(before.rockets, now.rockets),
            replans = total.replans + grown(before.replans, now.replans),
            blocksBroken = total.blocksBroken + grown(before.blocksBroken, now.blocksBroken),
            blocksPlaced = total.blocksPlaced + grown(before.blocksPlaced, now.blocksPlaced),
            lagbacks = total.lagbacks + grown(before.lagbacks, now.lagbacks),
            groundContacts = total.groundContacts + grown(before.groundContacts, now.groundContacts),
        )

        /** A source that went down was reset, so all of its new value is growth. */
        private fun grown(before: Int, now: Int): Int = if (now >= before) now - before else now.coerceAtLeast(0)
    }
}
