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

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecCountersSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PingStreamAnalysis
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolSessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProxySessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

private data class OpSecLockStateView(
    val active: Boolean,
    val overridden: Boolean,
    val reason: String?,
)

/**
 * Read-only MCP `OBSERVE` tools and serializers exposing passive [ServerContextSnapshot]
 * fingerprinting, Hardened Anti-Cheat lock posture, and client-side OpSec counters.
 */
internal object McpOpSecTools {

    internal const val DEFAULT_HARDENED_LOCK_REASON =
        "Client is locked to passive overlays due to Hardened Anti-Cheat posture; " +
            "human must run .mb opsec override on to unlock"

    fun tools(): List<McpTool> = listOf(
        McpTool(
            name = "getServerContext",
            description = "Read-only passive ServerContext snapshot: server software, brand + spoof suspicion, " +
                "ping cadence and dual-stream anti-cheat analysis, secure-chat/login flags, OpSec posture, " +
                "Hardened Anti-Cheat passive-only lock status, enchant mode, and blocked probe counters.",
            inputSchema = McpToolSupport.schema(),
            requiredScopes = setOf(McpScope.OBSERVE),
            handler = {
                if (NullableBypass.mc() != null) {
                    withContext(Dispatchers.Minecraft) { readServerContext() }
                } else {
                    readServerContext()
                }
            },
        ),
    )

    fun readServerContext(): Map<String, Any?> = serializeContext(ServerObserver.serverContext)

    fun serializeContext(ctx: ServerContextSnapshot): Map<String, Any?> {
        val lock = resolveLockState(ctx)
        val raw = mapOf(
            "endpointKey" to ctx.endpointKey,
            "sessionTransferEpoch" to ctx.sessionTransferEpoch,
            "isSingleplayer" to ctx.isSingleplayer,
            "rawBrand" to ctx.rawBrand,
            "inferredSoftware" to ctx.inferredSoftware.name,
            "brandSpoofSuspected" to ctx.brandSpoofSuspected,
            "serverVersion" to ctx.serverVersion,
            "onlineMode" to ctx.onlineMode,
            "enforcesSecureChat" to ctx.enforcesSecureChat,
            "reducedDebugInfo" to ctx.reducedDebugInfo,
            "chunkRadius" to ctx.chunkRadius,
            "simulationDistance" to ctx.simulationDistance,
            "knownPacksOffered" to ctx.knownPacksOffered,
            "decodedServerChannels" to ctx.decodedServerChannels.sorted(),
            "commandNamespaces" to ctx.commandNamespaces.sorted(),
            "detectedAntiCheat" to ctx.detectedAntiCheat,
            "enchantMode" to ctx.enchantMode,
            "posture" to ctx.posture.name,
            "hardenedLockActive" to lock.active,
            "hardenedLockOverridden" to lock.overridden,
            "lockReason" to lock.reason,
            "officialAccount" to ctx.officialAccount,
            "accountProfile" to ctx.accountProfile.name,
            "capturedAtMs" to ctx.capturedAtMs,
            "pingAnalysis" to serializePingAnalysis(ctx.pingAnalysis),
            "opSecCounters" to serializeOpSecCounters(ctx.blockedProbes),
            "protocol" to serializeProtocol(ctx.protocol),
            "proxy" to serializeProxy(ctx.proxy),
        )
        @Suppress("UNCHECKED_CAST")
        return McpToolSupport.sanitizeSpecialNumbers(raw) as Map<String, Any?>
    }

    fun serializeCompactSummary(ctx: ServerContextSnapshot): Map<String, Any?> {
        val lock = resolveLockState(ctx)
        val raw = mapOf(
            "endpointKey" to ctx.endpointKey,
            "isSingleplayer" to ctx.isSingleplayer,
            "rawBrand" to ctx.rawBrand,
            "inferredSoftware" to ctx.inferredSoftware.name,
            "brandSpoofSuspected" to ctx.brandSpoofSuspected,
            "enforcesSecureChat" to ctx.enforcesSecureChat,
            "posture" to ctx.posture.name,
            "hardenedLockActive" to lock.active,
            "hardenedLockOverridden" to lock.overridden,
            "lockReason" to lock.reason,
            "officialAccount" to ctx.officialAccount,
            "accountProfile" to ctx.accountProfile.name,
            "pingsPerSecond" to ctx.pingAnalysis.pingsPerSecond,
            "hasInterleavedDualStream" to ctx.pingAnalysis.hasInterleavedDualStream,
            "detectedAntiCheat" to ctx.detectedAntiCheat,
            "enchantMode" to ctx.enchantMode,
            "protocol" to serializeProtocol(ctx.protocol),
            "proxy" to serializeProxy(ctx.proxy),
        )
        @Suppress("UNCHECKED_CAST")
        return McpToolSupport.sanitizeSpecialNumbers(raw) as Map<String, Any?>
    }

