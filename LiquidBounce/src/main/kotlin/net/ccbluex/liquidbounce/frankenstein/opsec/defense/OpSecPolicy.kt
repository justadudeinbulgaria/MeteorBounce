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

import net.ccbluex.liquidbounce.config.gson.serializer.minecraft.accountType
import net.ccbluex.liquidbounce.features.account.AccountService
import net.ccbluex.liquidbounce.features.account.SessionWithService
import net.ccbluex.liquidbounce.features.spoofer.SpooferClient
import net.ccbluex.liquidbounce.frankenstein.opsec.context.EffectiveOpSecAccountProfile
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecAccountProfileMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PassiveFingerprintAnalyzer
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerSoftware
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.minecraft.client.Minecraft
import java.util.Locale

/**
 * Immutable snapshot of live OpSec module settings supplied by `ModuleOpSec` (Wave O3)
 * or falling back to privacy-hardened defaults prior to config initialization.
 */
data class OpSecSettingsSnapshot(
    val enabled: Boolean = true,
    val stealthMode: OpSecMode = OpSecMode.VANILLA_STEALTH,
    val accountProfileMode: OpSecAccountProfileMode = OpSecAccountProfileMode.AUTO,
    val lockOnHardenedAc: Boolean = true,
    val stripKnownPacks: Boolean = true,
    val blockFabricChannels: Boolean = true,
    val vanillaTranslationSandbox: Boolean = true,
    val blockResourcePackSsrf: Boolean = true,
    val stripPackHttpMetadata: Boolean = true,
    val isolatePackCachePerServer: Boolean = true,
    val isolateServerCookies: Boolean = true,
    val blockServerCookies: Boolean = false,
    val blockMojangTelemetry: Boolean = true,
    val opportunisticUnsignedChat: Boolean = true,
    val trustedFabricServers: Set<String> = emptySet(),
    val trustedFabricChannels: Set<String> = setOf("servux:", "voicechat:"),
)

/**
 * Central policy evaluator for client-side OpSec defenses.
 */
object OpSecPolicy {

    private const val VANILLA_BRAND = "vanilla"
    private val defaultSettings = OpSecSettingsSnapshot()
    private val fabricAdvertisedChannels = setOf("c:version", "c:register", "fabric:registry/sync")

    @Volatile
    var settingsProvider: () -> OpSecSettingsSnapshot = { defaultSettings }

    @Volatile
    var officialAccountProvider: () -> Boolean = ::detectLiveOfficialAccount

    /**
     * Returns the current immutable [OpSecSettingsSnapshot], falling back safely to
     * [defaultSettings] if the upstream module provider throws during early startup.
     */
    fun current(): OpSecSettingsSnapshot = runCatching { settingsProvider() }.getOrDefault(defaultSettings)

    /**
     * Returns `true` when the active session is an authenticated official Microsoft/Session account
     * (never true for Cracked offline sessions, TheAltening alts, or offline dev mode).
     */
    fun isOfficialAuthenticatedAccount(): Boolean =
        runCatching { officialAccountProvider() }.getOrDefault(false)

    /**
     * Resolves the effective runtime account profile for OpSec behavior blending.
     */
    @JvmOverloads
    fun effectiveAccountProfile(settings: OpSecSettingsSnapshot = current()): EffectiveOpSecAccountProfile =
        when (settings.accountProfileMode) {
            OpSecAccountProfileMode.OFFICIAL_VANILLA -> EffectiveOpSecAccountProfile.OFFICIAL_VANILLA
            OpSecAccountProfileMode.OFFLINE_PRIVACY -> EffectiveOpSecAccountProfile.OFFLINE_PRIVACY
            OpSecAccountProfileMode.AUTO -> if (isOfficialAuthenticatedAccount()) {
                EffectiveOpSecAccountProfile.OFFICIAL_VANILLA
            } else {
                EffectiveOpSecAccountProfile.OFFLINE_PRIVACY
            }
        }

    /**
     * Returns `true` when resource-pack caches should be split per server hostname.
     * Official accounts blend into stock Vanilla / per-account caching to avoid multi-proxy anomalies.
     */
    @JvmOverloads
    fun shouldIsolatePackCachePerServer(settings: OpSecSettingsSnapshot = current()): Boolean =
        settings.enabled &&
            settings.isolatePackCachePerServer &&
            effectiveAccountProfile(settings) == EffectiveOpSecAccountProfile.OFFLINE_PRIVACY

