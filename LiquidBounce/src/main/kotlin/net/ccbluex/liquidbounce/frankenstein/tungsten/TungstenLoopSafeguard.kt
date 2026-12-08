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
package net.ccbluex.liquidbounce.frankenstein.tungsten

/**
 * Immutable health snapshot of [TungstenLoopSafeguard], surfaced via REST/MCP telemetry and `.mb smart`.
 */
data class TungstenSafeguardSnapshot(
    val tripped: Boolean,
    val consecutiveFailures: Int,
    val totalTrips: Int,
    val lastFailureReason: String?,
    val lastFailureAtMs: Long,
    val circuitRemainingTicks: Int,
)

/**
 * Pure, deterministic, thread-safe fail-safe watchdog & auto-recovering circuit breaker for
 * [TungstenEngine]'s main tick loop and [TungstenExecutor]'s synthetic input handlers.
 *
 * Guarantees:
 * - Any `NaN` / `Infinite` player or output kinematics are rejected before reaching Minecraft inputs.
 * - If [TungstenEngine]'s main loop fails to stamp a healthy heartbeat for more than
 *   [MAX_STALE_INPUT_TICKS] (`2`) ticks while synthetic overrides are active, [isStale] triggers
 *   immediate fail-safe cleanup so movement/aim/mining keys can never stick.
 * - After [FAILURE_TRIP_THRESHOLD] (`3`) consecutive loop failures (or immediately on `fatal = true`),
 *   the circuit breaker opens for [CIRCUIT_OPEN_TICKS] (`100` ticks = 5.0s) and then half-opens cleanly
 *   on the next tick, auto-recovering once a healthy tick succeeds or on [reset].
 */
internal class TungstenLoopSafeguard {

    companion object {
        const val MAX_STALE_INPUT_TICKS = 2
        const val FAILURE_TRIP_THRESHOLD = 3
        const val CIRCUIT_OPEN_TICKS = 100

        @Suppress("LongParameterList")
        fun isFiniteKinematics(
            x: Double,
            y: Double,
            z: Double,
            vx: Double,
            vy: Double,
            vz: Double,
            yaw: Float,
            pitch: Float,
        ): Boolean = x.isFinite() &&
            y.isFinite() &&
            z.isFinite() &&
            vx.isFinite() &&
            vy.isFinite() &&
            vz.isFinite() &&
            yaw.isFinite() &&
            pitch.isFinite()

        fun isFiniteControl(yawDelta: Float, pitchDelta: Float): Boolean =
            yawDelta.isFinite() && pitchDelta.isFinite()
    }

    private var lastHealthyTick: Long = Long.MIN_VALUE
    private var consecutiveFailures: Int = 0
    private var totalTrips: Int = 0
    private var lastFailureReason: String? = null
    private var lastFailureAtMs: Long = 0L
    private var circuitOpenUntilTick: Long = Long.MIN_VALUE
    private var tripped: Boolean = false

    val isTripped: Boolean
        @Synchronized get() = tripped

    @Suppress("LongParameterList")
    fun isFiniteKinematics(
        x: Double,
        y: Double,
        z: Double,
        vx: Double,
        vy: Double,
        vz: Double,
        yaw: Float,
        pitch: Float,
    ): Boolean = Companion.isFiniteKinematics(
        x = x,
        y = y,
        z = z,
        vx = vx,
        vy = vy,
        vz = vz,
        yaw = yaw,
        pitch = pitch,
    )

    @Synchronized
    fun recordHealthyTick(tick: Long) {
        lastHealthyTick = tick
        consecutiveFailures = 0
        tripped = false
        circuitOpenUntilTick = Long.MIN_VALUE
    }

    /**
     * Returns `true` when synthetic overrides are active and the main loop heartbeat is older than
     * [MAX_STALE_INPUT_TICKS] ticks. Handles same-dimension respawn tick-clock regressions gracefully.
     */
    @Synchronized
    fun isStale(currentTick: Long, hasActiveOverride: Boolean = true): Boolean {
        reconcileClockRegression(currentTick)
        if (!hasActiveOverride || lastHealthyTick == Long.MIN_VALUE) return false
        return currentTick - lastHealthyTick > MAX_STALE_INPUT_TICKS
    }

    /**
     * Records a main-loop or watchdog failure. Opens the circuit breaker for [CIRCUIT_OPEN_TICKS] ticks
     * once [consecutiveFailures] reaches [FAILURE_TRIP_THRESHOLD] or immediately when [fatal] is `true`.
     *
     * @return `true` only on the initial transition into the tripped state (for single-shot user notification).
     */
    @Synchronized
    fun onLoopFailure(
        reason: String,
        currentTick: Long,
        nowMs: Long = System.currentTimeMillis(),
        fatal: Boolean = false,
    ): Boolean {
        reconcileClockRegression(currentTick)
        consecutiveFailures++
        totalTrips++
        lastFailureReason = reason
        lastFailureAtMs = nowMs
        if (fatal || consecutiveFailures >= FAILURE_TRIP_THRESHOLD) {
            val newlyTripped = !tripped
            tripped = true
            circuitOpenUntilTick = currentTick + CIRCUIT_OPEN_TICKS
            return newlyTripped
        }
        return false
    }

    /**
     * Returns `false` while the circuit breaker is open, and half-opens cleanly once
     * `currentTick >= circuitOpenUntilTick`. Clamps stale deadlines after same-dimension respawn.
     */
    @Synchronized
    fun canAttemptTick(currentTick: Long): Boolean {
        reconcileClockRegression(currentTick)
        if (!tripped) return true
        return currentTick >= circuitOpenUntilTick
    }

    @Synchronized
    fun snapshot(currentTick: Long): TungstenSafeguardSnapshot {
        reconcileClockRegression(currentTick)
        val remaining = if (tripped && circuitOpenUntilTick > currentTick) {
            (circuitOpenUntilTick - currentTick).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } else {
            0
        }
        return TungstenSafeguardSnapshot(
            tripped = tripped,
            consecutiveFailures = consecutiveFailures,
            totalTrips = totalTrips,
            lastFailureReason = lastFailureReason,
            lastFailureAtMs = lastFailureAtMs,
            circuitRemainingTicks = remaining,
        )
    }

    /**
     * Same-dimension respawn resets `player.tickCount` to `0`; clamp stale future timestamps so
     * neither the stale watchdog nor the 100-tick circuit breaker can ever stay trapped.
     */
    private fun reconcileClockRegression(currentTick: Long) {
        if (lastHealthyTick != Long.MIN_VALUE && currentTick < lastHealthyTick) {
            lastHealthyTick = currentTick
        }
        if (tripped && circuitOpenUntilTick != Long.MIN_VALUE &&
            circuitOpenUntilTick > currentTick &&
            circuitOpenUntilTick - currentTick > CIRCUIT_OPEN_TICKS
        ) {
            circuitOpenUntilTick = currentTick + CIRCUIT_OPEN_TICKS
        }
    }

    @Synchronized
    fun reset() {
        lastHealthyTick = Long.MIN_VALUE
        consecutiveFailures = 0
        totalTrips = 0
        lastFailureReason = null
        lastFailureAtMs = 0L
        circuitOpenUntilTick = Long.MIN_VALUE
        tripped = false
    }
}
