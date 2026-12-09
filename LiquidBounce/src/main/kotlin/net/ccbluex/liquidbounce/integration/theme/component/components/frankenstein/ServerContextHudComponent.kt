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

package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleOpSec
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerPosture
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecPolicy
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import java.util.Locale

/**
 * Pure presentation logic for [ServerContextHudComponent], decoupled from Minecraft rendering
 * so unit tests can verify posture badges, spoof indicators, ping/AC labels, and probe counters.
 */
internal object ServerContextCardModel {

    private const val WARN_PING_RATE_HZ = 5.0

    fun postureBadge(ctx: ServerContextSnapshot, effectiveMode: OpSecMode): Pair<String, Int> = when {
        ctx.hardenedLockActive && ctx.posture == ServerPosture.HARDENED_ANTICHEAT ->
            "Passive Locked" to HudCard.BAD
        ctx.hardenedLockActive && ctx.posture == ServerPosture.PROBING_JOIN ->
            "Probing Join" to HudCard.WARN
        ctx.posture == ServerPosture.HARDENED_ANTICHEAT && ctx.hardenedLockOverridden ->
            "Override On" to HudCard.WARN
        effectiveMode == OpSecMode.TRUSTED_FABRIC ->
            "Trusted Fabric" to HudCard.GOOD
        effectiveMode == OpSecMode.PASSTHROUGH ->
            "Passthrough" to HudCard.MUTED
        else ->
            "Vanilla Stealth" to HudCard.INFO
    }

    fun softwareLine(ctx: ServerContextSnapshot): Pair<String, Int> {
        val base = ctx.inferredSoftware.displayName
        val versionSuffix = ctx.serverVersion?.takeIf { it.isNotBlank() && !ctx.isSingleplayer }
            ?.let { " $it" }
            .orEmpty()
        val spoofTag = if (ctx.brandSpoofSuspected) " [Spoofed?]" else ""
        val color = if (ctx.brandSpoofSuspected) HudCard.WARN else HudCard.VALUE
        return "$base$versionSuffix$spoofTag" to color
    }

    fun pingAcLine(ctx: ServerContextSnapshot): Pair<String, Int> {
        val ping = ctx.pingAnalysis
        val rateText = String.format(Locale.ROOT, "%.1f", ping.pingsPerSecond)
        val acLabel = when {
            ping.hasInterleavedDualStream -> "Grim+Vulcan"
            !ctx.detectedAntiCheat.isNullOrBlank() -> ctx.detectedAntiCheat
            ping.hasGrimPattern -> "GrimAC"
            ping.hasVulcanPattern -> "Vulcan"
            ping.activeTransactionAcDetected -> "TxAC"
            else -> "Clean"
        }
        val color = when {
            ping.activeTransactionAcDetected || !ctx.detectedAntiCheat.isNullOrBlank() -> HudCard.BAD
            ping.pingsPerSecond >= WARN_PING_RATE_HZ -> HudCard.WARN
            else -> HudCard.GOOD
        }
        return "$rateText/s · $acLabel" to color
    }

    fun chatLockLine(ctx: ServerContextSnapshot): Pair<String, Int> =
        if (ctx.enforcesSecureChat) {
            "Signed (RSA)" to HudCard.WARN
        } else {
            "Unsigned" to HudCard.GOOD
        }

    fun protocolLine(ctx: ServerContextSnapshot): Pair<String, Int>? {
        val proto = ctx.protocol
        if (!proto.isTranslated && !proto.isBedrock) {
            return null
        }
        val color = if (proto.isBedrock) HudCard.WARN else HudCard.INFO
        val text = "${proto.nativeVersionName} → ${proto.activeVersionName}"
        return text to color
    }

    fun proxyLine(ctx: ServerContextSnapshot): Pair<String, Int>? {
        val proxy = ctx.proxy
        if (proxy.bypassed) {
            val reason = proxy.bypassReason?.takeIf { it.isNotBlank() } ?: "Direct"
            return "Bypassed ($reason)" to HudCard.WARN
        }
        if (!proxy.active) {
            return null
        }
        val parts = buildList {
            add(proxy.type ?: "SOCKS5")
            proxy.country?.takeIf { it.isNotBlank() && it != "XX" }?.let { add(it) }
            add(if (proxy.remoteDns) "Remote DNS" else "Local DNS")
        }
        return parts.joinToString(" · ") to HudCard.GOOD
    }

    fun blockedSummary(ctx: ServerContextSnapshot): Pair<String, Int> {
        val c = ctx.blockedProbes
        val total = c.blockedSsrfUrls + c.sandboxedTranslations + c.strippedKnownPacks +
            c.blockedChannels + c.blockedCookies + c.isolatedCookies +
            c.blockedTelemetryEvents + c.suppressedChatSessions + c.guardedDialogs
        val color = when {
            c.blockedSsrfUrls > 0L -> HudCard.WARN
            total > 0L -> HudCard.INFO
            else -> HudCard.MUTED
        }
        return "SSRF:${c.blockedSsrfUrls} · Sign:${c.sandboxedTranslations} · Packs:${c.strippedKnownPacks}" to color
    }
}

/**
 * Displays live passive [ServerObserver.serverContext] intelligence and client-side OpSec
 * posture using the Cosmic Console [CardHudComponent] palette.
 */
internal object ServerContextHudComponent : CardHudComponent(
    HudDefaults.SERVER_CONTEXT,
    description = "Shows passively fingerprinted server software, OpSec posture, ping/AC cadence, " +
        "chat signing lock, and blocked probe counters.",
) {

    private val lockedOutline = Color4b(248, 113, 113, 210)
    private val probingOutline = Color4b(251, 191, 36, 200)
    private val trustedOutline = Color4b(52, 211, 153, 190)

    override val isRelevant: Boolean
        get() = ModuleOpSec.showServerContextHud

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val ctx = ServerObserver.serverContext
        val effectiveMode = OpSecPolicy.effectiveMode(ctx)
        val (badge, badgeColor) = ServerContextCardModel.postureBadge(ctx, effectiveMode)
        outline = outlineFor(ctx, effectiveMode)

        if (ModuleHud.NativeCards.showTitles) {
            title("Server Context", badge, badgeColor)
        } else {
            row("OpSec", badge, badgeColor)
        }

        val (softwareText, softwareColor) = ServerContextCardModel.softwareLine(ctx)
        row("Server", softwareText, softwareColor)

        val (pingText, pingColor) = ServerContextCardModel.pingAcLine(ctx)
        row("Ping/AC", pingText, pingColor)

        val (chatText, chatColor) = ServerContextCardModel.chatLockLine(ctx)
        row("Chat", chatText, chatColor)

        ServerContextCardModel.protocolLine(ctx)?.let { (protoText, protoColor) ->
            row("Proto", protoText, protoColor)
        }

        ServerContextCardModel.proxyLine(ctx)?.let { (proxyText, proxyColor) ->
            row("Proxy", proxyText, proxyColor)
        }

        val (blockedText, blockedColor) = ServerContextCardModel.blockedSummary(ctx)
        row("Blocked", blockedText, blockedColor)
        return true
    }

    private fun outlineFor(ctx: ServerContextSnapshot, effectiveMode: OpSecMode): Color4b? = when {
        ctx.hardenedLockActive && ctx.posture == ServerPosture.HARDENED_ANTICHEAT -> lockedOutline
        ctx.hardenedLockActive || ctx.hardenedLockOverridden -> probingOutline
        effectiveMode == OpSecMode.TRUSTED_FABRIC -> trustedOutline
        else -> null
    }
}
