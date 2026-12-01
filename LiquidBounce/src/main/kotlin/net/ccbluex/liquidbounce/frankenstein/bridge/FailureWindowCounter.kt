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

/**
 * Counts failures per key within a sliding window that restarts after [windowMs] without failures
 * having been counted from its start.
 */
internal class FailureWindowCounter(private val windowMs: Long) {

    private class Window(var start: Long, var count: Int)

    private val windows = ConcurrentHashMap<String, Window>()

    /** Records one failure at [now] and returns how many fell into the key's current window. */
    fun record(key: String, now: Long): Int = windows.compute(key) { _, existing ->
        if (existing == null || now - existing.start > windowMs) Window(now, 1) else existing.apply { count++ }
    }!!.count

    fun reset(key: String) {
        windows.remove(key)
    }
}
