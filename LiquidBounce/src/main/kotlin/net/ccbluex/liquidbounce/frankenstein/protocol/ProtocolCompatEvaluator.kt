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

package net.ccbluex.liquidbounce.frankenstein.protocol

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolCompatSummary

/**
 * Policy for plain outgoing chat messages (`sendChat`) exceeding the active server's chat limit.
 */
enum class ChatOverflowMode(override val tag: String) : Tagged {
    CLAMP("Clamp"),
    WARN_ONLY("WarnOnly"),
}

/**
 * Outcome of evaluating an outgoing chat message or `/` server command against the active
 * protocol's maximum chat length.
 */
sealed interface ChatGuardDecision {
    data class Allow(val message: String) : ChatGuardDecision

    data class Clamped(
        val clampedMessage: String,
        val originalLength: Int,
        val trimmedChars: Int,
        val maxLength: Int,
    ) : ChatGuardDecision

    data class WarnOnly(
        val message: String,
        val originalLength: Int,
        val maxLength: Int,
    ) : ChatGuardDecision

    data class Blocked(
        val reason: String,
        val originalLength: Int,
        val maxLength: Int,
    ) : ChatGuardDecision
}

/**
 * Single compatibility warning emitted by `ModuleProtocolCompatGuard` during hotbar, armor,
 * enchantment, or status-effect inspection.
 */
data class ProtocolCompatFinding(
    val kind: String,
    val slot: String,
    val label: String,
    val detail: String,
)

/**
 * Immutable snapshot of cross-version compatibility diagnostics published by
 * `ModuleProtocolCompatGuard` for REST (`GET /protocols/compat`), HUD, and MCP telemetry.
 */
@Suppress("LongParameterList")
data class ProtocolCompatReport(
    val protocolName: String = "26.2",
    val isTranslated: Boolean = false,
    val maxChatLength: Int = ProtocolEraClassifier.MODERN_MAX_CHAT_LENGTH,
    val unsupportedItems: List<ProtocolCompatFinding> = emptyList(),
    val unsupportedEnchants: List<ProtocolCompatFinding> = emptyList(),
    val unsupportedEffects: List<ProtocolCompatFinding> = emptyList(),
    val lastClampedChatCount: Long = 0L,
    val lastBlockedCommandCount: Long = 0L,
    val capturedAtMs: Long = 0L,
) {
    val totalWarnings: Int
        get() = unsupportedItems.size + unsupportedEnchants.size + unsupportedEffects.size

    fun toSummary(): ProtocolCompatSummary = ProtocolCompatSummary(
        unsupportedItems = unsupportedItems.size,
        unsupportedEnchants = unsupportedEnchants.size,
        unsupportedEffects = unsupportedEffects.size,
        clampedChatCount = lastClampedChatCount,
        blockedCommandCount = lastBlockedCommandCount,
    )
}

/**
 * Pure, headless-testable compatibility evaluator for pre-signing chat/command length checks
 * and concise join notification summaries.
 */
object ProtocolCompatEvaluator {

    fun evaluateOutgoingChat(
        message: String,
        maxChatLength: Int,
        guardEnabled: Boolean,
        overflowMode: ChatOverflowMode,
        clientCommandPrefix: String = ".",
    ): ChatGuardDecision {
        if (!guardEnabled || maxChatLength <= 0) return ChatGuardDecision.Allow(message)
        if (clientCommandPrefix.isNotEmpty() && message.startsWith(clientCommandPrefix)) {
            return ChatGuardDecision.Allow(message)
        }
        if (message.length <= maxChatLength) return ChatGuardDecision.Allow(message)

        return when (overflowMode) {
            ChatOverflowMode.CLAMP -> {
                var clamped = message.take(maxChatLength)
                if (clamped.isNotEmpty() && Character.isHighSurrogate(clamped.last())) {
                    clamped = clamped.dropLast(1)
                }
                if (clamped.isEmpty()) {
                    ChatGuardDecision.Blocked(
                        reason = "Blocked chat message (${message.length} chars) that cannot fit within " +
                            "$maxChatLength-char limit without splitting a UTF-16 surrogate pair",
                        originalLength = message.length,
                        maxLength = maxChatLength,
                    )
                } else {
                    ChatGuardDecision.Clamped(
                        clampedMessage = clamped,
                        originalLength = message.length,
                        trimmedChars = message.length - clamped.length,
                        maxLength = maxChatLength,
                    )
                }
            }
            ChatOverflowMode.WARN_ONLY -> ChatGuardDecision.WarnOnly(
                message = message,
                originalLength = message.length,
                maxLength = maxChatLength,
            )
        }
    }

    /**
     * Evaluates an outgoing `/` server command (`ClientPacketListener.sendCommand` /
     * `sendUnattendedCommand`).
     * Never truncates mid-argument: blocks oversized commands cleanly so partial commands
     * (such as `/pay` or `/tp`) are never executed inadvertently.
     */
    @Suppress("UNUSED_PARAMETER")
    fun evaluateOutgoingCommand(
        rawCommand: String,
        maxChatLength: Int,
        guardEnabled: Boolean,
        guardServerCommands: Boolean,
        clientCommandPrefix: String = ".",
    ): ChatGuardDecision {
        if (!guardEnabled || !guardServerCommands || maxChatLength <= 0) {
            return ChatGuardDecision.Allow(rawCommand)
        }
        val wireLength = rawCommand.length + 1
        if (wireLength <= maxChatLength) return ChatGuardDecision.Allow(rawCommand)

        val commandHead = rawCommand.substringBefore(' ').ifBlank { rawCommand }
        return ChatGuardDecision.Blocked(
            reason = "Blocked '/$commandHead' ($wireLength chars > $maxChatLength limit) to avoid partial command execution",
            originalLength = wireLength,
            maxLength = maxChatLength,
        )
    }

    fun buildJoinSummaryMessage(report: ProtocolCompatReport): String? {
        if (!report.isTranslated || report.totalWarnings == 0) return null
        val parts = ArrayList<String>(3)
        if (report.unsupportedItems.isNotEmpty()) {
            val n = report.unsupportedItems.size
            parts += "$n unsupported ${if (n == 1) "item" else "items"}"
        }
        if (report.unsupportedEnchants.isNotEmpty()) {
            val n = report.unsupportedEnchants.size
            parts += "$n ${if (n == 1) "enchant" else "enchants"}"
        }
        if (report.unsupportedEffects.isNotEmpty()) {
            val n = report.unsupportedEffects.size
            parts += "$n ${if (n == 1) "effect" else "effects"}"
        }
        return "${report.protocolName}: ${parts.joinToString(", ")}"
    }
}
