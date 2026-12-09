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

package net.ccbluex.liquidbounce.frankenstein.opsec.context

import net.ccbluex.liquidbounce.config.types.list.Tagged

/**
 * Passively inferred server software family based on brand, Brigadier command
 * namespaces, decoded custom channels, offered known packs, and enchant RNG behavior.
 */
enum class ServerSoftware(val displayName: String) {
    UNKNOWN("Unknown"),
    SINGLEPLAYER("Singleplayer"),
    VANILLA("Vanilla"),
    FABRIC("Fabric"),
    NEOFORGE("NeoForge"),
    PAPER("Paper"),
    PURPUR("Purpur"),
    FOLIA("Folia"),
    SPIGOT_BUKKIT("Spigot/Bukkit"),
    VELOCITY_PROXY("Velocity"),
    BUNGEECORD_PROXY("BungeeCord"),
    CUSTOM_SPOOFED("Custom/Spoofed")
}

/**
 * Operational security and automation posture derived for the active connection.
 */
enum class ServerPosture(val displayName: String) {
    PROBING_JOIN("Probing Join"),
    VANILLA_OR_TRUSTED_FABRIC("Vanilla / Trusted Fabric"),
    PAPER_OR_PURPUR("Paper / Purpur"),
    HARDENED_ANTICHEAT("Hardened Anti-Cheat")
}

/**
 * Client-side OpSec stealth policy mode.
 */
enum class OpSecMode(override val tag: String) : Tagged {
    VANILLA_STEALTH("VanillaStealth"),
    TRUSTED_FABRIC("TrustedFabric"),
    PASSTHROUGH("Passthrough")
}

/**
 * User-configurable OpSec account profile selector.
 * `AUTO` switches dynamically to [EffectiveOpSecAccountProfile.OFFICIAL_VANILLA] on authenticated
 * Microsoft/Mojang sessions and [EffectiveOpSecAccountProfile.OFFLINE_PRIVACY] on cracked/alt sessions.
 */
enum class OpSecAccountProfileMode(override val tag: String) : Tagged {
    AUTO("Auto"),
    OFFICIAL_VANILLA("OfficialVanilla"),
    OFFLINE_PRIVACY("OfflinePrivacy")
}

/**
 * Resolved runtime OpSec behavior profile for the active Minecraft account.
 */
enum class EffectiveOpSecAccountProfile(val displayName: String) {
    OFFICIAL_VANILLA("Official (Vanilla Blend)"),
    OFFLINE_PRIVACY("Offline (Anti-Tracking)")
}

/**
 * Immutable snapshot of per-session blocked probes and privacy protections applied.
 */
data class OpSecCountersSnapshot(
    val strippedKnownPacks: Long = 0,
    val blockedChannels: Long = 0,
    val rewrittenChannelPayloads: Long = 0,
    val blockedSsrfUrls: Long = 0,
    val isolatedCachePaths: Long = 0,
    val isolatedCookies: Long = 0,
    val blockedCookies: Long = 0,
    val sandboxedTranslations: Long = 0,
    val suppressedChatSessions: Long = 0,
    val blockedTelemetryEvents: Long = 0,
    val guardedDialogs: Long = 0
)

/**
 * Result of passive multi-stream `ClientboundPingPacket` cadence and ID clustering analysis.
 */
data class PingStreamAnalysis(
    val pingsPerSecond: Double = 0.0,
    val initial40TickPings: Int = 0,
    val distinctNegativeStreams: Int = 0,
    val hasGrimPattern: Boolean = false,
    val hasVulcanPattern: Boolean = false,
    val hasInterleavedDualStream: Boolean = false,
    val activeTransactionAcDetected: Boolean = false
)

/**
 * Lightweight bridge payload injected by downstream OpSec modules so [ServerObserver]
 * can assemble [ServerContextSnapshot] without circular module dependencies.
 */
data class OpSecStatusFeed(
    val lockOnHardenedAc: Boolean = true,
    val hardenedLockActive: Boolean = false,
    val hardenedLockOverridden: Boolean = false,
    val isTrustedFabricServer: Boolean = false,
    val officialAccount: Boolean = false,
    val accountProfile: EffectiveOpSecAccountProfile = EffectiveOpSecAccountProfile.OFFLINE_PRIVACY,
    val counters: OpSecCountersSnapshot = OpSecCountersSnapshot()
)

