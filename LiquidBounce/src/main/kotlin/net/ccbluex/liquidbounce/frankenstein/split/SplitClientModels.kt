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
package net.ccbluex.liquidbounce.frankenstein.split

import net.ccbluex.liquidbounce.features.misc.proxy.Proxy

private const val DEFAULT_SECONDARY_HEAP_MB = 3072

/**
 * Role of the current client process within a Split Client session.
 */
enum class SplitRole {
    STANDALONE,
    PRIMARY,
    SECONDARY,
}

/**
 * Window tiling layout for a Primary + Secondary split pair.
 */
enum class SplitLayout {
    SIDE_BY_SIDE_50_50,
    TOP_BOTTOM_50_50,
    MAIN_70_ALT_30,
}

/**
 * Connection and lifecycle state of the Split Client peer link.
 */
enum class SplitLifecycleState {
    IDLE,
    SPAWNING,
    HANDSHAKING,
    LINKED,
    DISCONNECTED,
    ERROR,
}

/**
 * High-level companion movement/tasking mode active on the Secondary client.
 */
enum class SplitCompanionMode {
    IDLE,
    FOLLOW_MAIN,
    HOLD_POSITION,
    CUSTOM_TASK,
}

/**
 * Account provisioning mode for launching a Secondary client.
 */
enum class SplitAccountMode {
    CRACKED,
    SAVED_ALT,
}

/**
 * Logical screen-coordinate rectangle used for GLFW window placement.
 */
data class SplitRect(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
)

/**
 * Launch configuration requested from Primary UI or CLI to start a Secondary instance.
 */
@Suppress("LongParameterList")
data class SplitLaunchRequest(
    val slotId: String = "alt-1",
    val layout: SplitLayout = SplitLayout.SIDE_BY_SIDE_50_50,
    val swapSides: Boolean = false,
    val borderless: Boolean = false,
    val focusFollowsAudio: Boolean = true,
    val secondaryHeapMb: Int = DEFAULT_SECONDARY_HEAP_MB,
    val accountMode: SplitAccountMode = SplitAccountMode.CRACKED,
    val offlineUsername: String? = null,
    val savedAccountId: Int? = null,
    val proxyId: Int? = null,
    val autoJoinCurrentWorld: Boolean = false,
    val autoVaultLogin: Boolean = false,
)

/**
 * In-memory account bootstrap delivered exclusively over the authenticated loopback handshake.
 */
data class SplitAccountBootstrap(
    val mode: SplitAccountMode,
    val username: String,
    val uuid: String?,
    val accessToken: String?,
    val accountType: String?,
    val onlineUuid: Boolean = false,
)

/**
 * One-time bootstrap configuration returned by Primary to Secondary during registration.
 */
@Suppress("LongParameterList")
data class SplitBootstrapPayload(
    val primaryPort: Int,
    val layout: SplitLayout,
    val swapSides: Boolean,
    val borderless: Boolean,
    val focusFollowsAudio: Boolean,
    val targetRect: SplitRect?,
    val proxy: Proxy?,
    val account: SplitAccountBootstrap,
    val autoJoinServerAddress: String?,
    val autoJoinForcedProtocol: Int?,
    val autoJoinLanPort: Int?,
    val autoVaultLogin: Boolean,
)

/**
 * Live telemetry snapshot streamed from Secondary to Primary.
 */
@Suppress("LongParameterList")
data class SplitPeerTelemetry(
    val pid: Long,
    val username: String,
    val onlineAccount: Boolean,
    val connectedServer: String?,
    val isLanWorld: Boolean,
    val dimension: String?,
    val x: Double?,
    val y: Double?,
    val z: Double?,
    val health: Float?,
    val maxHealth: Float?,
    val absorption: Float?,
    val hunger: Int?,
    val companionMode: SplitCompanionMode,
    val activeTaskLabel: String?,
    val proxySummary: String?,
    val protocolSummary: String?,
    val opSecLocked: Boolean,
    val windowFocused: Boolean,
    val updatedAtMs: Long,
)

/**
 * Commands dispatched from Primary to Secondary over the authenticated loopback channel.
 */
enum class SplitCommandType {
    JOIN_SERVER,
    JOIN_LAN,
    VAULT_LOGIN,
    FOLLOW_MAIN,
    COME_HERE,
    HOLD_POSITION,
    STOP_ALL,
    BARITONE_CMD,
    GOAL_CMD,
    TOGGLE_MODULE,
    SEND_CHAT,
    UPDATE_WINDOW,
    FOCUS_WINDOW,
    DISCONNECT,
    SHUTDOWN,
    PEER_DETACH,
    PEER_SELF_DESTRUCT,
}

/**
 * Command payload sent from Primary to Secondary.
 */
@Suppress("LongParameterList")
data class SplitPeerCommand(
    val type: SplitCommandType,
    val serverAddress: String? = null,
    val forcedProtocolVersion: Int? = null,
    val lanPort: Int? = null,
    val targetX: Double? = null,
    val targetY: Double? = null,
    val targetZ: Double? = null,
    val targetDimension: String? = null,
    val followRadius: Double? = null,
    val textArg: String? = null,
    val boolArg: Boolean? = null,
    val layout: SplitLayout? = null,
    val swapSides: Boolean? = null,
    val borderless: Boolean? = null,
    val focusFollowsAudio: Boolean? = null,
    val targetRect: SplitRect? = null,
    val vaultUsername: String? = null,
    val vaultPassword: String? = null,
)

/**
 * Synchronous response returned by Secondary after handling a [SplitPeerCommand].
 */
data class SplitCommandResult(
    val ok: Boolean,
    val status: String,
    val message: String,
    val registeredPassword: String? = null,
)

/**
 * Current Split Client status exposed to UI, HUD, CLI, and WebSocket subscribers.
 */
@Suppress("LongParameterList")
data class SplitStatusSnapshot(
    val role: SplitRole,
    val state: SplitLifecycleState,
    val slotId: String,
    val layout: SplitLayout,
    val swapSides: Boolean,
    val borderless: Boolean,
    val focusFollowsAudio: Boolean,
    val focusSwapKey: String,
    val secondaryHeapMb: Int,
    val childPid: Long?,
    val pairingCode: String?,
    val pairingExpiresAtMs: Long?,
    val lastError: String?,
    val recentLogs: List<String>,
    val peer: SplitPeerTelemetry?,
)
