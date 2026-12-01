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

package net.ccbluex.liquidbounce.frankenstein.baritone

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * One queued task: a `.baritone` subcommand line such as "goto 100 64 200", so the queue, the
 * bridge API and chat share one grammar.
 */
data class BaritoneTask(val command: String)

/**
 * Ordered Baritone tasks run one after another. Pure state: [start] and [onFinished] say which
 * task to run next and the caller runs it.
 */
class BaritoneTaskQueue {

    enum class FailurePolicy { STOP, SKIP }

    var failurePolicy = FailurePolicy.STOP

    /** Called after the list of tasks changed, so it can be saved */
    var onChange: () -> Unit = {}

    private val entries = ArrayList<BaritoneTask>()

    val tasks: List<BaritoneTask>
        @Synchronized get() = entries.toList()

    /** Index of the running task, null when the queue is not running. */
    @Volatile
    var currentIndex: Int? = null
        private set

    val isRunning: Boolean
        get() = currentIndex != null

    @Synchronized
    fun add(task: BaritoneTask) {
        entries += task
        onChange()
    }

    /** Replaces the tasks without starting them (restoring a saved queue) */
    @Synchronized
    fun restore(tasks: List<BaritoneTask>) {
        entries.clear()
        entries += tasks
        currentIndex = null
    }

    @Synchronized
    fun remove(index: Int) {
        if (index !in entries.indices) return
        entries.removeAt(index)
        onChange()
        val current = currentIndex ?: return
        currentIndex = when {
            index == current -> null
            index < current -> current - 1
            else -> current
        }
    }

    @Synchronized
    fun move(from: Int, to: Int) {
        if (from !in entries.indices || to !in entries.indices || from == to) return
        val current = currentIndex?.let { entries[it] }
        entries.add(to, entries.removeAt(from))
        if (current != null) currentIndex = entries.indexOfFirst { it === current }
        onChange()
    }

    @Synchronized
    fun clear() {
        entries.clear()
        currentIndex = null
        onChange()
    }

    @Synchronized
    fun start(): BaritoneTask? {
        if (entries.isEmpty()) return null
        currentIndex = 0
        return entries[0]
    }

    /** The running task ended; returns the next one to run, or null when the queue is done. */
    @Synchronized
    fun onFinished(success: Boolean): BaritoneTask? {
        val current = currentIndex ?: return null
        if (!success && failurePolicy == FailurePolicy.STOP) {
            currentIndex = null
            return null
        }
        val next = current + 1
        if (next >= entries.size) {
            currentIndex = null
            return null
        }
        currentIndex = next
        return entries[next]
    }

    @Synchronized
    fun stop() {
        currentIndex = null
    }

    companion object {
        private val gson = Gson()
        private val listType = object : TypeToken<List<String>>() {}.type

        fun encode(tasks: List<BaritoneTask>): String = gson.toJson(tasks.map { it.command })

        fun decode(text: String): List<BaritoneTask> {
            if (text.isBlank()) return emptyList()
            return runCatching { gson.fromJson<List<String>>(text, listType) }.getOrNull().orEmpty()
                .map(::BaritoneTask)
        }
    }
}
