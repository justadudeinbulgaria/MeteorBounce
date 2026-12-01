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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.BaritoneStatusEvent
import net.ccbluex.liquidbounce.event.events.BaritoneTaskEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.utils.client.logger

/**
 * Turns consecutive status snapshots into [BaritoneTaskEvent]s, pushes [BaritoneStatusEvent] to the
 * web UI (at most every [STATUS_INTERVAL_MS]) and runs [BaritoneService.queue].
 */
object BaritoneEvents : EventListener {

    private const val STATUS_INTERVAL_MS = 250L

    const val OWNER_QUEUE = "queue"

    /** Runs one queued `.baritone` subcommand; replaced in tests. */
    internal var runCommand: (String) -> Unit = { CommandManager.execute("baritone $it") }

    private var lastSent: BaritoneStatus? = null
    private var lastSentAt = 0L

    /** Called by [BaritoneService] every tick with the previous and the new snapshot. */
    fun onSnapshot(old: BaritoneStatus, new: BaritoneStatus, now: Long = System.currentTimeMillis()) {
        for (transition in transitions(old, new)) {
            EventManager.callEvent(BaritoneTaskEvent(transition, new))
            driveQueue(transition)
        }

        if (new != lastSent && now - lastSentAt >= STATUS_INTERVAL_MS) {
            lastSent = new
            lastSentAt = now
            EventManager.callEvent(BaritoneStatusEvent(new.view()))
        }
    }

    /** Starts the queue from its first task; false when it is empty. */
    fun startQueue(): Boolean {
        val first = BaritoneService.queue.start() ?: return false
        run(first)
        return true
    }

    private fun driveQueue(transition: BaritoneTransition) {
        val queue = BaritoneService.queue
        if (!queue.isRunning) return
        when (transition) {
            BaritoneTransition.GOAL_REACHED -> queue.onFinished(success = true)?.let(::run)
            BaritoneTransition.FAILED -> queue.onFinished(success = false)?.let(::run)
            BaritoneTransition.CANCELLED -> queue.stop()
            else -> {}
        }
    }

    private fun run(task: BaritoneTask) {
        logger.info("[Baritone] Queue: {}", task.command)
        CommandBaritone.ownerOverride.set(OWNER_QUEUE)
        val ok = runCatching { runCommand(task.command) }
            .onFailure { logger.warn("[Baritone] Queued task '{}' failed: {}", task.command, it.message) }
            .isSuccess
        CommandBaritone.ownerOverride.remove()
        if (!ok) BaritoneService.queue.onFinished(success = false)?.let(::run)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        BaritoneService.queue.stop()
        lastSent = null
    }
}