    private fun serializePingAnalysis(analysis: PingStreamAnalysis): Map<String, Any?> = mapOf(
        "pingsPerSecond" to analysis.pingsPerSecond,
        "initial40TickPings" to analysis.initial40TickPings,
        "distinctNegativeStreams" to analysis.distinctNegativeStreams,
        "hasGrimPattern" to analysis.hasGrimPattern,
        "hasVulcanPattern" to analysis.hasVulcanPattern,
        "hasInterleavedDualStream" to analysis.hasInterleavedDualStream,
        "activeTransactionAcDetected" to analysis.activeTransactionAcDetected,
    )

    private fun serializeOpSecCounters(counters: OpSecCountersSnapshot): Map<String, Any?> = mapOf(
        "strippedKnownPacks" to counters.strippedKnownPacks,
        "blockedChannels" to counters.blockedChannels,
        "rewrittenChannelPayloads" to counters.rewrittenChannelPayloads,
        "blockedSsrfUrls" to counters.blockedSsrfUrls,
        "isolatedCachePaths" to counters.isolatedCachePaths,
        "isolatedCookies" to counters.isolatedCookies,
        "blockedCookies" to counters.blockedCookies,
        "sandboxedTranslations" to counters.sandboxedTranslations,
        "suppressedChatSessions" to counters.suppressedChatSessions,
        "blockedTelemetryEvents" to counters.blockedTelemetryEvents,
        "guardedDialogs" to counters.guardedDialogs,
    )

    private fun serializeProtocol(proto: ProtocolSessionSnapshot): Map<String, Any?> = mapOf(
        "viaFabricPlusLoaded" to proto.viaFabricPlusLoaded,
        "nativeVersion" to proto.nativeVersionName,
        "nativeProtocolId" to proto.nativeProtocolId,
        "selectedVersion" to proto.selectedVersionName,
        "selectedProtocolId" to proto.selectedProtocolId,
        "activeVersion" to proto.activeVersionName,
        "activeProtocolId" to proto.activeProtocolId,
        "isTranslated" to proto.isTranslated,
        "isBedrock" to proto.isBedrock,
        "isAutoDetectSelected" to proto.isAutoDetectSelected,
        "isPerServerPinned" to proto.isPerServerPinned,
        "era" to proto.era.name,
        "maxChatLength" to proto.maxChatLength,
        "compatWarnings" to mapOf(
            "unsupportedItems" to proto.compat.unsupportedItems,
            "unsupportedEnchants" to proto.compat.unsupportedEnchants,
            "unsupportedEffects" to proto.compat.unsupportedEffects,
            "clampedChatCount" to proto.compat.clampedChatCount,
            "blockedCommandCount" to proto.compat.blockedCommandCount,
        ),
    )

    private fun serializeProxy(proxy: ProxySessionSnapshot): Map<String, Any?> = mapOf(
        "active" to proxy.active,
        "bypassed" to proxy.bypassed,
        "bypassReason" to proxy.bypassReason,
        "type" to proxy.type,
        "host" to proxy.host,
        "port" to proxy.port,
        "remoteDns" to proxy.remoteDns,
        "forwardAuthentication" to proxy.forwardAuthentication,
        "country" to proxy.country,
        "pingMs" to proxy.pingMs,
    )

    private fun resolveLockState(ctx: ServerContextSnapshot): OpSecLockStateView {
        val liveLocked = OpSecHardenedLock.isLocked
        val liveOverridden = OpSecHardenedLock.isSessionOverridden
        val active = !liveOverridden && (liveLocked || ctx.hardenedLockActive)
        val overridden = liveOverridden || (!liveLocked && ctx.hardenedLockOverridden)
        val reason = if (active) {
            OpSecHardenedLock.lockReason() ?: DEFAULT_HARDENED_LOCK_REASON
        } else {
            null
        }
        return OpSecLockStateView(active = active, overridden = overridden, reason = reason)
    }
}
