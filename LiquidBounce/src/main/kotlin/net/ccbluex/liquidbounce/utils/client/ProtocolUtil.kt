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
@file:Suppress("TooManyFunctions")

package net.ccbluex.liquidbounce.utils.client

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.ProtocolVersionChangeEvent
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolCompatSummary
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolEra
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolSessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.protocol.ProtocolEraClassifier
import net.ccbluex.liquidbounce.utils.client.vfp.VfpCompatibility
import net.ccbluex.liquidbounce.utils.client.vfp.VfpCompatibility1_8
import net.ccbluex.liquidbounce.utils.client.vfp.VfpSettingsBridge
import net.minecraft.SharedConstants
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket

// Only runs once; keeps all com.viaversion.* references isolated inside the vfp package
val usesViaFabricPlus = runCatching {
    Class.forName("com.viaversion.viafabricplus.ViaFabricPlus")

    // Register ViaFabricPlus protocol version change callback (returns false when VFP runtime is uninitialized)
    VfpCompatibility.INSTANCE.unsafeRegisterProtocolChangeCallback { oldVersion, newVersion ->
        runCatching {
            mc.execute {
                mc.updateTitle()
            }
        }
        runCatching {
            EventManager.callEvent(
                ProtocolVersionChangeEvent(
                    oldVersion = oldVersion.name,
                    newVersion = newVersion.name,
                    protocolId = newVersion.version,
                )
            )
        }
        runCatching {
            ServerObserver.refreshServerContext()
        }
    }
}.getOrDefault(false)

/**
 * Native Minecraft protocol version (`26.2`, protocol `776`).
 */
val defaultProtocolVersion = ClientProtocolVersion(
    SharedConstants.getCurrentVersion().name(),
    SharedConstants.getCurrentVersion().protocolVersion()
)

/**
 * Globally selected ViaFabricPlus protocol version (may be `Auto Detect` or `Bedrock`).
 */
val protocolVersion: ClientProtocolVersion
    get() = runCatching {
        if (usesViaFabricPlus) {
            return@runCatching VfpCompatibility.INSTANCE.unsafeGetProtocolVersion() ?: defaultProtocolVersion
        } else {
            return@runCatching defaultProtocolVersion
        }
    }.onFailure {
        logger.error("Failed to get protocol version", it)
    }.getOrDefault(defaultProtocolVersion)

/**
 * Effective active protocol version resolved connection-first (`getTargetVersion(Connection)`),
 * falling back to global selection and finally [defaultProtocolVersion].
 */
val activeProtocolVersion: ClientProtocolVersion
    get() = runCatching {
        if (usesViaFabricPlus) {
            return@runCatching VfpCompatibility.INSTANCE.unsafeGetActiveProtocolVersion() ?: protocolVersion
        } else {
            return@runCatching defaultProtocolVersion
        }
    }.onFailure {
        logger.error("Failed to get active protocol version", it)
    }.getOrDefault(defaultProtocolVersion)

val protocolVersions: Array<ClientProtocolVersion>
    get() = runCatching {
        if (usesViaFabricPlus) {
            return@runCatching VfpCompatibility.INSTANCE.unsafeGetProtocolVersions()
        } else {
            return@runCatching arrayOf(defaultProtocolVersion)
        }
    }.onFailure {
        logger.error("Failed to get protocol versions", it)
    }.getOrDefault(arrayOf(defaultProtocolVersion))

@JvmRecord
data class ClientProtocolVersion(val name: String, val version: Int)

@JvmRecord
data class ProtocolEntry(
    val name: String,
    val version: Int,
    val type: String,
    val isAutoDetect: Boolean = false,
    val isBedrock: Boolean = false,
    val isNative: Boolean = false,
)

