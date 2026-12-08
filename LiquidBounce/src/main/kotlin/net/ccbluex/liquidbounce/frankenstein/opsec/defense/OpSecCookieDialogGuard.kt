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

import net.ccbluex.liquidbounce.features.module.modules.misc.ModuleSecurity
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PassiveFingerprintAnalyzer

/**
 * Pure OpSec guard for MC 1.20.5+/26.2 server cookies (`StoreCookie` / `CookieRequest` / `Transfer`),
 * 26.2 `ShowDialog` spam rate-limiting, and Mojang telemetry suppression.
 */
object OpSecCookieDialogGuard {

    private const val DIALOG_WINDOW_MS = 1_000L
    private const val DIALOG_MAX_OPENS = 3
    private const val DIALOG_LOCKOUT_MS = 5_000L

    private val dialogLock = Any()
    private val dialogTimestamps = ArrayDeque<Long>()
    private var dialogLockoutUntilMs = 0L

    /**
     * Returns `true` when incoming `ClientboundStoreCookiePacket`s should be dropped.
     */
    fun shouldDropStoreCookie(): Boolean {
        val settings = OpSecPolicy.current()
        return settings.enabled && settings.blockServerCookies
    }

    /**
     * Returns `true` when incoming `ClientboundCookieRequestPacket`s should receive a `null` payload.
     */
    fun shouldReturnNullCookie(): Boolean {
        val settings = OpSecPolicy.current()
        return settings.enabled && settings.blockServerCookies
    }

    /**
     * Returns `true` when client-held `serverCookies` should be cleared before executing a
     * `ClientboundTransferPacket` to `(toHost, toPort)` from [fromEndpoint].
     *
     * Preserves cookies across same-root-domain transfers (e.g. `hub.example.net` -> `game.example.net`)
     * while clearing cookies on cross-domain transfers (or whenever `blockServerCookies` is enabled).
     */
    fun shouldClearCookiesOnTransfer(fromEndpoint: String, toHost: String, toPort: Int): Boolean {
        val settings = OpSecPolicy.current()
        if (!settings.enabled) return false
        if (settings.blockServerCookies) return true
        if (!settings.isolateServerCookies) return false

        val fromRoot = PassiveFingerprintAnalyzer.extractRootDomain(fromEndpoint)
        val trimmedHost = toHost.trim()
        val formattedHost = if (':' in trimmedHost && !trimmedHost.startsWith('[')) "[$trimmedHost]" else trimmedHost
        val toEndpoint = PassiveFingerprintAnalyzer.normalizeEndpointKey("$formattedHost:$toPort")
        val toRoot = PassiveFingerprintAnalyzer.extractRootDomain(toEndpoint)

        return fromRoot.isEmpty() || toRoot.isEmpty() || fromRoot != toRoot
    }

    /**
     * Evaluates whether an incoming `ClientboundShowDialogPacket` should be displayed or dropped
     * under screen rate-limiting. Increments [OpSecCounterKind.GUARDED_DIALOGS] when throttled.
     */
    @JvmOverloads
    fun allowShowDialog(
        nowMs: Long = System.currentTimeMillis(),
        rateLimitEnabled: Boolean? = null
    ): Boolean {
        if (!OpSecPolicy.current().enabled) return true
        val enforceRateLimit = rateLimitEnabled
            ?: runCatching { ModuleSecurity.enabled && ModuleSecurity.rateLimitScreens }.getOrDefault(true)
        if (!enforceRateLimit) return true

        val blocked = synchronized(dialogLock) {
            if (nowMs < dialogLockoutUntilMs) {
                true
            } else {
                while (dialogTimestamps.isNotEmpty() && dialogTimestamps.first() < nowMs - DIALOG_WINDOW_MS) {
                    dialogTimestamps.removeFirst()
                }
                dialogTimestamps.addLast(nowMs)
                if (dialogTimestamps.size > DIALOG_MAX_OPENS) {
                    dialogLockoutUntilMs = nowMs + DIALOG_LOCKOUT_MS
                    true
                } else {
                    false
                }
            }
        }
        if (blocked) {
            OpSecCounters.increment(OpSecCounterKind.GUARDED_DIALOGS)
        }
        return !blocked
    }

    /**
     * Clears dialog rate-limit state (used on disconnect or in unit tests).
     */
    fun resetDialogRateLimit() {
        synchronized(dialogLock) {
            dialogTimestamps.clear()
            dialogLockoutUntilMs = 0L
        }
    }

    /**
     * Returns `true` when Mojang client telemetry should be replaced with `TelemetryEventSender.DISABLED`.
     */
    fun shouldBlockMojangTelemetry(): Boolean {
        val settings = OpSecPolicy.current()
        return settings.enabled && settings.blockMojangTelemetry
    }

}
