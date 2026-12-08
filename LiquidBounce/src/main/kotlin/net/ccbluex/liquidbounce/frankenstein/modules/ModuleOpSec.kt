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

package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.SessionEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.command.McpCommandContext
import net.ccbluex.liquidbounce.features.command.arguments.ClientStringArgumentType
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.CmdLiteralScope
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.features.command.brigadier.suggestions
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.goals.planner.ChestMemoryPartitioner
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecAccountProfileMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecStatusFeed
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PassiveFingerprintAnalyzer
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCounters
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecPolicy
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecSettingsSnapshot
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.ccbluex.liquidbounce.utils.client.warning
import net.ccbluex.liquidbounce.utils.text.asText
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import java.util.Locale

/**
 * Unified Client-Side OpSec Hardening & Hardened Anti-Cheat Passive-Only Lock.
 *
 * Enabled by default so baseline `VANILLA_STEALTH`, known-pack filtering, Fabric channel blocking,
 * vanilla translation sandboxing, resource-pack SSRF/cache isolation, cookie isolation, telemetry
 * suppression, opportunistic unsigned chat, and Hardened-AC locking protect every connection
 * immediately out of the box.
 */
object ModuleOpSec : ClientModule("OpSec", ModuleCategories.MISC, state = true) {

    var stealthMode by enumChoice("StealthMode", OpSecMode.VANILLA_STEALTH)
        .onChanged { ServerObserver.refreshServerContext() }

    var accountProfileMode by enumChoice("AccountProfileMode", OpSecAccountProfileMode.AUTO)
        .onChanged { ServerObserver.refreshServerContext() }

    val lockOnHardenedAc by boolean("LockOnHardenedAc", true)
        .onChanged {
            OpSecHardenedLock.onPolicySettingsChanged()
            ServerObserver.refreshServerContext()
        }

    val stripKnownPacks by boolean("StripKnownPacks", true)
    val blockFabricChannels by boolean("BlockFabricChannels", true)
    val vanillaTranslationSandbox by boolean("VanillaTranslationSandbox", true)
    val blockResourcePackSsrf by boolean("BlockResourcePackSsrf", true)
    val stripPackHttpMetadata by boolean("StripPackHttpMetadata", true)
    val isolatePackCachePerServer by boolean("IsolatePackCachePerServer", true)
    val isolateServerCookies by boolean("IsolateServerCookies", true)
    val blockServerCookies by boolean("BlockServerCookies", false)
    val blockMojangTelemetry by boolean("BlockMojangTelemetry", true)
    val opportunisticUnsignedChat by boolean("OpportunisticUnsignedChat", true)

    var trustedFabricServers by text("TrustedFabricServers", "")
        .onChanged { ServerObserver.refreshServerContext() }

    var trustedFabricChannels by text("TrustedFabricChannels", "servux:,voicechat:")
        .onChanged { ServerObserver.refreshServerContext() }

    val showServerContextHud by boolean("ShowServerContextHud", true)

    override val tag: String
        get() = if (OpSecHardenedLock.isLocked) "Locked" else OpSecPolicy.effectiveMode().tag

    @Suppress("unused")
    private val sessionHandler = handler<SessionEvent> {
        ServerObserver.refreshServerContext()
    }

    override fun onEnabled() {
        OpSecHardenedLock.onPolicySettingsChanged()
        ServerObserver.refreshServerContext()
    }

    override fun onDisabled() {
        OpSecHardenedLock.onPolicySettingsChanged()
        ServerObserver.refreshServerContext()
    }

    /**
     * Installs runtime bridges connecting [ModuleOpSec], [OpSecPolicy], [OpSecHardenedLock],
     * [ChestMemoryPartitioner], and [ServerObserver]. Safe to call multiple times.
     */
    fun installBridges() {
        OpSecPolicy.settingsProvider = ::toSettingsSnapshot
        ServerObserver.opSecContextBridge = {
            OpSecStatusFeed(
                lockOnHardenedAc = enabled && lockOnHardenedAc,
                hardenedLockActive = OpSecHardenedLock.isLocked,
                hardenedLockOverridden = OpSecHardenedLock.isSessionOverridden,
                isTrustedFabricServer = runCatching { OpSecPolicy.isTrustedFabricActive() }.getOrDefault(false),
                officialAccount = OpSecPolicy.isOfficialAuthenticatedAccount(),
                accountProfile = OpSecPolicy.effectiveAccountProfile(),
                counters = OpSecCounters.snapshot(),
            )
        }
        ServerObserver.onServerContextUpdated = { ctx ->
            OpSecHardenedLock.onContextUpdated(ctx)
            ChestMemoryPartitioner.onServerContextUpdated(ctx)
        }
        OpSecHardenedLock.ensureRegistered()
        ServerObserver.refreshServerContext()
    }