fun getProtocolEntries(includeLegacy: Boolean = false): List<ProtocolEntry> = runCatching {
    if (usesViaFabricPlus) {
        VfpCompatibility.INSTANCE.unsafeGetProtocolEntries(includeLegacy)
    } else {
        listOf(
            ProtocolEntry(
                name = defaultProtocolVersion.name,
                version = defaultProtocolVersion.version,
                type = "RELEASE",
                isAutoDetect = false,
                isBedrock = false,
                isNative = true,
            )
        )
    }
}.onFailure {
    logger.error("Failed to get protocol entries", it)
}.getOrDefault(
    listOf(
        ProtocolEntry(
            name = defaultProtocolVersion.name,
            version = defaultProtocolVersion.version,
            type = "RELEASE",
            isAutoDetect = false,
            isBedrock = false,
            isNative = true,
        )
    )
)

val isBedrockProtocol: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isBedrock
        }
    }.onFailure {
        logger.error("Failed to check if active protocol is Bedrock", it)
    }.getOrDefault(false)

fun isServerBedrock(serverData: ServerData?): Boolean = runCatching {
    usesViaFabricPlus && VfpCompatibility.INSTANCE.unsafeIsServerBedrock(serverData)
}.onFailure {
    logger.error("Failed to check if server targets Bedrock", it)
}.getOrDefault(false)

fun isServerAutoDetect(serverData: ServerData?): Boolean = runCatching {
    usesViaFabricPlus && VfpCompatibility.INSTANCE.unsafeIsServerAutoDetect(serverData)
}.onFailure {
    logger.error("Failed to check if server uses Auto Detect", it)
}.getOrDefault(false)

val activeMaxChatLength: Int
    get() = runCatching {
        if (usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.unsafeGetMaxChatLength()
        } else {
            ProtocolEraClassifier.MODERN_MAX_CHAT_LENGTH
        }
    }.onFailure {
        logger.error("Failed to determine active max chat length", it)
    }.getOrDefault(ProtocolEraClassifier.MODERN_MAX_CHAT_LENGTH)

val isEqual1_8: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isEqual1_8
        }
    }.onFailure {
        logger.error("Failed to check if the server is using old combat", it)
    }.getOrDefault(false)

val isBlocksAttacksExisting: Boolean
    get() = isOlderThanOrEqual1_8 || isNewerThanOrEquals1_21_5

val isOlderThanOrEqual1_8: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isOlderThanOrEqual1_8
        }
    }.onFailure {
        logger.error("Failed to check if the server is using old combat", it)
    }.getOrDefault(false)

val isOlderThanOrEquals1_7_10: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isOlderThanOrEqual1_7_10
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.7.10-", it)
    }.getOrDefault(false)

val isNewerThanOrEquals1_16: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateNewerOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isNewerThanOrEqual1_16
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.16+", it)
    }.getOrDefault(true)

/**
 * Offhand cannot be used as a SWAP target in any container on 1.15.2 and below.
 *
 * https://github.com/ViaVersion/ViaFabricPlus/blame/b03638ee999f658856e8284f135bcbf55fc596a8/src/main/java/com/viaversion/viafabricplus/injection/mixin/features/interaction/container_clicking/MixinMultiPlayerGameMode.java#L101
 */
val isOlderThanOrEqual1_15_2: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isOlderThanOrEqual1_15_2
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.15.2", it)
    }.getOrDefault(false)

val isOlderThanOrEqual1_13_2: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isOlderThanOrEqual1_13_2
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.13.2", it)
    }.getOrDefault(false)

val isOlderThanOrEqual1_12_2: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isOlderThanOrEqual1_12_2
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.12.2", it)
    }.getOrDefault(false)

val isOlderThanOrEqual1_20_4: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isOlderThanOrEqual1_20_4
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.20.4", it)
    }.getOrDefault(false)

/**
 * 1.21 added rotation fields to [net.minecraft.network.protocol.game.ServerboundUseItemPacket].
 * Older protocols need the movement rotation packet to be sent before a use-item interaction.
 */
val isOlderThan1_21: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isOlderThan1_21
        }
    }.onFailure {
        logger.error("Failed to check if the server is using a pre-1.21 protocol", it)
    }.getOrDefault(false)

/**
 * Since 1.21.2 falling on slime block while sneaking won't cause damage.
 * (Yes this is a bug, not feature)
 */
