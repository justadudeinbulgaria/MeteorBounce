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

/**
 * Module AntiSpam
 *
 * Native rewrite of Wurst's AntiSpam hack: hides duplicate chat messages
 * with color/timestamp stripping and synchronized LRU caching.
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.ChatReceiveEvent
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import java.util.Collections
import java.util.LinkedHashMap
import java.util.regex.Pattern

object ModuleAntiSpam : ClientModule("AntiSpam", ModuleCategories.MISC) {

    private val history by int("History", 25, 5..100)
    private val window by int("Window", 30, 2..300, "s")
    private val includeServerMessages by boolean("ServerMessages", true)
    private val stripColors by boolean("StripColors", true)
    private val stripTimestamps by boolean("StripTimestamps", true)


    // Thread-safe LRU cache
    private val messageCache = Collections.synchronizedMap(
        object : LinkedHashMap<String, Long>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
                return size > history
            }
        }
    )

    override fun onDisabled() {
        messageCache.clear()
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        messageCache.clear()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        messageCache.clear()
    }

    @Suppress("unused")
    private val chatHandler = handler<ChatReceiveEvent> { event ->
        // Action bars legitimately repeat (combat timers, health displays); hiding them blanked the bar
        if (event.overlay) return@handler
        // System messages are where most server plugin spam arrives
        if (event.type == ChatReceiveEvent.ChatType.GAME_MESSAGE && !includeServerMessages) {
            return@handler
        }

        val normalized = normalizeChatMessage(event.message, stripColors, stripTimestamps)
        if (normalized.isEmpty()) return@handler

        val now = System.currentTimeMillis()
        synchronized(messageCache) {
            val lastSeen = messageCache[normalized]
            // Re-arm the window on every repeat, so steady spam stays hidden while one-off repeats
            // after a quiet period are shown again
            messageCache[normalized] = now
            if (lastSeen != null && now - lastSeen < window * 1000L) {
                event.cancelEvent()
            }
        }
    }
}

private val COLOR_PATTERN = Pattern.compile("(?i)§[0-9A-FK-OR]")
private val TIMESTAMP_PATTERN = Pattern.compile("^\\[\\d{1,2}:\\d{2}(?::\\d{2})?\\]\\s*")
private val SPAM_COUNTER_PATTERN = Pattern.compile("\\s*\\[x?\\d+\\]$")

/**
 * The key AntiSpam compares messages by: trimmed, optionally without color codes and a leading
 * timestamp, and without trailing repeat counters like "[x3]" that some servers append.
 */
internal fun normalizeChatMessage(message: String, stripColors: Boolean, stripTimestamps: Boolean): String {
    var normalized = message.trim()
    if (stripColors) normalized = COLOR_PATTERN.matcher(normalized).replaceAll("")
    if (stripTimestamps) normalized = TIMESTAMP_PATTERN.matcher(normalized).replaceFirst("")
    return SPAM_COUNTER_PATTERN.matcher(normalized).replaceFirst("").trim()
}