    fun toSettingsSnapshot(): OpSecSettingsSnapshot = OpSecSettingsSnapshot(
        enabled = enabled,
        stealthMode = stealthMode,
        accountProfileMode = accountProfileMode,
        lockOnHardenedAc = lockOnHardenedAc,
        stripKnownPacks = stripKnownPacks,
        blockFabricChannels = blockFabricChannels,
        vanillaTranslationSandbox = vanillaTranslationSandbox,
        blockResourcePackSsrf = blockResourcePackSsrf,
        stripPackHttpMetadata = stripPackHttpMetadata,
        isolatePackCachePerServer = isolatePackCachePerServer,
        isolateServerCookies = isolateServerCookies,
        blockServerCookies = blockServerCookies,
        blockMojangTelemetry = blockMojangTelemetry,
        opportunisticUnsignedChat = opportunisticUnsignedChat,
        trustedFabricServers = parsedTrustedServers(),
        trustedFabricChannels = parsedTrustedChannels(),
    )

    fun parsedTrustedServers(): Set<String> = parseCsvEntries(trustedFabricServers)

    fun parsedTrustedChannels(): Set<String> = parseCsvEntries(trustedFabricChannels)

    fun addTrustedServer(rawServer: String): Boolean {
        val cleaned = rawServer.trim().lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return false
        val entries = LinkedHashSet(parsedTrustedServers())
        val added = entries.add(cleaned)
        if (added) {
            trustedFabricServers = entries.joinToString(",")
        }
        return added
    }

    fun removeTrustedServer(rawServer: String): Boolean {
        val cleaned = rawServer.trim().lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return false
        val normalized = PassiveFingerprintAnalyzer.normalizeEndpointKey(cleaned)
        val entries = LinkedHashSet(parsedTrustedServers())
        val removed = entries.removeIf { existing ->
            existing == cleaned ||
                (normalized.isNotEmpty() && PassiveFingerprintAnalyzer.normalizeEndpointKey(existing) == normalized)
        }
        if (removed) {
            trustedFabricServers = entries.joinToString(",")
        }
        return removed
    }

    private fun parseCsvEntries(raw: String): Set<String> = raw
        .splitToSequence(',')
        .map { it.trim().lowercase(Locale.ROOT) }
        .filterTo(LinkedHashSet()) { it.isNotEmpty() }
}

internal object OpSecCommandRegistrar {
    private val overrideSuggestions = suggestions<ClientCommandSource> { listOf("on", "off") }
    private val modeSuggestions = suggestions<ClientCommandSource> { listOf("vanilla", "trusted", "passthrough") }

    fun register(scope: CmdLiteralScope, say: (Component) -> Unit) {
        scope.literal("opsec") {
            exec {
                OpSecCliHandlers.reportStatus(say)
                1
            }
            literal("status") {
                exec {
                    OpSecCliHandlers.reportStatus(say)
                    1
                }
            }
            registerOverrideSubcommand(this, say)
            registerTrustSubcommand(this, say)
            registerModeSubcommand(this, say)
        }
    }

    private fun registerOverrideSubcommand(scope: CmdLiteralScope, say: (Component) -> Unit) {
        scope.literal("override") {
            exec {
                check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
                OpSecCliHandlers.toggleOverride(say)
                1
            }
            argument("state", ClientStringArgumentType.word(), overrideSuggestions) { stateArg ->
                exec { ctx ->
                    check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
                    OpSecCliHandlers.setOverride(ctx.get(stateArg), say)
                    1
                }
            }
        }
    }

