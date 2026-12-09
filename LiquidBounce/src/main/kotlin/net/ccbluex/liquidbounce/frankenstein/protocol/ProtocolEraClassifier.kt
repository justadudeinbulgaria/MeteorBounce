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

import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolEra

/**
 * Pure, headless-testable classifier mapping active Minecraft protocol versions into
 * high-level [ProtocolEra] buckets and fallback version predicates.
 */
object ProtocolEraClassifier {

    const val NATIVE_26_2_PROTOCOL_ID = 776
    const val PROTOCOL_1_21_2 = 768
    const val PROTOCOL_1_21 = 767
    const val PROTOCOL_1_20_5 = 766
    const val PROTOCOL_1_20_4 = 765
    const val PROTOCOL_1_16 = 735
    const val PROTOCOL_1_14 = 477
    const val PROTOCOL_1_13 = 393
    const val PROTOCOL_1_12_2 = 340
    const val PROTOCOL_1_9_3 = 110
    const val PROTOCOL_1_9 = 107
    const val PROTOCOL_1_8 = 47

    const val LEGACY_MAX_CHAT_LENGTH = 100
    const val MODERN_MAX_CHAT_LENGTH = 256
    const val BEDROCK_MAX_CHAT_LENGTH = 512

    fun classify(
        protocolId: Int,
        versionName: String,
        isBedrock: Boolean,
        nativeProtocolId: Int = NATIVE_26_2_PROTOCOL_ID,
    ): ProtocolEra = when {
        isBedrock || versionName.contains("bedrock", ignoreCase = true) -> ProtocolEra.BEDROCK
        protocolId >= nativeProtocolId -> ProtocolEra.NATIVE_26_2
        protocolId >= PROTOCOL_1_21 -> ProtocolEra.MODERN_1_21
        protocolId >= PROTOCOL_1_16 -> ProtocolEra.POST_1_16
        protocolId >= PROTOCOL_1_13 -> ProtocolEra.SWIM_1_13_TO_1_15
        protocolId >= PROTOCOL_1_9 -> ProtocolEra.COMBAT_1_9_TO_1_12
        else -> ProtocolEra.LEGACY_1_8_OR_OLDER
    }

    fun defaultMaxChatLength(protocolId: Int, isBedrock: Boolean): Int = when {
        isBedrock -> BEDROCK_MAX_CHAT_LENGTH
        protocolId in 0..PROTOCOL_1_9_3 -> LEGACY_MAX_CHAT_LENGTH
        else -> MODERN_MAX_CHAT_LENGTH
    }

    /**
     * Native client `26.2` is newer than all legacy/1.16/1.21.x checks: when ViaFabricPlus is
     * absent, `isNewerThanOrEqual*` MUST evaluate to `true`.
     */
    fun evaluateNewerOrEqual(viaFabricPlusLoaded: Boolean, vfpCheck: () -> Boolean): Boolean =
        !viaFabricPlusLoaded || vfpCheck()

    /**
     * Native client `26.2` is never older than or equal to historical protocol versions when
     * ViaFabricPlus is absent.
     */
    fun evaluateOlderOrEqual(viaFabricPlusLoaded: Boolean, vfpCheck: () -> Boolean): Boolean =
        viaFabricPlusLoaded && vfpCheck()

    /**
     * Resolves connection-first active protocol selection without touching Minecraft singletons:
     * prefers a valid non-auto-detect connection protocol, else valid non-auto-detect global
     * protocol, else native fallback.
     */
    fun <T> resolveConnectionFirst(
        connectionProtocol: T?,
        globalProtocol: T?,
        nativeFallback: T,
        isUsable: (T) -> Boolean,
    ): T = when {
        connectionProtocol != null && isUsable(connectionProtocol) -> connectionProtocol
        globalProtocol != null && isUsable(globalProtocol) -> globalProtocol
        else -> nativeFallback
    }
}
