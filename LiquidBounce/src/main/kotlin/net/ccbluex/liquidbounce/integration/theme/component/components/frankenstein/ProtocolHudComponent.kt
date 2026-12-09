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
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleProtocolAutoAdapter
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolCompatSummary
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolSessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProxySessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.protocol.ProtocolAdaptationDecision
import net.ccbluex.liquidbounce.frankenstein.protocol.ProtocolEraClassifier
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.ServerObserver

/**
 * Pure presentation logic for [ProtocolHudComponent], decoupled from Minecraft rendering
 * so headless unit tests can verify protocol badges, physics mode, chat limits, compat
 * warning chips, and credential-free proxy status lines.
 */
internal object ProtocolCardModel {

    fun protocolBadge(protocol: ProtocolSessionSnapshot): Pair<String, Int> = when {
        protocol.isBedrock -> "${protocol.nativeVersionName} → Bedrock" to HudCard.WARN
        protocol.isTranslated -> "${protocol.nativeVersionName} → ${protocol.activeVersionName}" to HudCard.INFO
        !protocol.viaFabricPlusLoaded -> "Native ${protocol.nativeVersionName}" to HudCard.MUTED
        else -> "Native ${protocol.nativeVersionName}" to HudCard.GOOD
    }

    fun eraAndPhysicsLine(
        protocol: ProtocolSessionSnapshot,
        decision: ProtocolAdaptationDecision,
    ): Pair<String, Int> {
        val text = "${protocol.era.displayName} · ${decision.physicsModeLabel}"
        val color = when {
            decision.yieldTungstenGround -> HudCard.WARN
            decision.forceJvmPhysics -> HudCard.INFO
            else -> HudCard.GOOD
        }
        return text to color
    }

    fun chatLimitLine(protocol: ProtocolSessionSnapshot): Pair<String, Int> {
        val suffix = if (protocol.isPerServerPinned) " · Pinned" else ""
        val color = if (protocol.maxChatLength <= ProtocolEraClassifier.LEGACY_MAX_CHAT_LENGTH) {
            HudCard.WARN
        } else {
            HudCard.VALUE
        }
        return "${protocol.maxChatLength}ch$suffix" to color
    }

    fun compatWarningsLine(compat: ProtocolCompatSummary): Pair<String, Int>? {
        val parts = ArrayList<String>(4)
        if (compat.unsupportedItems > 0) parts += plural(compat.unsupportedItems, "item", "items")
        if (compat.unsupportedEnchants > 0) parts += plural(compat.unsupportedEnchants, "enchant", "enchants")
        if (compat.unsupportedEffects > 0) parts += plural(compat.unsupportedEffects, "effect", "effects")
        val guardedTotal = compat.clampedChatCount + compat.blockedCommandCount
        if (parts.isEmpty() && guardedTotal > 0L) {
            parts += "${compat.clampedChatCount} clamp · ${compat.blockedCommandCount} block"
        }
        if (parts.isEmpty()) return null
        val hasUnsupported = compat.unsupportedItems + compat.unsupportedEnchants + compat.unsupportedEffects > 0
        val color = if (hasUnsupported) HudCard.WARN else HudCard.INFO
        return parts.joinToString(" · ") to color
    }

    private fun plural(count: Int, singular: String, plural: String): String =
        "$count ${if (count == 1) singular else plural}"

    /**
     * Formats credential-free proxy routing status (`ProxySessionSnapshot` never holds credentials).
     */
    fun proxyLine(proxy: ProxySessionSnapshot): Pair<String, Int>? = when {
        proxy.bypassed -> "Bypassed (${proxy.bypassReason ?: "Direct"})" to HudCard.WARN
        proxy.active -> {
            val parts = ArrayList<String>(3)
            parts += proxy.type?.takeIf { it.isNotBlank() } ?: "PROXY"
            proxy.country?.takeIf { it.isNotBlank() }?.let { parts += it }
            if (proxy.remoteDns) {
                parts += "Remote DNS"
            }
            parts.joinToString(" · ") to HudCard.INFO
        }
        else -> null
    }
}

/**
 * Cosmic Console HUD card displaying active ViaFabricPlus protocol translation, physics
 * simulation mode, chat length limit, compatibility warnings, and credential-free proxy status.
 */
internal object ProtocolHudComponent : CardHudComponent(
    HudDefaults.PROTOCOL_DIAGNOSTICS,
    description = "Shows native vs active ViaFabricPlus protocol, physics engine mode, " +
        "chat limit, cross-version compat warnings, and active proxy status.",
) {

    // Cosmic Console accents (amber warning, cyan translated)
    private val warnOutline = Color4b(251, 191, 36, 200)
    private val translatedOutline = Color4b(34, 211, 238, 185)

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val ctx = ServerObserver.serverContext
        val protocol = ModuleProtocolAutoAdapter.activeProtocolSnapshot()
        val decision = ModuleProtocolAutoAdapter.currentDecision(protocol)
        val (badge, badgeColor) = ProtocolCardModel.protocolBadge(protocol)
        val compatRow = ProtocolCardModel.compatWarningsLine(protocol.compat)
        val proxyRow = ProtocolCardModel.proxyLine(ctx.proxy)

        outline = outlineFor(protocol, decision, compatRow != null, ctx.proxy)

        if (ModuleHud.NativeCards.showTitles) {
            title("Protocol", badge, badgeColor)
        } else {
            row("Proto", badge, badgeColor)
        }

        val (physicsText, physicsColor) = ProtocolCardModel.eraAndPhysicsLine(protocol, decision)
        row("Physics", physicsText, physicsColor)

        val (chatText, chatColor) = ProtocolCardModel.chatLimitLine(protocol)
        row("Chat", chatText, chatColor)

        if (compatRow != null) {
            row("Compat", compatRow.first, compatRow.second)
        }

        if (proxyRow != null) {
            row("Proxy", proxyRow.first, proxyRow.second)
        }

        return true
    }

    private fun outlineFor(
        protocol: ProtocolSessionSnapshot,
        decision: ProtocolAdaptationDecision,
        hasCompatWarnings: Boolean,
        proxy: ProxySessionSnapshot,
    ): Color4b? = when {
        protocol.isBedrock || decision.yieldTungstenGround || hasCompatWarnings || proxy.bypassed -> warnOutline
        protocol.isTranslated -> translatedOutline
        else -> null
    }
}
