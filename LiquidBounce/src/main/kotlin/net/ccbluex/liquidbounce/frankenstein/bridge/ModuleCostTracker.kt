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

package net.ccbluex.liquidbounce.frankenstein.bridge

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.LongAdder

/**
 * CPU time spent inside each sandboxed Meteor/Wurst module's event handlers. The transmuters already
 * call listeners one at a time, so timing them there costs two clock reads per call.
 *
 * [snapshot] reports milliseconds of handler time per second of wall time over the last window, so
 * a module that eats frame time shows up regardless of how often its events fire.
 */
object ModuleCostTracker {

    private const val WINDOW_NS = 5_000_000_000L

    data class Cost(val module: String, val msPerSecond: Double, val calls: Long)

    /** Forgets all samples and starts a new window (tests). */
    @Synchronized
    internal fun reset() {
        current.clear()
        lastSnapshot = emptyList()
        windowStart = clock()
    }

    private class Accumulator {
        val nanos = LongAdder()
        val calls = LongAdder()
    }

    private val current = ConcurrentHashMap<String, Accumulator>()

    /** Replaceable for tests. */
    internal var clock: () -> Long = System::nanoTime

    @Volatile
    private var windowStart = clock()

    @Volatile
    private var lastSnapshot: List<Cost> = emptyList()

    fun record(module: String, nanos: Long) {
        val accumulator = current.computeIfAbsent(module) { Accumulator() }
        accumulator.nanos.add(nanos)
        accumulator.calls.increment()
    }

    /** Most expensive modules first, over the last completed window of about 5 seconds. */
    @Synchronized
    fun snapshot(limit: Int = 15): List<Cost> {
        val now = clock()
        val elapsed = now - windowStart
        if (elapsed >= WINDOW_NS) {
            val seconds = elapsed / 1e9
            lastSnapshot = current.map { (module, acc) ->
                Cost(module, acc.nanos.sumThenReset() / 1e6 / seconds, acc.calls.sumThenReset())
            }.filter { it.calls > 0 }.sortedByDescending { it.msPerSecond }
            windowStart = now
        }
        return lastSnapshot.take(limit)
    }
}
