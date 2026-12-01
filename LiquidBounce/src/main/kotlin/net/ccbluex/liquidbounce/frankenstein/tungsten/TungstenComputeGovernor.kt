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

data class ComputeBudget(
    val mppiSamples: Int,
    val horizonTicks: Int,
    val plannerSliceMs: Float,
    val allowGpuDispatch: Boolean,
    val throttleBannerActive: Boolean,
    val unthrottledDegradedWarning: Boolean,
)

/**
 * Closed-loop frame-time governor balancing client rendering vs Unified `TungstenEngine` physics
 * simulation across both Boosted (throttled render) and Unthrottled (high-FPS render) modes.
 */
@Suppress("MagicNumber")
object TungstenComputeGovernor {

    private const val GPU_HEADROOM_FRACTION = 0.70

    fun decideBudget(
        automationActive: Boolean,
        throttleEnabled: Boolean,
        p95FrameMs: Double,
        minFpsTarget: Int,
        metalAvailable: Boolean,
    ): ComputeBudget {
        if (!automationActive) {
            return ComputeBudget(
                mppiSamples = 256,
                horizonTicks = 16,
                plannerSliceMs = 2.0f,
                allowGpuDispatch = false,
                throttleBannerActive = false,
                unthrottledDegradedWarning = !throttleEnabled,
            )
        }

        if (throttleEnabled) {
            return ComputeBudget(
                mppiSamples = if (metalAvailable) 2048 else 1024,
                horizonTicks = 24,
                plannerSliceMs = 10.0f,
                allowGpuDispatch = metalAvailable,
                throttleBannerActive = true,
                unthrottledDegradedWarning = false,
            )
        }

        // Unthrottled mode: protect high-FPS frame pacing!
        // If GPU frame p95 exceeds 70% of target frame budget, route MPPI rollouts to C++20 SIMD
        // threads (where 16 noiseless analytical anchors inside 512x24 samples preserve parkour fidelity).
        val clampedFps = minFpsTarget.coerceIn(30, 360)
        val frameBudgetMs = 1000.0 / clampedFps.toDouble()
        val gpuBusy = p95FrameMs > GPU_HEADROOM_FRACTION * frameBudgetMs
        return if (gpuBusy || !metalAvailable) {
            ComputeBudget(
                mppiSamples = 512,
                horizonTicks = 24,
                plannerSliceMs = 2.0f,
                allowGpuDispatch = false,
                throttleBannerActive = false,
                unthrottledDegradedWarning = true,
            )
        } else {
            ComputeBudget(
                mppiSamples = 1024,
                horizonTicks = 24,
                plannerSliceMs = 4.0f,
                allowGpuDispatch = true,
                throttleBannerActive = false,
                unthrottledDegradedWarning = true,
            )
        }
    }

    fun computeP95FrameMs(samples: FloatArray, fallbackMs: Double): Double {
        if (samples.isEmpty()) return fallbackMs.coerceAtLeast(0.1)
        val valid = ArrayList<Float>(samples.size)
        for (s in samples) {
            if (s.isFinite() && s > 0.05f) valid.add(s)
        }
        if (valid.isEmpty()) return fallbackMs.coerceAtLeast(0.1)
        valid.sort()
        val idx = ((valid.size - 1) * 0.95).toInt().coerceIn(0, valid.lastIndex)
        return valid[idx].toDouble()
    }
}
