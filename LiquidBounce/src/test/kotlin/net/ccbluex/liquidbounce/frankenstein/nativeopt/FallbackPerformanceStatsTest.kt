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

package net.ccbluex.liquidbounce.frankenstein.nativeopt

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FallbackPerformanceStatsTest {

    @Test
    fun `reports zeros before any sample instead of made-up numbers`() {
        val stats = FallbackPerformanceStats().stats(FloatArray(64), FloatArray(64))
        assertEquals(0.0, stats.currentFps)
        assertEquals(0f, stats.currentTps)
        assertEquals(0.0, stats.currentPingMs)
    }

    @Test
    fun `computes fps, lows and stutters from frame times`() {
        val fallback = FallbackPerformanceStats(capacity = 100)
        repeat(99) { fallback.pushFrame(10.0) }   // 100 fps
        fallback.pushFrame(50.0)                    // one 50 ms hitch

        val stats = fallback.stats(FloatArray(64), FloatArray(64))
        assertEquals(20.0, stats.currentFps, 1e-9)            // last frame was the hitch
        assertEquals(1000.0 / 10.4, stats.avgFps, 1e-9)       // mean frame time 10.4 ms
        // With 100 frames the slowest 1% (and 0.1%) is the single hitch
        assertEquals(20.0, stats.onePercentLowFps, 1e-9)
        assertEquals(20.0, stats.pointOnePercentLowFps, 1e-9)
        assertEquals(1, stats.stutterCount)
        assertEquals(50f, stats.frametimeSamples.last())
    }

    @Test
    fun `ignores invalid samples and tracks network averages`() {
        val fallback = FallbackPerformanceStats()
        fallback.pushFrame(Double.NaN)
        fallback.pushFrame(-1.0)
        fallback.pushNetwork(20f, 40.0)
        fallback.pushNetwork(18f, 60.0)
        fallback.pushNetwork(Float.NaN, 10.0)

        val stats = fallback.stats(FloatArray(64), FloatArray(64))
        assertEquals(0.0, stats.currentFps)
        assertEquals(18f, stats.currentTps)
        assertEquals(19f, stats.avgTps, 1e-6f)
        assertEquals(50.0, stats.avgPingMs, 1e-9)
        assertTrue(stats.tpsSamples.takeLast(2) == listOf(20f, 18f))
    }

    @Test
    fun `running average stays correct after the ring wraps`() {
        val fallback = FallbackPerformanceStats(capacity = 12)
        repeat(30) { fallback.pushFrame(10.0) }   // wraps the 12-slot ring twice
        fallback.pushFrame(50.0)                    // average of the last 12 is 160/12, 50 > 2x that
        repeat(30) { fallback.pushFrame(10.0) }

        val stats = fallback.stats(FloatArray(64), FloatArray(64))
        assertEquals(1, stats.stutterCount)
        assertEquals(100.0, stats.avgFps, 1e-9) // the hitch has dropped out of the window
        assertEquals(0.0, stats.jitterMs, 1e-9)
    }
}
