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

import meteordevelopment.meteorclient.MeteorClient
import meteordevelopment.meteorclient.systems.modules.Module
import meteordevelopment.orbit.EventBus
import meteordevelopment.orbit.ICancellable
import meteordevelopment.orbit.listeners.IListener
import net.ccbluex.liquidbounce.utils.client.logger
import java.util.concurrent.ConcurrentHashMap

/**
 * Posts bridge events to Meteor's orbit bus one listener at a time.
 *
 * orbit's EventBus.post stops at the first exception, so one broken Meteor module silenced every
 * module with a lower priority for that event. This keeps orbit's semantics (priority order,
 * cancellation reset, stop once cancelled) but contains each listener's failure and reports it to
 * [EngineGuard] under the owning module's adapter.
 */
object MeteorDispatch {

    private val listenerMapField = runCatching {
        EventBus::class.java.getDeclaredField("listenerMap").apply { isAccessible = true }
    }.onFailure {
        logger.warn("[Frankenstein] orbit listener map unavailable, falling back to bulk dispatch: {}", it.message)
    }.getOrNull()

    /** orbit's subscriber -> listeners map; listeners themselves don't reference their owner. */
    private val listenerCacheField = runCatching {
        EventBus::class.java.getDeclaredField("listenerCache").apply { isAccessible = true }
    }.getOrNull()

    /** Listeners of classes subscribed statically (Meteor's utility systems). */
    private val staticListenerCacheField = runCatching {
        EventBus::class.java.getDeclaredField("staticListenerCache").apply { isAccessible = true }
    }.getOrNull()

    private class Owner(val adapterName: String, val costLabel: String)

    /** Listener -> owning module (identity keys: listeners don't override equals) */
    private val owners = ConcurrentHashMap<IListener, Owner>()

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> post(event: T): T {
        val bus = MeteorClient.EVENT_BUS
        val field = listenerMapField
        if (field == null || bus !is EventBus) {
            return bus.post(event)
        }

        val listenerMap = field.get(bus) as Map<Class<*>, List<IListener>>
        val listeners = listenerMap[event.javaClass] ?: return event

        // Copy first: modules (un)subscribe while handling events, and packet events arrive off-thread
        val snapshot = try {
            ArrayList(listeners)
        } catch (_: ConcurrentModificationException) {
            return event
        }

        val cancellable = event as? ICancellable
        cancellable?.isCancelled = false

        for (listener in snapshot) {
            val start = System.nanoTime()
            try {
                listener.call(event)
            } catch (t: Throwable) {
                reportFailure(listener, event, t)
            }
            ModuleCostTracker.record(costLabelFor(listener), System.nanoTime() - start)

            if (cancellable?.isCancelled == true) break
        }

        return event
    }

    private fun costLabelFor(listener: IListener): String = ownerOf(listener).costLabel

    /** Adapter name of the Meteor module owning the listener, or "" for non-module listeners. */
    private fun adapterNameFor(listener: IListener): String = ownerOf(listener).adapterName

    /**
     * orbit's IListener.getTarget() is the *event* class, so the owner has to come from the bus's
     * subscriber map. Rebuilt lazily whenever an unknown listener shows up (modules subscribe on
     * activation).
     */
    private fun ownerOf(listener: IListener): Owner {
        owners[listener]?.let { return it }
        indexOwners()
        return owners.getOrPut(listener) { Owner("", "Meteor: ${listener.target.simpleName}") }
    }

    @Suppress("UNCHECKED_CAST")
    @Synchronized
    private fun indexOwners() {
        val bus = MeteorClient.EVENT_BUS as? EventBus ?: return
        val cache = HashMap<Any, List<IListener>>()
        for (field in listOfNotNull(listenerCacheField, staticListenerCacheField)) {
            runCatching { cache.putAll(field.get(bus) as Map<Any, List<IListener>>) }
        }

        for ((subscriber, listeners) in cache) {
            val owner = if (subscriber is Module) {
                val adapterName = "${subscriber.title} - Meteor"
                Owner(adapterName, adapterName)
            } else {
                val name = (subscriber as? Class<*> ?: subscriber.javaClass).simpleName
                Owner("", "Meteor: $name")
            }
            for (listener in listeners) owners.putIfAbsent(listener, owner)
        }
    }

    private fun reportFailure(listener: IListener, event: Any, throwable: Throwable) {
        val eventName = event.javaClass.simpleName
        val adapterName = adapterNameFor(listener)

        if (adapterName.isNotEmpty()) {
            EngineGuard.reportFailure(adapterName, eventName, throwable)
        } else if (FailureLogThrottle.shouldLog("meteor/$eventName/${listener.target.name}")) {
            logger.warn("[Frankenstein] Meteor listener {} failed handling {}", listener.target.simpleName, eventName, throwable)
        }
    }
}
