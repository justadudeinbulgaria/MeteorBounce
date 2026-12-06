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
package net.ccbluex.liquidbounce.integration.interop.mcp

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.ChatReceiveEvent
import net.ccbluex.liquidbounce.event.handler

/**
 * Thread-safe bounded ring buffer capturing recent client chat and system messages
 * for the MCP `getChatHistory` perception tool.
 */
internal object McpChatHistory : EventListener {

    private const val MAX_ENTRIES = 100

    private data class ChatEntry(
        val timestampMs: Long,
        val type: String,
        val message: String,
    )

    private val lock = Any()
    private val entries = ArrayDeque<ChatEntry>(MAX_ENTRIES)

    @Suppress("unused")
    private val chatReceiveHandler = handler<ChatReceiveEvent> { event ->
        if (event.message.isBlank()) return@handler
        val entryType = if (event.overlay) "ACTION_BAR" else event.type.name
        record(message = event.message, type = entryType)
    }

    fun record(message: String, type: String, timestampMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(ChatEntry(timestampMs = timestampMs, type = type, message = message))
        }
    }

    fun recent(limit: Int = 25): List<Map<String, Any?>> = synchronized(lock) {
        if (limit <= 0 || entries.isEmpty()) return@synchronized emptyList()
        val count = limit.coerceAtMost(MAX_ENTRIES).coerceAtMost(entries.size)
        val startIndex = entries.size - count
        val result = ArrayList<Map<String, Any?>>(count)
        var index = 0
        for (entry in entries) {
            if (index >= startIndex) {
                result.add(
                    mapOf(
                        "timestampMs" to entry.timestampMs,
                        "type" to entry.type,
                        "message" to entry.message,
                    ),
                )
            }
            index++
        }
        result
    }

    internal fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }
}