    /**
     * Returns `true` when `X-Minecraft-Username` / `X-Minecraft-UUID` pack download headers should
     * be stripped. Official accounts preserve stock Vanilla headers for CDN/server compatibility.
     */
    @JvmOverloads
    fun shouldStripPackHttpMetadata(settings: OpSecSettingsSnapshot = current()): Boolean =
        settings.enabled &&
            settings.stripPackHttpMetadata &&
            effectiveAccountProfile(settings) == EffectiveOpSecAccountProfile.OFFLINE_PRIVACY

    /**
     * Returns `true` when chat signing key-pair setup should be suppressed on servers that do not
     * enforce secure chat. Official accounts keep normal Mojang chat signing to blend with Vanilla.
     */
    @JvmOverloads
    fun shouldSuppressUnsignedChat(
        enforcesSecureChat: Boolean,
        isSingleplayer: Boolean,
        settings: OpSecSettingsSnapshot = current(),
    ): Boolean = !isSingleplayer &&
        settings.enabled &&
        settings.opportunisticUnsignedChat &&
        !enforcesSecureChat &&
        effectiveAccountProfile(settings) == EffectiveOpSecAccountProfile.OFFLINE_PRIVACY

    /**
     * Returns `true` only when `TRUSTED_FABRIC` is selected, the active server is explicitly
     * listed in [OpSecSettingsSnapshot.trustedFabricServers], and the server itself advertised
     * Fabric brand or compatible Fabric/whitelisted channels.
     */
    @JvmOverloads
    fun isTrustedFabricActive(ctx: ServerContextSnapshot = ServerObserver.serverContext): Boolean {
        val settings = current()
        if (!settings.enabled || settings.stealthMode != OpSecMode.TRUSTED_FABRIC) return false
        if (ctx.isSingleplayer) return true
        if (!matchesTrustedServer(ctx.endpointKey, settings.trustedFabricServers)) return false
        return serverAdvertisedFabric(ctx, settings.trustedFabricChannels)
    }

    /**
     * Resolves the effective [OpSecMode] for the active server context.
     * Singleplayer always runs in [OpSecMode.PASSTHROUGH], and `TRUSTED_FABRIC` degrades cleanly
     * to `VANILLA_STEALTH` on any untrusted or non-Fabric server.
     */
    @JvmOverloads
    fun effectiveMode(ctx: ServerContextSnapshot = ServerObserver.serverContext): OpSecMode {
        if (ctx.isSingleplayer) return OpSecMode.PASSTHROUGH
        val settings = current()
        if (!settings.enabled) return OpSecMode.PASSTHROUGH
        return when (settings.stealthMode) {
            OpSecMode.PASSTHROUGH -> OpSecMode.PASSTHROUGH
            OpSecMode.VANILLA_STEALTH -> OpSecMode.VANILLA_STEALTH
            OpSecMode.TRUSTED_FABRIC -> {
                if (isTrustedFabricActive(ctx)) OpSecMode.TRUSTED_FABRIC else OpSecMode.VANILLA_STEALTH
            }
        }
    }

    /**
     * Resolves the outgoing client brand string during login/configuration handshake.
     *
     * Explicit [SpooferClient] takes precedence whenever enabled; singleplayer passes through;
     * and `TRUSTED_FABRIC` preserves the original Fabric brand on explicitly trusted endpoints
     * even before the server has sent its own brand or channels (avoiding a brand contradiction
     * at `handleLoginFinished`).
     */
    @JvmOverloads
    fun resolveClientBrand(
        original: String,
        ctx: ServerContextSnapshot = ServerObserver.serverContext,
        spooferRunning: Boolean? = null,
        spooferBrand: ((String) -> String)? = null
    ): String {
        if (ctx.isSingleplayer) return original
        val explicitSpoofer = spooferRunning ?: runCatching { SpooferClient.running }.getOrDefault(false)
        if (explicitSpoofer) {
            return spooferBrand?.invoke(original)
                ?: runCatching { SpooferClient.clientBrand(original) }.getOrDefault(original)
        }
        val settings = current()
        if (!settings.enabled) return original
        return when (settings.stealthMode) {
            OpSecMode.PASSTHROUGH -> original
            OpSecMode.VANILLA_STEALTH -> VANILLA_BRAND
            OpSecMode.TRUSTED_FABRIC -> {
                if (matchesTrustedServer(ctx.endpointKey, settings.trustedFabricServers)) {
                    original
                } else {
                    VANILLA_BRAND
                }
            }
        }
    }