/**
 * High-level Minecraft protocol era used by cross-version adapters, HUD telemetry,
 * and Tungsten / AntiCheat physics guards.
 */
enum class ProtocolEra(val displayName: String) {
    NATIVE_26_2("Native 26.2"),
    MODERN_1_21("1.21.x"),
    POST_1_16("1.16–1.20.x"),
    SWIM_1_13_TO_1_15("1.13–1.15.x"),
    COMBAT_1_9_TO_1_12("1.9–1.12.x"),
    LEGACY_1_8_OR_OLDER("1.8 & Older"),
    BEDROCK("Bedrock"),
}

/**
 * Compact counts of downgraded/unsupported items, enchantments, effects, and guarded messages
 * reported by `ModuleProtocolCompatGuard` for HUD and MCP telemetry.
 */
data class ProtocolCompatSummary(
    val unsupportedItems: Int = 0,
    val unsupportedEnchants: Int = 0,
    val unsupportedEffects: Int = 0,
    val clampedChatCount: Long = 0L,
    val blockedCommandCount: Long = 0L,
)

/**
 * Immutable active-connection ViaFabricPlus / ViaVersion protocol telemetry snapshot.
 */
data class ProtocolSessionSnapshot(
    val viaFabricPlusLoaded: Boolean = false,
    val nativeVersionName: String = "26.2",
    val nativeProtocolId: Int = 776,
    val selectedVersionName: String = "26.2",
    val selectedProtocolId: Int = 776,
    val activeVersionName: String = "26.2",
    val activeProtocolId: Int = 776,
    val isTranslated: Boolean = false,
    val isBedrock: Boolean = false,
    val isAutoDetectSelected: Boolean = false,
    val isPerServerPinned: Boolean = false,
    val era: ProtocolEra = ProtocolEra.NATIVE_26_2,
    val maxChatLength: Int = 256,
    val compat: ProtocolCompatSummary = ProtocolCompatSummary(),
)

/**
 * Credential-free immutable snapshot of active proxy routing state for HUD, OpSec, and MCP.
 * Never holds usernames or passwords.
 */
data class ProxySessionSnapshot(
    val active: Boolean = false,
    val bypassed: Boolean = false,
    val bypassReason: String? = null,
    val type: String? = null,
    val host: String? = null,
    val port: Int = 0,
    val remoteDns: Boolean = false,
    val forwardAuthentication: Boolean = false,
    val country: String? = null,
    val pingMs: Long? = null,
)

/**
 * Unified immutable per-connection passive server intelligence and OpSec posture snapshot.
 */
data class ServerContextSnapshot(
    val endpointKey: String = "",
    val sessionTransferEpoch: Long = 0L,
    val isSingleplayer: Boolean = false,
    val rawBrand: String? = null,
    val inferredSoftware: ServerSoftware = ServerSoftware.UNKNOWN,
    val brandSpoofSuspected: Boolean = false,
    val serverVersion: String? = null,
    val onlineMode: Boolean? = null,
    val enforcesSecureChat: Boolean = false,
    val reducedDebugInfo: Boolean = false,
    val chunkRadius: Int = 0,
    val simulationDistance: Int = 0,
    val knownPacksOffered: List<String> = emptyList(),
    val decodedServerChannels: Set<String> = emptySet(),
    val commandNamespaces: Set<String> = emptySet(),
    val pingAnalysis: PingStreamAnalysis = PingStreamAnalysis(),
    val detectedAntiCheat: String? = null,
    val enchantMode: String? = null,
    val posture: ServerPosture = ServerPosture.VANILLA_OR_TRUSTED_FABRIC,
    val hardenedLockActive: Boolean = false,
    val hardenedLockOverridden: Boolean = false,
    val officialAccount: Boolean = false,
    val accountProfile: EffectiveOpSecAccountProfile = EffectiveOpSecAccountProfile.OFFLINE_PRIVACY,
    val blockedProbes: OpSecCountersSnapshot = OpSecCountersSnapshot(),
    val protocol: ProtocolSessionSnapshot = ProtocolSessionSnapshot(),
    val proxy: ProxySessionSnapshot = ProxySessionSnapshot(),
    val capturedAtMs: Long = 0L
)