    private fun registerTrustSubcommand(scope: CmdLiteralScope, say: (Component) -> Unit) {
        scope.literal("trust") {
            exec {
                OpSecCliHandlers.listTrusted(say)
                1
            }
            literal("list") {
                exec {
                    OpSecCliHandlers.listTrusted(say)
                    1
                }
            }
            literal("add") {
                exec {
                    check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
                    OpSecCliHandlers.modifyTrusted(rawTarget = null, add = true, say = say)
                    1
                }
                argument("server", ClientStringArgumentType.word()) { serverArg ->
                    exec { ctx ->
                        check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
                        OpSecCliHandlers.modifyTrusted(rawTarget = ctx.get(serverArg), add = true, say = say)
                        1
                    }
                }
            }
            literal("remove") {
                exec {
                    check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
                    OpSecCliHandlers.modifyTrusted(rawTarget = null, add = false, say = say)
                    1
                }
                argument("server", ClientStringArgumentType.word()) { serverArg ->
                    exec { ctx ->
                        check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
                        OpSecCliHandlers.modifyTrusted(rawTarget = ctx.get(serverArg), add = false, say = say)
                        1
                    }
                }
            }
        }
    }

    private fun registerModeSubcommand(scope: CmdLiteralScope, say: (Component) -> Unit) {
        scope.literal("mode") {
            argument("mode", ClientStringArgumentType.word(), modeSuggestions) { modeArg ->
                exec { ctx ->
                    check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
                    OpSecCliHandlers.setMode(ctx.get(modeArg), say)
                    1
                }
            }
        }
    }
}

internal object OpSecCliHandlers {

    fun buildStatusLines(
        ctx: ServerContextSnapshot,
        effectiveMode: OpSecMode,
        configuredMode: OpSecMode,
        lockReason: String?,
    ): List<String> {
        val endpoint = if (ctx.isSingleplayer) "Singleplayer" else ctx.endpointKey.ifBlank { "Disconnected" }
        val brandPart = ctx.rawBrand?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
        val spoofBadge = if (ctx.brandSpoofSuspected) " [Spoofed Brand?]" else ""
        val lockText = when {
            ctx.hardenedLockActive -> "ACTIVE (${lockReason ?: "passive overlays only"})"
            ctx.hardenedLockOverridden -> "OVERRIDDEN (current session)"
            else -> "INACTIVE"
        }
        val pingRate = String.format(Locale.ROOT, "%.1f", ctx.pingAnalysis.pingsPerSecond)
        val dualTag = if (ctx.pingAnalysis.hasInterleavedDualStream) ", dual-stream" else ""
        val acText = ctx.detectedAntiCheat ?: if (ctx.pingAnalysis.activeTransactionAcDetected) "Transaction AC" else "None"
        val chatText = if (ctx.enforcesSecureChat) "Signed (RSA)" else "Unsigned"
        val onlineText = ctx.onlineMode?.toString() ?: "unknown"
        val enchantText = ctx.enchantMode ?: "Unknown"
        val c = ctx.blockedProbes
        return listOf(
            "=== OpSec & ServerContext ===",
            "Server: $endpoint | Software: ${ctx.inferredSoftware.displayName}$brandPart$spoofBadge",
            "Posture: ${ctx.posture.displayName} | Mode: ${effectiveMode.tag} (configured: ${configuredMode.tag})",
            "Account Profile: ${ctx.accountProfile.displayName} (official=${ctx.officialAccount})",
            "Hardened Lock: $lockText",
            "Ping Cadence: $pingRate/s (40t: ${ctx.pingAnalysis.initial40TickPings}, " +
                "streams: ${ctx.pingAnalysis.distinctNegativeStreams}$dualTag) | AC: $acText",
            "Chat: $chatText | Online: $onlineText | Enchant: $enchantText | Epoch: ${ctx.sessionTransferEpoch}",
            "Blocked: packs=${c.strippedKnownPacks} ch=${c.blockedChannels} rewrites=${c.rewrittenChannelPayloads} " +
                "ssrf=${c.blockedSsrfUrls} cache=${c.isolatedCachePaths} cookies=${c.isolatedCookies}/${c.blockedCookies} " +
                "sign=${c.sandboxedTranslations} chatKey=${c.suppressedChatSessions} " +
                "telemetry=${c.blockedTelemetryEvents} dialog=${c.guardedDialogs}",
        )
    }

