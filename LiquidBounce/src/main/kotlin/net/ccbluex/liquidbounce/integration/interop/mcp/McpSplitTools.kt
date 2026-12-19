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

import com.google.gson.JsonObject
import net.ccbluex.liquidbounce.frankenstein.split.SplitClientManager
import net.ccbluex.liquidbounce.frankenstein.split.SplitCommandResult
import net.ccbluex.liquidbounce.frankenstein.split.SplitCommandType
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerCommand
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerTelemetry
import net.ccbluex.liquidbounce.frankenstein.split.SplitStatusSnapshot
import java.util.Locale

/**
 * Sandboxed MCP tools for Split Client (solo multiboxing):
 * - `getSplitStatus` (`OBSERVE`): sanitized coordinator & 5 Hz companion telemetry (never exposes
 *   pairing codes, PIDs, proxy endpoints, or raw JVM logs).
 * - `dispatchSplitCommand` (`NAVIGATION`, gated by pause & `OpSecHardenedLock`): strict allowlist
 *   of safe companion actions (`FOLLOW_MAIN`, `COME_HERE`, `HOLD_POSITION`, `STOP_ALL`, `FOCUS_SWAP`).
 *   Never allows launching JVMs, changing accounts/proxies, vault login, chat, or arbitrary commands.
 */
internal object McpSplitTools {

    private const val DEFAULT_FOLLOW_RADIUS = 3.0
    private const val MIN_FOLLOW_RADIUS = 1.0
    private const val MAX_FOLLOW_RADIUS = 12.0

    internal val ALLOWED_COMMANDS: Set<String> = setOf(
        "FOLLOW_MAIN",
        "FOLLOW_PRIMARY",
        "COME_HERE",
        "HOLD_POSITION",
        "STOP_ALL",
        "FOCUS_SWAP",
    )

    internal var statusProvider: () -> SplitStatusSnapshot = { SplitClientManager.statusSnapshot() }
    internal var commandDispatcher: (SplitPeerCommand) -> SplitCommandResult = { cmd ->
        SplitClientManager.sendCommandToPeer(cmd)
    }
    internal var focusSwapper: () -> SplitCommandResult = { SplitClientManager.swapFocus() }

    internal fun resetProvidersForTest() {
        statusProvider = { SplitClientManager.statusSnapshot() }
        commandDispatcher = { cmd -> SplitClientManager.sendCommandToPeer(cmd) }
        focusSwapper = { SplitClientManager.swapFocus() }
    }

    fun tools(): List<McpTool> = listOf(
        McpTool(
            name = "getSplitStatus",
            description = "Read-only sanitized Split Client (solo multiboxing) status and companion telemetry " +
                "(role, lifecycle state, tiling layout, focus-swap hotkey, and peer vitals/position; " +
                "omits pairing codes, PIDs, proxy endpoints, and raw logs).",
            inputSchema = McpToolSupport.schema(),
            requiredScopes = setOf(McpScope.OBSERVE),
            handler = { serializeStatus(statusProvider()) },
        ),
        McpTool(
            name = "dispatchSplitCommand",
            description = "Send a safe companion command to a linked Split Client alt. Allowed `command` values: " +
                "FOLLOW_MAIN (optional `followRadius` 1..12), COME_HERE, HOLD_POSITION, STOP_ALL, FOCUS_SWAP. " +
                "Never spawns processes, touches credentials, or runs arbitrary commands.",
            inputSchema = McpToolSupport.schema("command:string", "followRadius:num?"),
            requiredScopes = setOf(McpScope.NAVIGATION),
            handler = { args -> handleDispatchCommand(args) },
        ),
    )

    internal fun serializeStatus(snapshot: SplitStatusSnapshot): Map<String, Any?> {
        val raw = mapOf(
            "role" to snapshot.role.name,
            "state" to snapshot.state.name,
            "slotId" to snapshot.slotId,
            "layout" to snapshot.layout.name,
            "swapSides" to snapshot.swapSides,
            "borderless" to snapshot.borderless,
            "focusFollowsAudio" to snapshot.focusFollowsAudio,
            "focusSwapKey" to snapshot.focusSwapKey,
            "secondaryHeapMb" to snapshot.secondaryHeapMb,
            "lastError" to snapshot.lastError,
            "peer" to snapshot.peer?.let(::serializePeer),
        )
        @Suppress("UNCHECKED_CAST")
        return McpToolSupport.sanitizeSpecialNumbers(raw) as Map<String, Any?>
    }

    private fun serializePeer(peer: SplitPeerTelemetry): Map<String, Any?> = mapOf(
        "username" to peer.username,
        "onlineAccount" to peer.onlineAccount,
        "connectedServer" to peer.connectedServer,
        "isLanWorld" to peer.isLanWorld,
        "dimension" to peer.dimension,
        "x" to peer.x,
        "y" to peer.y,
        "z" to peer.z,
        "health" to peer.health,
        "maxHealth" to peer.maxHealth,
        "absorption" to peer.absorption,
        "hunger" to peer.hunger,
        "companionMode" to peer.companionMode.name,
        "activeTaskLabel" to peer.activeTaskLabel,
        "proxyActive" to !peer.proxySummary.isNullOrBlank(),
        "protocolSummary" to peer.protocolSummary,
        "opSecLocked" to peer.opSecLocked,
        "windowFocused" to peer.windowFocused,
        "updatedAtMs" to peer.updatedAtMs,
    )

    internal fun handleDispatchCommand(args: JsonObject): Map<String, Any?> {
        val normalized = McpToolSupport.argStr(args, "command")
            .trim()
            .uppercase(Locale.ROOT)
            .replace('-', '_')
            .replace(' ', '_')
        require(normalized in ALLOWED_COMMANDS) {
            "Unsupported Split Client MCP command '$normalized'. " +
                "Allowed commands: FOLLOW_MAIN, COME_HERE, HOLD_POSITION, STOP_ALL, FOCUS_SWAP"
        }

        val result = when (normalized) {
            "FOCUS_SWAP" -> focusSwapper()
            "FOLLOW_MAIN", "FOLLOW_PRIMARY" -> {
                val rawRadius = McpToolSupport.argDoubleOpt(args, "followRadius") ?: DEFAULT_FOLLOW_RADIUS
                require(rawRadius.isFinite()) { "followRadius must be finite" }
                val radius = rawRadius.coerceIn(MIN_FOLLOW_RADIUS, MAX_FOLLOW_RADIUS)
                commandDispatcher(
                    SplitPeerCommand(
                        type = SplitCommandType.FOLLOW_MAIN,
                        followRadius = radius,
                    ),
                )
            }
            "COME_HERE" -> commandDispatcher(SplitPeerCommand(type = SplitCommandType.COME_HERE))
            "HOLD_POSITION" -> commandDispatcher(SplitPeerCommand(type = SplitCommandType.HOLD_POSITION))
            "STOP_ALL" -> commandDispatcher(SplitPeerCommand(type = SplitCommandType.STOP_ALL))
            else -> throw IllegalArgumentException("Unsupported Split Client MCP command '$normalized'")
        }

        return mapOf(
            "command" to normalized,
            "ok" to result.ok,
            "status" to result.status,
            "message" to result.message,
        )
    }
}