    /**
     * Checks whether a channel identifier (`namespace:path`) matches any configured prefix
     * in [trustedPrefixes] (e.g. `"servux:"`, `"voicechat:"`, or exact `"servux:structures"`).
     */
    fun matchesTrustedChannel(channelId: String, trustedPrefixes: Set<String>): Boolean {
        val normalizedChannel = channelId.trim().lowercase(Locale.ROOT)
        if (normalizedChannel.isEmpty() || trustedPrefixes.isEmpty()) return false
        return trustedPrefixes.any { rawPrefix ->
            val prefix = rawPrefix.trim().lowercase(Locale.ROOT)
            if (prefix.isEmpty()) {
                false
            } else if (':' in prefix) {
                normalizedChannel.startsWith(prefix)
            } else {
                normalizedChannel == prefix || normalizedChannel.startsWith("$prefix:")
            }
        }
    }

    /**
     * Extracts normalized pack namespaces permitted alongside vanilla packs when in `TRUSTED_FABRIC`.
     */
    fun trustedPackNamespaces(trustedPrefixes: Set<String>): Set<String> = buildSet {
        for (rawPrefix in trustedPrefixes) {
            val cleaned = rawPrefix.trim().lowercase(Locale.ROOT).substringBefore(':')
            if (cleaned.isNotEmpty()) {
                add(cleaned)
            }
        }
    }

}

private val OFFICIAL_SERVICES = setOf(AccountService.MICROSOFT, AccountService.SESSION)

private fun detectLiveOfficialAccount(): Boolean {
    val client = Minecraft.getInstance() ?: return false
    if (client.isOfflineDeveloperMode) return false
    val user = client.user ?: return false
    val service = SessionWithService.getService(user)
    return service in OFFICIAL_SERVICES && user.accountType != "legacy"
}

private fun matchesTrustedServer(endpointKey: String, trustedServers: Set<String>): Boolean {
    val normalizedEndpoint = PassiveFingerprintAnalyzer.normalizeEndpointKey(endpointKey)
    if (normalizedEndpoint.isEmpty() || trustedServers.isEmpty()) return false
    val endpointHost = extractHostOnly(normalizedEndpoint)
    return trustedServers.any { entry -> matchesServerEntry(entry, normalizedEndpoint, endpointHost) }
}

private fun matchesServerEntry(rawEntry: String, normalizedEndpoint: String, endpointHost: String): Boolean {
    val trimmed = rawEntry.trim().lowercase(Locale.ROOT)
    if (trimmed.isEmpty()) return false
    val normalizedEntry = PassiveFingerprintAnalyzer.normalizeEndpointKey(trimmed)
    if (normalizedEntry.isEmpty()) return false
    val specifiesPort = trimmed.startsWith('[') && "]:" in trimmed ||
        (!trimmed.startsWith('[') && trimmed.count { it == ':' } == 1)
    return if (specifiesPort) {
        normalizedEntry == normalizedEndpoint
    } else {
        extractHostOnly(normalizedEntry) == endpointHost
    }
}

private fun serverAdvertisedFabric(ctx: ServerContextSnapshot, trustedChannels: Set<String>): Boolean {
    if (ctx.inferredSoftware == ServerSoftware.FABRIC) return true
    val lowerBrand = ctx.rawBrand?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if ("fabric" in lowerBrand || "quilt" in lowerBrand) return true
    return ctx.decodedServerChannels.any { rawChannel ->
        val ch = rawChannel.trim().lowercase(Locale.ROOT)
        ch in setOf("c:version", "c:register", "fabric:registry/sync") ||
            ch.startsWith("fabric:") ||
            OpSecPolicy.matchesTrustedChannel(ch, trustedChannels)
    }
}

private fun extractHostOnly(normalizedEndpoint: String): String {
    if (normalizedEndpoint.startsWith('[')) {
        val closeIdx = normalizedEndpoint.indexOf(']')
        if (closeIdx > 1) return normalizedEndpoint.substring(1, closeIdx)
    }
    return normalizedEndpoint.substringBeforeLast(':')
}