val isOlderThan1_21_2: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isOlderThan1_21_2
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.21.2(3)", it)
    }.getOrDefault(false)

/**
 * 1.21.4 client + 1.8 server can block with sword,
 * but the [net.minecraft.world.item.ItemStack] has no
 * [net.minecraft.core.component.DataComponents.BLOCKS_ATTACKS]
 */
val isEqual1_21_4: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isEqual1_21_4
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.21.4", it)
    }.getOrDefault(false)

/**
 * Since 1.21.5 anything can be used to blocking
 */
val isNewerThanOrEquals1_21_5: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateNewerOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isNewerThanOrEqual1_21_5
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.21.5+", it)
    }.getOrDefault(true)

/**
 * Since 1.21.6 the [ServerboundPlayerCommandPacket.Action] removed 2 entries for sneaking
 */
val isNewerThanOrEquals1_21_6: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateNewerOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isNewerThanOrEqual1_21_6
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.21.6+", it)
    }.getOrDefault(true)

/**
 * Since 1.21.9 the byte format of [net.minecraft.world.phys.Vec3] have been rewritten
 * with [net.minecraft.network.LpVec3].
 */
val isNewerThanOrEquals1_21_9: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateNewerOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isNewerThanOrEqual1_21_9
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.21.9+", it)
    }.getOrDefault(true)

/**
 * Since 26.1 [net.minecraft.network.protocol.game.ServerboundInteractPacket] has only one mode
 * with entity and relative position (previous `INTERACT_AT`).
 */
val isOlderThanOrEquals1_21_11: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isOlderThanOrEqual1_21_11
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.21.11", it)
    }.getOrDefault(false)

val isOlderThanOrEqual1_11_1: Boolean
    get() = runCatching {
        ProtocolEraClassifier.evaluateOlderOrEqual(usesViaFabricPlus) {
            VfpCompatibility.INSTANCE.isOlderThanOrEqual1_11_1
        }
    }.onFailure {
        logger.error("Failed to check if the server is using 1.11.1", it)
    }.getOrDefault(false)

/**
 * Builds an immutable [ProtocolSessionSnapshot] combining native version, global selection,
 * active connection-first negotiated protocol, Bedrock/AutoDetect flags, era, and chat limit.
 */
fun activeProtocolSnapshot(compat: ProtocolCompatSummary = ProtocolCompatSummary()): ProtocolSessionSnapshot {
    val nativeVer = defaultProtocolVersion
    if (!usesViaFabricPlus) {
        return ProtocolSessionSnapshot(
            viaFabricPlusLoaded = false,
            nativeVersionName = nativeVer.name,
            nativeProtocolId = nativeVer.version,
            selectedVersionName = nativeVer.name,
            selectedProtocolId = nativeVer.version,
            activeVersionName = nativeVer.name,
            activeProtocolId = nativeVer.version,
            isTranslated = false,
            isBedrock = false,
            isAutoDetectSelected = false,
            isPerServerPinned = false,
            era = ProtocolEra.NATIVE_26_2,
            maxChatLength = ProtocolEraClassifier.MODERN_MAX_CHAT_LENGTH,
            compat = compat,
        )
    }

    val selected = protocolVersion
    val active = activeProtocolVersion
    val bedrock = isBedrockProtocol
    val autoDetect = runCatching { VfpCompatibility.INSTANCE.unsafeIsAutoDetectSelected() }.getOrDefault(false)
    val pinned = runCatching { VfpCompatibility.INSTANCE.unsafeIsCurrentServerPinned() }.getOrDefault(false)
    val translated = bedrock || active.version != nativeVer.version || active.name != nativeVer.name
    val era = ProtocolEraClassifier.classify(
        protocolId = active.version,
        versionName = active.name,
        isBedrock = bedrock,
        nativeProtocolId = nativeVer.version,
    )

    return ProtocolSessionSnapshot(
        viaFabricPlusLoaded = true,
        nativeVersionName = nativeVer.name,
        nativeProtocolId = nativeVer.version,
        selectedVersionName = selected.name,
        selectedProtocolId = selected.version,
        activeVersionName = active.name,
        activeProtocolId = active.version,
        isTranslated = translated,
        isBedrock = bedrock,
        isAutoDetectSelected = autoDetect,
        isPerServerPinned = pinned,
        era = era,
        maxChatLength = activeMaxChatLength,
        compat = compat,
    )
}

