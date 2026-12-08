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
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import java.util.concurrent.atomic.AtomicInteger

internal data class ChatClickAction(
    val actionId: Int,
    val label: String,
    val action: String,
    val value: String,
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "actionId" to actionId,
        "label" to label,
        "action" to action,
        "value" to value,
    )
}

/**
 * Thread-safe bounded ring buffer capturing recent client chat/system messages and their
 * clickable [ClickEvent] actions for the MCP `getChatHistory` and `clickChatAction` tools.
 */
internal object McpChatHistory : EventListener {

    private const val MAX_ENTRIES = 100
    private const val MAX_CLICK_ACTIONS_PER_MESSAGE = 32
    private const val MAX_COMPONENT_DEPTH = 16

    private data class ChatEntry(
        val timestampMs: Long,
        val type: String,
        val message: String,
        val clickActions: List<ChatClickAction>,
    )

    private val lock = Any()
    private val entries = ArrayDeque<ChatEntry>(MAX_ENTRIES)
    private val nextActionId = AtomicInteger(1)

    @Suppress("unused")
    private val chatReceiveHandler = handler<ChatReceiveEvent> { event ->
        if (event.message.isBlank()) return@handler
        val entryType = if (event.overlay) "ACTION_BAR" else event.type.name
        val actions = extractClickActions(event.textData)
        record(message = event.message, type = entryType, clickActions = actions)
    }

    fun record(
        message: String,
        type: String,
        timestampMs: Long = System.currentTimeMillis(),
        clickActions: List<ChatClickAction> = emptyList(),
    ) {
        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) {
                entries.removeFirst()
            }
            entries.addLast(
                ChatEntry(
                    timestampMs = timestampMs,
                    type = type,
                    message = message,
                    clickActions = clickActions,
                ),
            )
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
                    buildMap {
                        put("timestampMs", entry.timestampMs)
                        put("type", entry.type)
                        put("message", entry.message)
                        if (entry.clickActions.isNotEmpty()) {
                            put("clickActions", entry.clickActions.map(ChatClickAction::toMap))
                        }
                    },
                )
            }
            index++
        }
        result
    }

    /** Looks up a captured chat click action by exact [actionId] or newest matching [label]. */
    fun findClickAction(actionId: Int?, label: String?): ChatClickAction? = synchronized(lock) {
        if (actionId != null) {
            findActionByIdLocked(actionId)
        } else {
            label?.trim()?.takeIf { it.isNotEmpty() }?.let(::findActionByLabelLocked)
        }
    }

    private fun findActionByIdLocked(actionId: Int): ChatClickAction? =
        entries.asReversed().firstNotNullOfOrNull { entry ->
            entry.clickActions.firstOrNull { it.actionId == actionId }
        }

    private fun findActionByLabelLocked(query: String): ChatClickAction? {
        val allActionsNewestFirst = entries.asReversed().asSequence().flatMap { it.clickActions.asReversed().asSequence() }
        val exact = allActionsNewestFirst.firstOrNull { matchesExactLabel(it.label, query) }
        return exact ?: allActionsNewestFirst.firstOrNull { it.label.contains(query, ignoreCase = true) }
    }

    private fun matchesExactLabel(label: String, query: String): Boolean {
        val clean = label.trim()
        val unbracketed = clean.removePrefix("[").removeSuffix("]").trim()
        return clean.equals(query, ignoreCase = true) || unbracketed.equals(query, ignoreCase = true)
    }

    internal fun extractClickActions(root: Component): List<ChatClickAction> {
        val rawSegments = ArrayList<Triple<String, String, String>>()
        collectClickSegments(root, inheritedEvent = null, depth = 0, out = rawSegments)
        if (rawSegments.isEmpty()) return emptyList()

        // Merge consecutive segments belonging to the same (action, value) click target
        val merged = ArrayList<ChatClickAction>(rawSegments.size)
        var curAction: String? = null
        var curValue: String? = null
        val curLabel = StringBuilder()

        fun flush() {
            val labelText = curLabel.toString().trim()
            if (curAction != null && curValue != null && labelText.isNotEmpty()) {
                merged.add(
                    ChatClickAction(
                        actionId = nextActionId.getAndIncrement(),
                        label = labelText,
                        action = curAction!!,
                        value = curValue!!,
                    ),
                )
            }
            curAction = null
            curValue = null
            curLabel.setLength(0)
        }

        for ((text, action, value) in rawSegments) {
            if (curAction == action && curValue == value) {
                curLabel.append(text)
            } else {
                flush()
                if (merged.size >= MAX_CLICK_ACTIONS_PER_MESSAGE) break
                curAction = action
                curValue = value
                curLabel.append(text)
            }
        }
        if (merged.size < MAX_CLICK_ACTIONS_PER_MESSAGE) {
            flush()
        }
        return merged
    }

    private fun collectClickSegments(
        component: Component,
        inheritedEvent: ClickEvent?,
        depth: Int,
        out: MutableList<Triple<String, String, String>>,
    ) {
        if (depth > MAX_COMPONENT_DEPTH || out.size >= MAX_CLICK_ACTIONS_PER_MESSAGE * 4) return
        val effectiveEvent = component.style.clickEvent ?: inheritedEvent
        val ownText = StringBuilder()
        component.contents.visit { part ->
            ownText.append(part)
            java.util.Optional.empty<Unit>()
        }
        if (effectiveEvent != null && ownText.isNotEmpty()) {
            val (actionName, value) = describeClickEvent(effectiveEvent)
            out.add(Triple(ownText.toString(), actionName, value))
        }
        for (sibling in component.siblings) {
            collectClickSegments(sibling, effectiveEvent, depth + 1, out)
        }
    }

    private fun describeClickEvent(event: ClickEvent): Pair<String, String> = when (event) {
        is ClickEvent.RunCommand -> "RUN_COMMAND" to event.command()
        is ClickEvent.SuggestCommand -> "SUGGEST_COMMAND" to event.command()
        is ClickEvent.CopyToClipboard -> "COPY_TO_CLIPBOARD" to event.value()
        is ClickEvent.OpenUrl -> "OPEN_URL" to event.uri().toString()
        is ClickEvent.ChangePage -> "CHANGE_PAGE" to event.page().toString()
        else -> event.action().name to ""
    }

    internal fun clear() {
        synchronized(lock) {
            entries.clear()
            nextActionId.set(1)
        }
    }
}
