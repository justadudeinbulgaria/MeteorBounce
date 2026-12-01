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

/**
 * Pure-Kotlin performance statistics for platforms without the native library. It used to report
 * fixed numbers (60 FPS, 20 TPS, 30 ms ping) regardless of what the game was doing.
 *
 * Definitions match the native NativePerformanceHud, so both backends show the same numbers:
 * jitter is the standard deviation, a stutter is a frame slower than both 33.3 ms and twice the
 * average (counted once 10 frames exist), TPS is clamped to 0..20, and no data reads as zero.
 */
internal class FallbackPerformanceStats(private val capacity: Int = 240) {
    private val frameMs = DoubleArray(capacity)
    private val tps = FloatArray(capacity)
    private val pingMs = DoubleArray(capacity)
    private var frameCount = 0
    private var frameHead = 0
    private var networkCount = 0
    private var networkHead = 0
    private var stutters = 0
    private var frameSum = 0.0

    @Synchronized
    fun pushFrame(deltaMs: Double) {
        if (!deltaMs.isFinite() || deltaMs <= 0.0) return
        // Running sum: the oldest sample drops out once the ring is full
        if (frameCount == capacity) frameSum -= frameMs[frameHead]
        frameSum += deltaMs
        frameMs[frameHead] = deltaMs
        frameHead = (frameHead + 1) % capacity
        if (frameCount < capacity) frameCount++

        if (frameCount > 10 && deltaMs > maxOf(STUTTER_MS, frameSum / frameCount * 2.0)) stutters++
    }

    @Synchronized
    fun pushNetwork(tickRate: Float, ping: Double) {
        if (!tickRate.isFinite() || !ping.isFinite()) return
        tps[networkHead] = tickRate.coerceIn(0f, 20f)
        pingMs[networkHead] = ping
        networkHead = (networkHead + 1) % capacity
        if (networkCount < capacity) networkCount++
    }

    /** Last [count] entries of a ring buffer, oldest first. */
    private fun recentDoubles(buffer: DoubleArray, head: Int, size: Int, count: Int) =
        DoubleArray(minOf(count, size)) { i -> buffer[(head - minOf(count, size) + i + capacity) % capacity] }

    private fun DoubleArray.standardDeviation(): Double {
        if (isEmpty()) return 0.0
        val mean = average()
        return kotlin.math.sqrt(sumOf { (it - mean) * (it - mean) } / size)
    }

    private fun fpsAtPercentile(sortedFrameMs: DoubleArray, percentile: Double): Double {
        if (sortedFrameMs.isEmpty()) return 0.0
        // Round up: with 100 frames the slowest 1% is the single worst frame, which rounding down missed
        val index = kotlin.math.ceil((sortedFrameMs.size - 1) * percentile).toInt().coerceIn(0, sortedFrameMs.lastIndex)
        return 1000.0 / sortedFrameMs[index]
    }

    @Synchronized
    fun stats(frametimeOut: FloatArray, tpsOut: FloatArray): NativeImGuiEngine.PerformanceStats {
        val frames = recentDoubles(frameMs, frameHead, frameCount, capacity)
        val sorted = frames.sortedArray()
        val meanFrame = frames.average().takeIf { it.isFinite() && it > 0 }

        val network = recentDoubles(pingMs, networkHead, networkCount, capacity)
        val tickRates = DoubleArray(minOf(capacity, networkCount)) { i ->
            tps[(networkHead - network.size + i + capacity) % capacity].toDouble()
        }

        recentDoubles(frameMs, frameHead, frameCount, frametimeOut.size).let { recent ->
            frametimeOut.fill(0f)
            recent.forEachIndexed { i, v -> frametimeOut[frametimeOut.size - recent.size + i] = v.toFloat() }
        }
        tpsOut.fill(0f)
        tickRates.takeLast(tpsOut.size).forEachIndexed { i, v ->
            tpsOut[tpsOut.size - minOf(tpsOut.size, tickRates.size) + i] = v.toFloat()
        }

        return NativeImGuiEngine.PerformanceStats(
            currentFps = frames.lastOrNull()?.let { 1000.0 / it } ?: 0.0,
            avgFps = meanFrame?.let { 1000.0 / it } ?: 0.0,
            // Slowest 1% / 0.1% of frames
            onePercentLowFps = fpsAtPercentile(sorted, 0.99),
            pointOnePercentLowFps = fpsAtPercentile(sorted, 0.999),
            jitterMs = frames.standardDeviation(),
            stutterCount = stutters,
            currentTps = tickRates.lastOrNull()?.toFloat() ?: 0f,
            avgTps = tickRates.average().takeIf { it.isFinite() }?.toFloat() ?: 0f,
            currentPingMs = network.lastOrNull() ?: 0.0,
            avgPingMs = network.average().takeIf { it.isFinite() } ?: 0.0,
            pingJitterMs = network.standardDeviation(),
            frametimeSamples = frametimeOut,
            tpsSamples = tpsOut
        )
    }

    private companion object {
        /** A frame slower than 30 FPS always counts as a stutter (when it is also 2x the average). */
        const val STUTTER_MS = 33.33
    }
}
