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

import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.notification
import java.util.concurrent.ConcurrentHashMap

/**
 * Contains failures of sandboxed Meteor/Wurst modules.
 *
 * Both engines dispatch an event to their listeners in one loop, so a single throwing module used to
 * starve every module after it. The transmuters now call listeners one by one and report failures
 * here; a module that keeps failing is switched off through its LiquidBounce adapter, so the
 * ClickGUI, config and interconnect families all see the change.
 */
object EngineGuard {

    private const val FAILURE_THRESHOLD = 5
    private const val WINDOW_MS = 10_000L

    private val failures = FailureWindowCounter(WINDOW_MS)

    /** Adapters disabled by the guard this session, with the reason. */
    val quarantined = ConcurrentHashMap<String, String>()

    /**
     * @param adapterName LiquidBounce adapter name of the failing module, e.g. `Killaura - Wurst`
     * @param eventName event that was being dispatched, for the log
     */
    fun reportFailure(adapterName: String, eventName: String, throwable: Throwable) {
        val count = failures.record(adapterName, System.currentTimeMillis())

        if (count == 1) {
            logger.warn("[Frankenstein] {} failed handling {}", adapterName, eventName, throwable)
        }

        if (count == FAILURE_THRESHOLD) {
            quarantine(adapterName, "${throwable.javaClass.simpleName} in $eventName")
        }
    }

    private fun quarantine(adapterName: String, reason: String) {
        // Failures can be reported from the netty thread (packet events)
        mc.execute {
            val adapter = ModuleManager[adapterName] ?: return@execute
            if (!adapter.enabled) return@execute

            adapter.enabled = false
            quarantined[adapterName] = reason
            failures.reset(adapterName)

            logger.warn("[Frankenstein] Disabled {} after repeated failures: {}", adapterName, reason)
            notification(
                "Module disabled",
                "$adapterName kept crashing ($reason)",
                NotificationEvent.Severity.ERROR
            )
        }
    }
}
