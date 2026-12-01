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



package net.ccbluex.liquidbounce.frankenstein.smart.automation

private const val RECENT_MS = 60_000L
private const val MAX_ACTIONS = 4
private const val AGE_SEPARATOR = " · "
private const val SECOND_MS = 1_000L
private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 3_600_000L

/** What the Smart HUD card shows. [activity] and [danger] are the enum constant names. */
internal data class SmartCardModel(
    val status: String,
    val unsafe: Boolean,
    val activity: String,
    val danger: String,
    val actions: List<String>,
)

/**
 * Null hides the card: master off and nothing to list, which is no action younger than 60 s or
 * ShowActions off. Both the 60 s cut-off and the age label use [SmartAction.lastAt], because a
 * coalesced entry created minutes ago can have repeated a second ago; for the same reason the
 * four listed actions are the ones with the latest repeat, not the four created last.
 */
internal fun smartCardModel(view: SmartAutomationView, feed: List<SmartAction>, now: Long): SmartCardModel? {
    val actions = if (view.showActions) {
        feed.filter { now - it.lastAt <= RECENT_MS }
            .sortedByDescending { it.lastAt }
            .take(MAX_ACTIONS)
            .map { "${it.text}$AGE_SEPARATOR${ageLabel(now - it.lastAt)}" }
    } else {
        emptyList()
    }
    if (!view.master && actions.isEmpty()) return null
    val status = when {
        view.paused -> "Automation paused"
        view.master -> "On"
        else -> "Off"
    }
    return SmartCardModel(status, view.allowUnsafe, view.activity, view.danger, actions)
}

/**
 * Splits a line of [SmartCardModel.actions] at its last separator into the action text and its
 * age, so the card can draw the age as a right-aligned value that is never the part cut off.
 * A line without a separator is all text.
 */
internal fun actionParts(line: String): Pair<String, String> {
    val cut = line.lastIndexOf(AGE_SEPARATOR)
    if (cut < 0) return line to ""
    return line.substring(0, cut) to line.substring(cut + AGE_SEPARATOR.length)
}

/** "12s", "3m" or "2h", rounded down; a negative age reads "0s". */
internal fun ageLabel(ms: Long): String {
    val age = ms.coerceAtLeast(0L)
    return when {
        age < MINUTE_MS -> "${age / SECOND_MS}s"
        age < HOUR_MS -> "${age / MINUTE_MS}m"
        else -> "${age / HOUR_MS}h"
    }
}
