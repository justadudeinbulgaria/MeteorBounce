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

import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecMode
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.fabricmc.fabric.impl.networking.CommonRegisterPayload
import net.fabricmc.fabric.impl.networking.CommonVersionPayload
import net.fabricmc.fabric.impl.networking.RegistrationPayload
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket
import net.minecraft.network.protocol.common.custom.BrandPayload
import net.minecraft.network.protocol.configuration.ServerboundSelectKnownPacks
import net.minecraft.server.packs.repository.KnownPack
import java.util.Locale

/**
 * Decision produced by [OpSecNetworkFilter.filterOutgoingCustomPayload].
 */
sealed interface OutgoingPayloadDecision {
    data object Allow : OutgoingPayloadDecision
    data object Drop : OutgoingPayloadDecision
    data class Replace(val packet: ServerboundCustomPayloadPacket) : OutgoingPayloadDecision
}

/**
 * Pure protocol-level OpSec filter synchronizing client brand, `SelectKnownPacks`,
 * Fabric registration/version/sync channels, and opportunistic unsigned chat sessions.
 */
object OpSecNetworkFilter {

    private const val VANILLA_NAMESPACE = "minecraft"
    private const val FABRIC_REGISTRY_SYNC = "fabric:registry/sync"

    private val fabricNegotiationChannels = setOf("c:version", "c:register")
    private val vanillaStealthBlockedChannels = setOf(
        "minecraft:register",
        "minecraft:unregister",
        "c:register",
        "c:version",
        FABRIC_REGISTRY_SYNC
    )

    /**
     * Resolves the outgoing client brand string via [OpSecPolicy.resolveClientBrand].
     */
    @JvmOverloads
    fun resolveClientBrand(
        original: String,
        ctx: ServerContextSnapshot = ServerObserver.serverContext,
        spooferRunning: Boolean? = null,
        spooferBrand: ((String) -> String)? = null
    ): String = OpSecPolicy.resolveClientBrand(
        original = original,
        ctx = ctx,
        spooferRunning = spooferRunning,
        spooferBrand = spooferBrand
    )

    /**
     * Filters `KnownPack` lists (before `KnownPacksManager.trySelectingPacks` and on outbound
     * `ServerboundSelectKnownPacks`) to prevent Fabric/mod resource pack disclosure.
     */
    @JvmOverloads
    fun filterKnownPacks(
        packs: List<KnownPack>,
        ctx: ServerContextSnapshot = ServerObserver.serverContext
    ): List<KnownPack> {
        val settings = OpSecPolicy.current()
        if (!settings.enabled || !settings.stripKnownPacks) return packs

        val mode = OpSecPolicy.effectiveMode(ctx)
        if (mode == OpSecMode.PASSTHROUGH) return packs

        val trustedNamespaces = if (mode == OpSecMode.TRUSTED_FABRIC) {
            OpSecPolicy.trustedPackNamespaces(settings.trustedFabricChannels)
        } else {
            emptySet()
        }

        val filtered = packs.filter { pack ->
            pack.isVanilla || pack.namespace().lowercase(Locale.ROOT) in trustedNamespaces
        }
        val removed = packs.size - filtered.size
        if (removed > 0) {
            OpSecCounters.increment(OpSecCounterKind.STRIPPED_KNOWN_PACKS, removed.toLong())
        }
        return filtered
    }

    /**
     * Evaluates an outbound [ServerboundCustomPayloadPacket], dropping Fabric/mod channels
     * in `VANILLA_STEALTH` and rewriting registration payloads in `TRUSTED_FABRIC`.
     */
    @JvmOverloads
    fun filterOutgoingCustomPayload(
        packet: ServerboundCustomPayloadPacket,
        ctx: ServerContextSnapshot = ServerObserver.serverContext
    ): OutgoingPayloadDecision {
        val settings = OpSecPolicy.current()
        if (!settings.enabled || !settings.blockFabricChannels) return OutgoingPayloadDecision.Allow

        val mode = OpSecPolicy.effectiveMode(ctx)
        if (mode == OpSecMode.PASSTHROUGH) return OutgoingPayloadDecision.Allow

        val payload = packet.payload()
        if (payload is BrandPayload) return OutgoingPayloadDecision.Allow

        return if (mode == OpSecMode.VANILLA_STEALTH) {
            filterVanillaStealthPayload(payload.type().id.toString(), payload.type().id.namespace)
        } else {
            filterTrustedFabricPayload(packet, settings, ctx)
        }
    }

    /**
     * Returns `true` when profile key-pair preparation and `setKeyPair` should be suppressed
     * because the multiplayer server does not enforce signed chat.
     */
    @JvmOverloads
    fun shouldSuppressChatSessionUpdate(
        enforcesSecureChat: Boolean = ServerObserver.serverContext.enforcesSecureChat,
        isSingleplayer: Boolean = ServerObserver.serverContext.isSingleplayer
    ): Boolean {
        if (isSingleplayer) return false
        val settings = OpSecPolicy.current()
        return settings.enabled && settings.opportunisticUnsignedChat && !enforcesSecureChat
    }

