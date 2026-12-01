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

/** [at] is when the entry was created, [lastAt] the latest coalesced repeat. */
internal data class SmartAction(
    val seq: Long,
    val feature: String,
    val text: String,
    val at: Long,
    val lastAt: Long,
    val count: Int,
)

/**
 * The last [capacity] things smart features did. A repeat of the same feature and text within
 * [coalesceMs] of the entry's latest repeat updates that entry instead of adding one, so a feature
 * that acts every tick, or alternates between two texts, does not flush the rest of the feed.
 *
 * The game thread writes, the REST thread and the HUD read, so every method is synchronized.
 */
internal class SmartActionFeed(private val capacity: Int = 20, private val coalesceMs: Long = 10_000L) {

    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    /** Oldest first. */
    private val entries = ArrayDeque<SmartAction>(capacity)
    private var nextSeq = 1L

    /** True when a new entry was added, false when it was coalesced into an existing one. */
    @Synchronized
    fun report(feature: SmartFeature, text: String, now: Long): Boolean {
        val index = entries.indexOfLast {
            it.feature == feature.id && it.text == text && now - it.lastAt <= coalesceMs
        }
        if (index >= 0) {
            val existing = entries[index]
            entries[index] = existing.copy(lastAt = maxOf(existing.lastAt, now), count = existing.count + 1)
            return false
        }
        while (entries.size >= capacity) entries.removeFirst()
        entries.addLast(SmartAction(nextSeq++, feature.id, text, now, now, 1))
        return true
    }

    /** Newest first: highest seq first. */
    @Synchronized
    fun snapshot(): List<SmartAction> = entries.reversed()
}
