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

package net.ccbluex.liquidbounce.frankenstein.opsec.defense

import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecCountersSnapshot
import java.util.concurrent.atomic.AtomicLongArray

/**
 * Enumerates all thread-safe per-session client OpSec counters.
 */
enum class OpSecCounterKind {
    STRIPPED_KNOWN_PACKS,
    BLOCKED_CHANNELS,
    REWRITTEN_CHANNEL_PAYLOADS,
    BLOCKED_SSRF_URLS,
    ISOLATED_CACHE_PATHS,
    ISOLATED_COOKIES,
    BLOCKED_COOKIES,
    SANDBOXED_TRANSLATIONS,
    SUPPRESSED_CHAT_SESSIONS,
    BLOCKED_TELEMETRY_EVENTS,
    GUARDED_DIALOGS
}

/**
 * Lock-free atomic counter bank backing [OpSecCountersSnapshot].
 */
object OpSecCounters {

    private val counters = AtomicLongArray(OpSecCounterKind.entries.size)

    /**
     * Increments the given [kind] counter by [delta] (ignored when `delta <= 0`).
     */
    @JvmOverloads
    fun increment(kind: OpSecCounterKind, delta: Long = 1L) {
        if (delta <= 0L) return
        counters.addAndGet(kind.ordinal, delta)
    }

    /**
     * Captures a consistent immutable [OpSecCountersSnapshot] of all per-session counters.
     */
    fun snapshot(): OpSecCountersSnapshot = OpSecCountersSnapshot(
        strippedKnownPacks = counters.get(OpSecCounterKind.STRIPPED_KNOWN_PACKS.ordinal),
        blockedChannels = counters.get(OpSecCounterKind.BLOCKED_CHANNELS.ordinal),
        rewrittenChannelPayloads = counters.get(OpSecCounterKind.REWRITTEN_CHANNEL_PAYLOADS.ordinal),
        blockedSsrfUrls = counters.get(OpSecCounterKind.BLOCKED_SSRF_URLS.ordinal),
        isolatedCachePaths = counters.get(OpSecCounterKind.ISOLATED_CACHE_PATHS.ordinal),
        isolatedCookies = counters.get(OpSecCounterKind.ISOLATED_COOKIES.ordinal),
        blockedCookies = counters.get(OpSecCounterKind.BLOCKED_COOKIES.ordinal),
        sandboxedTranslations = counters.get(OpSecCounterKind.SANDBOXED_TRANSLATIONS.ordinal),
        suppressedChatSessions = counters.get(OpSecCounterKind.SUPPRESSED_CHAT_SESSIONS.ordinal),
        blockedTelemetryEvents = counters.get(OpSecCounterKind.BLOCKED_TELEMETRY_EVENTS.ordinal),
        guardedDialogs = counters.get(OpSecCounterKind.GUARDED_DIALOGS.ordinal)
    )

    /**
     * Resets all per-session counters back to zero (invoked on disconnect / session reset).
     */
    fun resetSession() {
        for (i in 0 until counters.length()) {
            counters.set(i, 0L)
        }
    }

}