    fun reportStatus(say: (Component) -> Unit) {
        val ctx = ServerObserver.serverContext
        val lines = buildStatusLines(
            ctx = ctx,
            effectiveMode = OpSecPolicy.effectiveMode(ctx),
            configuredMode = ModuleOpSec.stealthMode,
            lockReason = OpSecHardenedLock.lockReason(),
        )
        for (line in lines) {
            say(regular(line))
        }
    }

    fun toggleOverride(say: (Component) -> Unit) {
        val next = !OpSecHardenedLock.isSessionOverridden
        applyOverride(next, say)
    }

    fun setOverride(rawState: String, say: (Component) -> Unit) {
        val enabled = when (rawState.trim().lowercase(Locale.ROOT)) {
            "on", "true", "enable", "enabled", "1" -> true
            "off", "false", "disable", "disabled", "0" -> false
            else -> {
                say(markAsError("Invalid override state '$rawState'. Expected: on or off."))
                return
            }
        }
        applyOverride(enabled, say)
    }

    fun listTrusted(say: (Component) -> Unit) {
        val servers = ModuleOpSec.parsedTrustedServers()
        val channels = ModuleOpSec.parsedTrustedChannels()
        if (servers.isEmpty()) {
            say(regular("Trusted Fabric servers: ").append(warning("none")))
        } else {
            say(regular("Trusted Fabric servers (${servers.size}): ").append(variable(servers.joinToString(", "))))
        }
        say(regular("Trusted Fabric channels: ").append(variable(channels.joinToString(", ").ifEmpty { "none" })))
    }

    fun modifyTrusted(rawTarget: String?, add: Boolean, say: (Component) -> Unit) {
        val target = resolveTrustTarget(rawTarget)
        if (target == null) {
            say(markAsError("No multiplayer server connected. Specify a host[:port] or join a server first."))
            return
        }
        if (add) {
            val changed = ModuleOpSec.addTrustedServer(target)
            if (changed) {
                say(regular("Added ").append(variable(target)).append(regular(" to TrustedFabricServers.")))
            } else {
                say(warning("Server '$target' is already in TrustedFabricServers."))
            }
        } else {
            val changed = ModuleOpSec.removeTrustedServer(target)
            if (changed) {
                say(regular("Removed ").append(variable(target)).append(regular(" from TrustedFabricServers.")))
            } else {
                say(warning("Server '$target' was not in TrustedFabricServers."))
            }
        }
    }

    fun setMode(rawMode: String, say: (Component) -> Unit) {
        val parsed = when (rawMode.trim().lowercase(Locale.ROOT)) {
            "vanilla", "vanillastealth", "stealth" -> OpSecMode.VANILLA_STEALTH
            "trusted", "trustedfabric", "fabric" -> OpSecMode.TRUSTED_FABRIC
            "passthrough", "off", "disabled" -> OpSecMode.PASSTHROUGH
            else -> {
                say(markAsError("Unknown OpSec mode '$rawMode'. Expected: vanilla, trusted, or passthrough."))
                return
            }
        }
        ModuleOpSec.stealthMode = parsed
        val effective = OpSecPolicy.effectiveMode()
        say(
            regular("OpSec stealth mode set to ")
                .append(variable(parsed.tag))
                .append(regular(" (effective on this server: ${effective.tag})")),
        )
    }

    private fun applyOverride(enabled: Boolean, say: (Component) -> Unit) {
        OpSecHardenedLock.setSessionOverride(enabled)
        val badge = if (enabled) {
            "ON (unlocked for current session)".asText().withStyle(ChatFormatting.YELLOW)
        } else {
            "OFF (Hardened AC lock armed)".asText().withStyle(ChatFormatting.GREEN)
        }
        say(regular("OpSec Hardened AC lock override: ").append(badge))
    }

    private fun resolveTrustTarget(rawTarget: String?): String? {
        val explicit = rawTarget?.trim()?.takeIf { it.isNotEmpty() }
        if (explicit != null) return explicit.lowercase(Locale.ROOT)
        val ctx = ServerObserver.serverContext
        if (ctx.isSingleplayer || ctx.endpointKey.isBlank()) return null
        return ctx.endpointKey
    }
}