    /**
     * Unified entry point invoked by `MixinConnection` for outbound multiplayer packets.
     * Returns `null` to drop the packet, a replacement packet, or the original [packet].
     *
     * Note: `ServerboundChatSessionUpdatePacket` is intentionally NOT dropped post-mutation here;
     * unsigned chat suppression is enforced upstream in `ClientPacketListener.handleLogin` and
     * `ClientPacketListener.setKeyPair` before `chatSession` or `signedMessageEncoder` are set.
     */
    @JvmOverloads
    fun filterOutgoingPacket(
        packet: Packet<*>,
        ctx: ServerContextSnapshot = ServerObserver.serverContext
    ): Packet<*>? = when (packet) {
        is ServerboundCustomPayloadPacket -> when (val decision = filterOutgoingCustomPayload(packet, ctx)) {
            OutgoingPayloadDecision.Allow -> packet
            OutgoingPayloadDecision.Drop -> null
            is OutgoingPayloadDecision.Replace -> decision.packet
        }
        is ServerboundSelectKnownPacks -> {
            val filtered = filterKnownPacks(packet.knownPacks(), ctx)
            if (filtered.size == packet.knownPacks().size) packet else ServerboundSelectKnownPacks(filtered)
        }
        else -> packet
    }

    private fun filterVanillaStealthPayload(rawChannelId: String, rawNamespace: String): OutgoingPayloadDecision {
        val channelId = rawChannelId.lowercase(Locale.ROOT)
        val namespace = rawNamespace.lowercase(Locale.ROOT)
        if (channelId in vanillaStealthBlockedChannels || namespace != VANILLA_NAMESPACE) {
            OpSecCounters.increment(OpSecCounterKind.BLOCKED_CHANNELS)
            return OutgoingPayloadDecision.Drop
        }
        return OutgoingPayloadDecision.Allow
    }

    private fun filterTrustedFabricPayload(
        packet: ServerboundCustomPayloadPacket,
        settings: OpSecSettingsSnapshot,
        ctx: ServerContextSnapshot
    ): OutgoingPayloadDecision = when (val payload = packet.payload()) {
        is CommonVersionPayload -> OutgoingPayloadDecision.Allow
        is RegistrationPayload -> rewriteRegistrationPayload(payload, settings.trustedFabricChannels, ctx)
        is CommonRegisterPayload -> rewriteCommonRegisterPayload(payload, settings.trustedFabricChannels, ctx)
        else -> {
            val id = payload.type().id
            val allowed = id.namespace.equals(VANILLA_NAMESPACE, ignoreCase = true) ||
                isChannelTrusted(id.toString(), settings.trustedFabricChannels, ctx.decodedServerChannels)
            if (allowed) {
                OutgoingPayloadDecision.Allow
            } else {
                OpSecCounters.increment(OpSecCounterKind.BLOCKED_CHANNELS)
                OutgoingPayloadDecision.Drop
            }
        }
    }

    private fun rewriteRegistrationPayload(
        payload: RegistrationPayload,
        trustedPrefixes: Set<String>,
        ctx: ServerContextSnapshot
    ): OutgoingPayloadDecision {
        val originalChannels = payload.channels()
        val kept = originalChannels.filter { id ->
            val lower = id.toString().lowercase(Locale.ROOT)
            lower in fabricNegotiationChannels ||
                isChannelTrusted(lower, trustedPrefixes, ctx.decodedServerChannels)
        }
        if (kept.isEmpty()) {
            OpSecCounters.increment(OpSecCounterKind.BLOCKED_CHANNELS)
            return OutgoingPayloadDecision.Drop
        }
        if (kept.size == originalChannels.size) return OutgoingPayloadDecision.Allow

        OpSecCounters.increment(OpSecCounterKind.REWRITTEN_CHANNEL_PAYLOADS)
        OpSecCounters.increment(OpSecCounterKind.BLOCKED_CHANNELS, (originalChannels.size - kept.size).toLong())
        return OutgoingPayloadDecision.Replace(
            ServerboundCustomPayloadPacket(RegistrationPayload(payload.type(), kept))
        )
    }

    private fun rewriteCommonRegisterPayload(
        payload: CommonRegisterPayload,
        trustedPrefixes: Set<String>,
        ctx: ServerContextSnapshot
    ): OutgoingPayloadDecision {
        val originalChannels = payload.channels()
        val kept = originalChannels.filterTo(LinkedHashSet()) { id ->
            isChannelTrusted(id.toString(), trustedPrefixes, ctx.decodedServerChannels)
        }
        if (kept.size == originalChannels.size) return OutgoingPayloadDecision.Allow

        OpSecCounters.increment(OpSecCounterKind.REWRITTEN_CHANNEL_PAYLOADS)
        OpSecCounters.increment(OpSecCounterKind.BLOCKED_CHANNELS, (originalChannels.size - kept.size).toLong())
        // Never drop CommonRegisterPayload in TRUSTED_FABRIC: Fabric's CommonRegisterConfigurationTask
        // awaits this reply during Configuration; returning an empty set completes handshake safely.
        return OutgoingPayloadDecision.Replace(
            ServerboundCustomPayloadPacket(CommonRegisterPayload(payload.version(), payload.protocol(), kept))
        )
    }

    private fun isChannelTrusted(
        channelId: String,
        trustedPrefixes: Set<String>,
        serverChannels: Set<String>
    ): Boolean {
        val lower = channelId.lowercase(Locale.ROOT)
        if (OpSecPolicy.matchesTrustedChannel(lower, trustedPrefixes)) return true
        return lower == FABRIC_REGISTRY_SYNC && serverChannels.any { it.equals(FABRIC_REGISTRY_SYNC, ignoreCase = true) }
    }

}
