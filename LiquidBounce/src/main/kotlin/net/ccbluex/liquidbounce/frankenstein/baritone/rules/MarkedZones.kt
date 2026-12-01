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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess

/**
 * Zones marked by triggers (around a threat or where you stand): kept in memory for [ttlMs], one
 * per source (a newer mark around the same player replaces the old one), never saved to a profile.
 */
class MarkedZones(private val ttlMs: Long) {

    private class Mark(val zone: Zone, val atMs: Long, val markTtlMs: Long)

    private val marks = LinkedHashMap<String, Mark>()

    @Synchronized
    fun mark(source: String, zone: Zone, nowMs: Long, customTtlMs: Long = ttlMs) {
        marks.remove(source)
        marks[source] = Mark(zone, nowMs, customTtlMs)
    }

    @Synchronized
    fun active(nowMs: Long): List<Zone> {
        marks.values.removeIf { nowMs - it.atMs >= it.markTtlMs }
        return marks.values.map { it.zone }
    }

    @Synchronized
    fun clear() = marks.clear()
}

/** Whether time without moving counts as being stuck */
object Progress {
    /** Only while Baritone works towards somewhere: not while paused, following someone who stands still, or farming */
    fun counts(process: BaritoneProcess, paused: Boolean): Boolean =
        !paused && process != BaritoneProcess.IDLE && process != BaritoneProcess.FOLLOW && process != BaritoneProcess.FARM
}
