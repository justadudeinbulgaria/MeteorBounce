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
package net.ccbluex.liquidbounce.config

/**
 * Turns a burst of change requests into one save, [quietMs] after the last request. [poll] runs the
 * save when it is due; call it from the thread that may save. A request that arrives while a save
 * runs leads to one more save.
 */
class SaveCoalescer(private val quietMs: Long, private val save: () -> Unit) {

    /** When the pending save is due; 0 when nothing is pending */
    @Volatile
    private var dueAtMs = 0L

    fun request(nowMs: Long = System.currentTimeMillis()) {
        dueAtMs = nowMs + quietMs
    }

    fun poll(nowMs: Long = System.currentTimeMillis()) {
        val due = dueAtMs
        if (due != 0L && nowMs >= due) {
            dueAtMs = 0L
            save()
        }
    }

    /** Saves a pending change now */
    fun flush() {
        if (dueAtMs != 0L) {
            dueAtMs = 0L
            save()
        }
    }
}