@JvmOverloads
fun selectProtocolVersion(protocolId: Int, protocolName: String? = null) {
    if (usesViaFabricPlus) {
        VfpCompatibility.INSTANCE.unsafeSelectProtocolVersion(protocolId, protocolName)
    } else {
        error("ViaFabricPlus is not loaded")
    }
}

fun getServerForcedProtocol(serverData: ServerData?): ProtocolEntry? = runCatching {
    if (usesViaFabricPlus) VfpCompatibility.INSTANCE.unsafeGetServerForcedProtocol(serverData) else null
}.getOrNull()

fun getServerTranslatingProtocol(serverData: ServerData?): ProtocolEntry? = runCatching {
    if (usesViaFabricPlus) VfpCompatibility.INSTANCE.unsafeGetServerTranslatingProtocol(serverData) else null
}.getOrNull()

fun setServerForcedProtocol(
    serverData: ServerData?,
    protocolId: Int?,
    protocolName: String? = null,
): Boolean = runCatching {
    if (usesViaFabricPlus) {
        VfpCompatibility.INSTANCE.unsafeSetServerForcedProtocol(serverData, protocolId, protocolName)
    } else {
        false
    }
}.onFailure {
    logger.error("Failed to set per-server forced protocol", it)
}.getOrDefault(false)

fun getVfpSettingsSnapshot(): VfpSettingsSnapshot = runCatching {
    if (usesViaFabricPlus) {
        VfpSettingsBridge.readSnapshot()
    } else {
        VfpSettingsSnapshot(available = false, version = null, implVersion = null, groups = emptyList())
    }
}.onFailure {
    logger.error("Failed to read ViaFabricPlus settings snapshot", it)
}.getOrElse {
    VfpSettingsSnapshot(available = false, version = null, implVersion = null, groups = emptyList())
}

fun updateVfpSetting(
    groupId: String,
    key: String,
    booleanValue: Boolean?,
    indexValue: Int?,
): VfpSettingDto? {
    if (!usesViaFabricPlus) return null
    return VfpSettingsBridge.applyUpdate(groupId, key, booleanValue, indexValue)
}

fun triggerVfpSettingButton(groupId: String, key: String): Boolean {
    if (!usesViaFabricPlus) return false
    return VfpSettingsBridge.triggerButton(groupId, key)
}

fun openVfpProtocolSelection() {
    if (!usesViaFabricPlus) {
        logger.error("ViaFabricPlus is not loaded")
        return
    }

    VfpCompatibility.INSTANCE.unsafeOpenVfpProtocolSelection()
}

fun openVfpSettings() {
    if (!usesViaFabricPlus) {
        logger.error("ViaFabricPlus is not loaded")
        return
    }

    VfpCompatibility.INSTANCE.unsafeOpenVfpSettings()
}

@Suppress("FunctionName")
fun send1_8SignUpdate(blockPos: BlockPos, lines: Array<String>) {
    require(usesViaFabricPlus) { "ViaFabricPlus is missing" }
    require(isEqual1_8) { "Not 1.8 protocol" }

    VfpCompatibility1_8.INSTANCE.sendSignUpdate(blockPos, lines)
}

@Suppress("FunctionName")
fun send1_8PlayerInput(sideways: Float, forward: Float, jumping: Boolean, sneaking: Boolean) {
    require(usesViaFabricPlus) { "ViaFabricPlus is missing" }
    require(isEqual1_8) { "Not 1.8 protocol" }

    VfpCompatibility1_8.INSTANCE.sendPlayerInput(sideways, forward, jumping, sneaking)
}
