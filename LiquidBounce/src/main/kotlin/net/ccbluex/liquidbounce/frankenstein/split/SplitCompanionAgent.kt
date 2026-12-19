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

package net.ccbluex.liquidbounce.frankenstein.split

import com.mojang.authlib.yggdrasil.YggdrasilAuthenticationService
import com.mojang.authlib.yggdrasil.YggdrasilEnvironment
import com.mojang.authlib.yggdrasil.YggdrasilUserApiService
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.util.UndashedUuid
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.api.core.ioScope
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.SessionEvent
import net.ccbluex.liquidbounce.features.account.AccountManager
import net.ccbluex.liquidbounce.features.account.AccountService
import net.ccbluex.liquidbounce.features.account.alteningEnvironment
import net.ccbluex.liquidbounce.features.account.SessionWithService
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.misc.proxy.ProxyManager
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthController
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.CommandBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.goals.GoalTaskManager
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecPolicy
import net.ccbluex.liquidbounce.frankenstein.tungsten.MacroGoalKind
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.injection.mixins.realms.MixinRealmsAvailabilityAccessor
import net.ccbluex.liquidbounce.injection.mixins.realms.MixinRealmsClientAccessor
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.activeProtocolVersion
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.setServerForcedProtocol
import net.ccbluex.liquidbounce.utils.client.usesViaFabricPlus
import net.ccbluex.liquidbounce.utils.client.with
import net.minecraft.client.Minecraft
import net.minecraft.client.User
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.client.multiplayer.ProfileKeyPairManager
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.network.chat.Component
import java.net.Proxy
import java.util.Locale
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.floor
import kotlin.math.sqrt

private const val DEFAULT_FOLLOW_RADIUS = 3.0
private const val MIN_FOLLOW_RADIUS = 1.0
private const val FOLLOW_RETARGET_MIN_MOVE = 1.5
private const val TELEMETRY_INTERVAL_MS = 200L
private const val MINECRAFT_CALL_TIMEOUT_MS = 3000L
private const val ASYNC_CONTROL_DELAY_MS = 50L
private const val PROTECTED_OPSEC_MODULE = "opsec"
private const val PROTECTED_SELF_DESTRUCT = "selfdestruct"

internal data class CompanionPose(
    val x: Double,
    val y: Double,
    val z: Double,
    val dimension: String,
)

internal interface CompanionActions {
    fun isOpSecLocked(): Boolean
    fun currentPose(): CompanionPose?
    fun isModulePassive(moduleName: String): Boolean
    fun joinServer(address: String, forcedProtocolVersion: Int?): SplitCommandResult
    fun joinLan(lanPort: Int): SplitCommandResult
    fun vaultLogin(serverAddress: String?, username: String?, password: String?): SplitCommandResult
    fun setFollowGoalNear(x: Int, y: Int, z: Int, radius: Int): Boolean
    fun gotoBlock(x: Int, y: Int, z: Int): Boolean
    fun stopPathing()
    fun stopAllTasks()
    fun runBaritoneCommand(command: String): SplitCommandResult
    fun runGoalCommand(command: String): SplitCommandResult
    fun toggleModule(moduleName: String, enabled: Boolean?): SplitCommandResult
    fun sendChatOrCommand(text: String): SplitCommandResult
    fun updateWindow(cmd: SplitPeerCommand): SplitCommandResult
    fun focusWindow(): SplitCommandResult
    fun disconnect(): SplitCommandResult
    fun shutdown(): SplitCommandResult
    fun detach(): SplitCommandResult
    fun selfDestruct(wipe: Boolean): SplitCommandResult
}

internal class SplitCompanionController(private val actions: CompanionActions) {

    private val lock = Any()

    @Volatile
    private var mode: SplitCompanionMode = SplitCompanionMode.IDLE

    @Volatile
    private var taskLabel: String? = null

    private var lastFollowGoal: Triple<Double, Double, Double>? = null

    fun currentMode(): SplitCompanionMode = mode

    fun activeTaskLabel(): String? = taskLabel

    fun reset() = synchronized(lock) {
        mode = SplitCompanionMode.IDLE
        taskLabel = null
        lastFollowGoal = null
    }

    fun handleCommand(cmd: SplitPeerCommand): SplitCommandResult {
        if (isBlockedByOpSec(cmd)) {
            if (mode == SplitCompanionMode.FOLLOW_MAIN) {
                synchronized(lock) {
                    mode = SplitCompanionMode.IDLE
                    taskLabel = null
                    lastFollowGoal = null
                }
            }
            return SplitCommandResult(
                ok = false,
                status = "LOCKED_BY_OPSEC",
                message = "Secondary is locked by OpSec Hardened-AC policy",
            )
        }

        return when (cmd.type) {
            SplitCommandType.JOIN_SERVER -> handleJoinServer(cmd)
            SplitCommandType.JOIN_LAN -> handleJoinLan(cmd)
            SplitCommandType.VAULT_LOGIN ->
                actions.vaultLogin(cmd.serverAddress, cmd.vaultUsername, cmd.vaultPassword)
            SplitCommandType.FOLLOW_MAIN -> handleFollowMain(cmd)
            SplitCommandType.COME_HERE -> handleComeHere(cmd)
            SplitCommandType.HOLD_POSITION -> handleHoldPosition()
            SplitCommandType.STOP_ALL -> handleStopAll()
            SplitCommandType.BARITONE_CMD -> handleBaritoneCmd(cmd)
            SplitCommandType.GOAL_CMD -> handleGoalCmd(cmd)
            SplitCommandType.TOGGLE_MODULE -> handleToggleModule(cmd)
            SplitCommandType.SEND_CHAT -> handleSendChat(cmd)
            SplitCommandType.UPDATE_WINDOW -> actions.updateWindow(cmd)
            SplitCommandType.FOCUS_WINDOW -> actions.focusWindow()
            SplitCommandType.DISCONNECT -> handleDisconnect()
            SplitCommandType.SHUTDOWN -> actions.shutdown()
            SplitCommandType.PEER_DETACH -> handleDetach()
            SplitCommandType.PEER_SELF_DESTRUCT -> handleSelfDestruct(cmd)
        }
    }

    private fun isBlockedByOpSec(cmd: SplitPeerCommand): Boolean {
        if (!actions.isOpSecLocked()) {
            return false
        }
        return when (cmd.type) {
            SplitCommandType.FOLLOW_MAIN,
            SplitCommandType.COME_HERE,
            SplitCommandType.BARITONE_CMD,
            SplitCommandType.GOAL_CMD,
            SplitCommandType.SEND_CHAT -> true
            SplitCommandType.TOGGLE_MODULE -> {
                val target = cmd.textArg?.trim().orEmpty()
                target.isNotEmpty() && !actions.isModulePassive(target)
            }
            else -> false
        }
    }

    private fun handleJoinServer(cmd: SplitPeerCommand): SplitCommandResult {
        val addr = cmd.serverAddress?.trim()?.takeIf { it.isNotEmpty() }
            ?: return SplitCommandResult(false, "INVALID_ARGUMENT", "Missing serverAddress")
        reset()
        return actions.joinServer(addr, cmd.forcedProtocolVersion)
    }

    private fun handleJoinLan(cmd: SplitPeerCommand): SplitCommandResult {
        val port = cmd.lanPort?.takeIf { it in 1..65535 }
            ?: return SplitCommandResult(false, "INVALID_ARGUMENT", "Invalid lanPort")
        reset()
        return actions.joinLan(port)
    }

    private fun handleFollowMain(cmd: SplitPeerCommand): SplitCommandResult = synchronized(lock) {
        val stopRadius = (cmd.followRadius ?: DEFAULT_FOLLOW_RADIUS).coerceAtLeast(MIN_FOLLOW_RADIUS)
        mode = SplitCompanionMode.FOLLOW_MAIN
        taskLabel = "Follow Main (${stopRadius.toInt()}m)"

        val tx = cmd.targetX
        val ty = cmd.targetY
        val tz = cmd.targetZ
        if (tx == null || ty == null || tz == null) {
            lastFollowGoal = null
            return@synchronized SplitCommandResult(true, "FOLLOWING", "Follow Main enabled")
        }

        val self = actions.currentPose()
            ?: return@synchronized SplitCommandResult(false, "NOT_IN_WORLD", "Secondary is not in a world")
        val targetDim = cmd.targetDimension?.takeIf { it.isNotBlank() }
        if (targetDim != null && self.dimension != targetDim) {
            actions.stopPathing()
            mode = SplitCompanionMode.IDLE
            taskLabel = null
            lastFollowGoal = null
            return@synchronized SplitCommandResult(
                ok = false,
                status = "DIMENSION_MISMATCH",
                message = "Dimension mismatch (${self.dimension} != $targetDim); cancelled pathing",
            )
        }

        val dist = distance3d(self.x, self.y, self.z, tx, ty, tz)
        updateFollowGoalLocked(tx, ty, tz, dist, stopRadius)
    }

    private fun updateFollowGoalLocked(
        tx: Double,
        ty: Double,
        tz: Double,
        distance: Double,
        stopRadius: Double,
    ): SplitCommandResult {
        if (distance <= stopRadius) {
            if (lastFollowGoal != null) {
                actions.stopPathing()
                lastFollowGoal = null
            }
            return SplitCommandResult(true, "FOLLOW_WITHIN_RADIUS", "Within follow radius")
        }

        val prev = lastFollowGoal
        val moved = if (prev == null) Double.MAX_VALUE else distance3d(prev.first, prev.second, prev.third, tx, ty, tz)
        if (prev != null && moved < FOLLOW_RETARGET_MIN_MOVE) {
            return SplitCommandResult(true, "FOLLOW_HYSTERESIS_SKIP", "Follow target unchanged")
        }

        val goalRadius = floor(stopRadius - 1.0).toInt().coerceIn(1, 4)
        val started = actions.setFollowGoalNear(floor(tx).toInt(), floor(ty).toInt(), floor(tz).toInt(), goalRadius)
        if (!started) {
            return SplitCommandResult(false, "PATHING_FAILED", "Failed to start follow pathing")
        }
        lastFollowGoal = Triple(tx, ty, tz)
        return SplitCommandResult(true, "FOLLOW_UPDATED", "Updated follow goal")
    }

    private fun handleComeHere(cmd: SplitPeerCommand): SplitCommandResult = synchronized(lock) {
        val tx = cmd.targetX
        val ty = cmd.targetY
        val tz = cmd.targetZ
        if (tx == null || ty == null || tz == null) {
            return@synchronized SplitCommandResult(false, "INVALID_ARGUMENT", "Missing target coordinates")
        }
        val self = actions.currentPose()
            ?: return@synchronized SplitCommandResult(false, "NOT_IN_WORLD", "Secondary is not in a world")
        val targetDim = cmd.targetDimension?.takeIf { it.isNotBlank() }
        if (targetDim != null && self.dimension != targetDim) {
            return@synchronized SplitCommandResult(
                false,
                "DIMENSION_MISMATCH",
                "Primary is in $targetDim while Secondary is in ${self.dimension}",
            )
        }
        lastFollowGoal = null
        val bx = floor(tx).toInt()
        val by = floor(ty).toInt()
        val bz = floor(tz).toInt()
        val ok = actions.gotoBlock(bx, by, bz)
        if (ok) {
            mode = SplitCompanionMode.CUSTOM_TASK
            taskLabel = "Come ($bx, $by, $bz)"
            SplitCommandResult(true, "OK", "Moving to ($bx, $by, $bz)")
        } else {
            SplitCommandResult(false, "PATHING_FAILED", "Baritone/Tungsten failed to path to ($bx, $by, $bz)")
        }
    }

    private fun handleHoldPosition(): SplitCommandResult = synchronized(lock) {
        actions.stopPathing()
        mode = SplitCompanionMode.HOLD_POSITION
        taskLabel = "Holding position"
        lastFollowGoal = null
        SplitCommandResult(true, "OK", "Holding current position")
    }

    private fun handleStopAll(): SplitCommandResult = synchronized(lock) {
        actions.stopAllTasks()
        mode = SplitCompanionMode.IDLE
        taskLabel = null
        lastFollowGoal = null
        SplitCommandResult(true, "OK", "Stopped all companion tasks")
    }

    private fun handleBaritoneCmd(cmd: SplitPeerCommand): SplitCommandResult {
        val raw = cmd.textArg?.trim()?.takeIf { it.isNotEmpty() }
            ?: return SplitCommandResult(false, "INVALID_ARGUMENT", "Missing Baritone command")
        val res = actions.runBaritoneCommand(raw)
        if (res.ok) {
            synchronized(lock) {
                mode = SplitCompanionMode.CUSTOM_TASK
                taskLabel = "Baritone: $raw"
                lastFollowGoal = null
            }
        }
        return res
    }

    private fun handleGoalCmd(cmd: SplitPeerCommand): SplitCommandResult {
        val raw = cmd.textArg?.trim()?.takeIf { it.isNotEmpty() }
            ?: return SplitCommandResult(false, "INVALID_ARGUMENT", "Missing goal command")
        val res = actions.runGoalCommand(raw)
        if (res.ok) {
            synchronized(lock) {
                val cancelled = raw.equals("cancel", true) || raw.equals("stop", true)
                mode = if (cancelled) SplitCompanionMode.IDLE else SplitCompanionMode.CUSTOM_TASK
                taskLabel = if (cancelled) null else "Goal: $raw"
                lastFollowGoal = null
            }
        }
        return res
    }

    private fun handleToggleModule(cmd: SplitPeerCommand): SplitCommandResult {
        val moduleName = cmd.textArg?.trim()?.takeIf { it.isNotEmpty() }
            ?: return SplitCommandResult(false, "INVALID_ARGUMENT", "Missing module name")
        val normalized = moduleName.lowercase(Locale.ROOT).replace(" ", "")
        if (normalized == PROTECTED_OPSEC_MODULE || normalized == PROTECTED_SELF_DESTRUCT) {
            return SplitCommandResult(
                ok = false,
                status = "PROTECTED_MODULE",
                message = "Module '$moduleName' cannot be toggled remotely",
            )
        }
        return actions.toggleModule(moduleName, cmd.boolArg)
    }

    private fun handleSendChat(cmd: SplitPeerCommand): SplitCommandResult {
        val text = cmd.textArg?.trim()?.takeIf { it.isNotEmpty() }
            ?: return SplitCommandResult(false, "INVALID_ARGUMENT", "Missing chat text")
        return actions.sendChatOrCommand(text)
    }

    private fun handleDisconnect(): SplitCommandResult {
        reset()
        return actions.disconnect()
    }

    private fun handleDetach(): SplitCommandResult {
        reset()
        return actions.detach()
    }

    private fun handleSelfDestruct(cmd: SplitPeerCommand): SplitCommandResult {
        reset()
        return actions.selfDestruct(cmd.boolArg == true)
    }
}

/**
 * Runs on Secondary (`P2`) instances to apply one-time bootstrap state, stream `5 Hz` telemetry
 * to Primary (`P1`), and execute validated companion commands.
 */
object SplitCompanionAgent {

    @Volatile
    private var worldTelemetrySnapshot: WorldTelemetrySnapshot = WorldTelemetrySnapshot()

    private val controller = SplitCompanionController(LiveCompanionActions)

    @Volatile
    private var telemetryJob: Job? = null

    fun currentMode(): SplitCompanionMode = controller.currentMode()

    fun activeTaskLabel(): String? = controller.activeTaskLabel()

    fun handleCommand(cmd: SplitPeerCommand): SplitCommandResult = controller.handleCommand(cmd)

    fun captureRenderTickSnapshot() {
        val client = NullableBypass.mc() ?: return
        val player = client.player
        val level = client.level
        val server = client.currentServer
        worldTelemetrySnapshot = WorldTelemetrySnapshot(
            username = player?.gameProfile?.name ?: client.user?.name.orEmpty(),
            onlineAccount = OpSecPolicy.isOfficialAuthenticatedAccount(),
            connectedServer = server?.ip ?: ServerObserver.activeEndpointKey.takeIf { it.isNotBlank() },
            isLanWorld = server?.isLan == true || server?.type() == ServerData.Type.LAN,
            dimension = level?.dimension()?.identifier()?.toString(),
            x = player?.x,
            y = player?.y,
            z = player?.z,
            health = player?.health,
            maxHealth = player?.maxHealth,
            absorption = player?.absorptionAmount,
            hunger = player?.foodData?.foodLevel,
            windowFocused = SplitWindowController.isWindowFocused(),
        )
    }

    fun buildTelemetry(nowMs: Long = System.currentTimeMillis()): SplitPeerTelemetry {
        val snap = worldTelemetrySnapshot
        val client = NullableBypass.mc()
        val username = snap.username.ifBlank { client?.user?.name.orEmpty() }
        val activeProxy = ProxyManager.currentProxy
        val proxySummary = activeProxy?.let { "${it.effectiveType.name} ${it.host}:${it.port}" }
        val protocolSummary = runCatching { activeProtocolVersion.name }.getOrNull()
        val taskLabel = controller.activeTaskLabel()
            ?: if (BaritoneService.status.isActive) BaritoneService.status.headline() else null

        return SplitPeerTelemetry(
            pid = ProcessHandle.current().pid(),
            username = username,
            onlineAccount = snap.onlineAccount,
            connectedServer = snap.connectedServer,
            isLanWorld = snap.isLanWorld,
            dimension = snap.dimension,
            x = snap.x,
            y = snap.y,
            z = snap.z,
            health = snap.health,
            maxHealth = snap.maxHealth,
            absorption = snap.absorption,
            hunger = snap.hunger,
            companionMode = controller.currentMode(),
            activeTaskLabel = taskLabel,
            proxySummary = proxySummary,
            protocolSummary = protocolSummary,
            opSecLocked = OpSecHardenedLock.isLocked,
            windowFocused = snap.windowFocused,
            updatedAtMs = nowMs,
        )
    }

    fun applyBootstrap(payload: SplitBootstrapPayload) {
        val targetProxy = payload.proxy ?: net.ccbluex.liquidbounce.features.misc.proxy.Proxy.NONE
        if (NullableBypass.mc() != null) {
            runOnMinecraftThread { mc ->
                ProxyManager.proxy = targetProxy
                mc.options.pauseOnLostFocus = false
            }
        } else {
            ProxyManager.proxy = targetProxy
        }
        applyBootstrapAccount(payload.account)
        SplitWindowController.applySplitWindow(
            role = SplitRole.SECONDARY,
            altLabel = payload.account.username,
            layout = payload.layout,
            swapSides = payload.swapSides,
            borderless = payload.borderless,
            explicitRect = payload.targetRect,
        )

        val lanPort = payload.autoJoinLanPort
        val serverAddr = payload.autoJoinServerAddress
        when {
            lanPort != null && lanPort in 1..65535 -> {
                LiveCompanionActions.joinLan(lanPort)
            }
            !serverAddr.isNullOrBlank() -> {
                LiveCompanionActions.joinServer(serverAddr, payload.autoJoinForcedProtocol)
            }
        }
    }

    fun startTelemetryLoop(sendTelemetry: (SplitPeerTelemetry) -> Unit) {
        telemetryJob?.cancel()
        telemetryJob = ioScope.launch {
            while (isActive && SplitClientManager.statusSnapshot().role == SplitRole.SECONDARY) {
                runCatching {
                    sendTelemetry(buildTelemetry())
                }.onFailure { err ->
                    logger.debug("[Split] Secondary telemetry send failed: {}", err.message)
                }
                delay(TELEMETRY_INTERVAL_MS)
            }
        }
    }

    fun stopTelemetryLoop() {
        telemetryJob?.cancel()
        telemetryJob = null
        controller.reset()
    }

    private fun applyBootstrapAccount(account: SplitAccountBootstrap) {
        if (account.mode == SplitAccountMode.CRACKED ||
            account.accessToken.isNullOrBlank() ||
            account.accountType.equals(AccountService.CRACKED.serialName, ignoreCase = true)
        ) {
            runOnMinecraftThread {
                AccountManager.loginCrackedAccount(account.username, account.onlineUuid)
            }
            return
        }

        val uuid = parseAccountUuid(account.uuid, account.username)
        val token = account.accessToken
        val isAltening = account.accountType.equals(AccountService.THEALTENING.serialName, ignoreCase = true)
        val env = if (isAltening) alteningEnvironment else YggdrasilEnvironment.PROD.environment
        val service = YggdrasilAuthenticationService(Proxy.NO_PROXY, env)
        val accountService = if (isAltening) AccountService.THEALTENING else AccountService.MICROSOFT
        val session: User = SessionWithService(
            account.username,
            uuid,
            token,
            Optional.empty(),
            Optional.empty(),
            accountService,
        )
        val profileKeys = runCatching {
            val userApi = YggdrasilUserApiService(token, Proxy.NO_PROXY, env)
            val gameDir = NullableBypass.mc()?.gameDirectory?.toPath()
            if (gameDir != null) {
                ProfileKeyPairManager.create(userApi, session, gameDir)
            } else {
                ProfileKeyPairManager.EMPTY_KEY_MANAGER
            }
        }.getOrDefault(ProfileKeyPairManager.EMPTY_KEY_MANAGER)

        runOnMinecraftThread { mc ->
            mc.user = session
            mc.services = mc.services.with(
                service.createMinecraftSessionService(),
                service.servicesKeySet,
                service.createProfileRepository(),
            )
            mc.profileKeyPairManager = profileKeys
            MixinRealmsClientAccessor.setRealmsClientInstance(null)
            MixinRealmsAvailabilityAccessor.setFuture(null)
            EventManager.callEvent(SessionEvent(session))
        }
    }

    private fun parseAccountUuid(rawUuid: String?, username: String): UUID {
        if (!rawUuid.isNullOrBlank()) {
            runCatching { return UndashedUuid.fromStringLenient(rawUuid.trim()) }
        }
        return UUID.nameUUIDFromBytes("OfflinePlayer:$username".toByteArray(Charsets.UTF_8))
    }

    private data class WorldTelemetrySnapshot(
        val username: String = "",
        val onlineAccount: Boolean = false,
        val connectedServer: String? = null,
        val isLanWorld: Boolean = false,
        val dimension: String? = null,
        val x: Double? = null,
        val y: Double? = null,
        val z: Double? = null,
        val health: Float? = null,
        val maxHealth: Float? = null,
        val absorption: Float? = null,
        val hunger: Int? = null,
        val windowFocused: Boolean = false,
    )
}

private object LiveCompanionActions : CompanionActions {

    override fun isOpSecLocked(): Boolean = OpSecHardenedLock.isLocked

    override fun currentPose(): CompanionPose? {
        val mc = NullableBypass.mc() ?: return null
        return computeOnMinecraftThread(mc) { client ->
            val player = client.player ?: return@computeOnMinecraftThread null
            val level = client.level ?: return@computeOnMinecraftThread null
            CompanionPose(
                x = player.x,
                y = player.y,
                z = player.z,
                dimension = level.dimension().identifier().toString(),
            )
        }
    }

    override fun isModulePassive(moduleName: String): Boolean {
        val module = ModuleManager[moduleName]
        return if (module != null) {
            OpSecHardenedLock.isPassiveAllowlisted(module.category.tag, module.name)
        } else {
            OpSecHardenedLock.isPassiveAllowlisted("", moduleName)
        }
    }

    override fun joinServer(address: String, forcedProtocolVersion: Int?): SplitCommandResult {
        val mc = NullableBypass.mc() ?: return SplitCommandResult(false, "NO_CLIENT", "Minecraft unavailable")
        val serverAddress = runCatching { ServerAddress.parseString(address) }.getOrNull()
            ?: return SplitCommandResult(false, "INVALID_ADDRESS", "Invalid server address '$address'")
        val serverData = ServerData("Split Server", address, ServerData.Type.OTHER)
        if (forcedProtocolVersion != null && usesViaFabricPlus) {
            setServerForcedProtocol(serverData, forcedProtocolVersion, null)
        }
        runOnMinecraftThread { client ->
            if (client.level != null) {
                client.disconnectFromWorld(Component.literal("Split Client joining $address"))
            }
            ConnectScreen.startConnecting(JoinMultiplayerScreen(TitleScreen()), client, serverAddress, serverData, false, null)
        }
        return SplitCommandResult(true, "CONNECTING", "Connecting to $address")
    }

    override fun joinLan(lanPort: Int): SplitCommandResult {
        val mc = NullableBypass.mc() ?: return SplitCommandResult(false, "NO_CLIENT", "Minecraft unavailable")
        val addressText = "127.0.0.1:$lanPort"
        val serverAddress = ServerAddress("127.0.0.1", lanPort)
        val serverData = ServerData("Split Local World", addressText, ServerData.Type.LAN)
        runOnMinecraftThread { client ->
            if (client.level != null) {
                client.disconnectFromWorld(Component.literal("Split Client joining local world"))
            }
            ConnectScreen.startConnecting(JoinMultiplayerScreen(TitleScreen()), client, serverAddress, serverData, false, null)
        }
        return SplitCommandResult(true, "CONNECTING", "Connecting to loopback LAN $addressText")
    }

    override fun vaultLogin(serverAddress: String?, username: String?, password: String?): SplitCommandResult {
        val mc = NullableBypass.mc() ?: return SplitCommandResult(false, "NO_CLIENT", "Minecraft unavailable")
        if (mc.level == null || mc.connection == null) {
            return SplitCommandResult(false, "NOT_CONNECTED", "Secondary is not connected to a server")
        }
        val (report, registeredPassword) = runBlocking {
            ServerAuthController.executeTransientSplitAuth(
                providedPassword = password,
                allowAutoRegister = password.isNullOrEmpty(),
            )
        }
        return SplitCommandResult(
            ok = report.status == "AUTHENTICATED",
            status = report.status,
            message = report.serverMessage ?: report.suggestedAction ?: report.status,
            registeredPassword = registeredPassword,
        )
    }

    override fun setFollowGoalNear(x: Int, y: Int, z: Int, radius: Int): Boolean {
        val mc = NullableBypass.mc() ?: return false
        return computeOnMinecraftThread(mc) {
            startGoalWithFallback(x, y, z, radius)
        } == true
    }

    override fun gotoBlock(x: Int, y: Int, z: Int): Boolean {
        val mc = NullableBypass.mc() ?: return false
        return computeOnMinecraftThread(mc) {
            startGoalWithFallback(x, y, z, radius = 1)
        } == true
    }

    override fun stopPathing() {
        runOnMinecraftThread {
            BaritoneService.stop("split")
            TungstenEngine.stopStandalone()
        }
    }

    override fun stopAllTasks() {
        runOnMinecraftThread {
            BaritoneService.queue.stop()
            BaritoneService.stop("split")
            TungstenEngine.cancel("Split STOP_ALL")
            GoalTaskManager.cancel("Stopped by Split Primary")
        }
    }

    override fun runBaritoneCommand(command: String): SplitCommandResult {
        val mc = NullableBypass.mc() ?: return SplitCommandResult(false, "NO_CLIENT", "Minecraft unavailable")
        val cleaned = command.trim().removePrefix(".").removePrefix("baritone ").removePrefix("b ")
        if (cleaned.isBlank()) {
            return SplitCommandResult(false, "INVALID_ARGUMENT", "Empty Baritone command")
        }
        val err = computeOnMinecraftThread(mc) {
            CommandBaritone.ownerOverride.set("split")
            try {
                CommandManager.execute("baritone $cleaned")
                null
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            } finally {
                CommandBaritone.ownerOverride.remove()
            }
        }
        return if (err == null) {
            SplitCommandResult(true, "OK", "Executed Baritone command '$cleaned'")
        } else {
            SplitCommandResult(false, "COMMAND_ERROR", err)
        }
    }

    override fun runGoalCommand(command: String): SplitCommandResult {
        val mc = NullableBypass.mc() ?: return SplitCommandResult(false, "NO_CLIENT", "Minecraft unavailable")
        val cleaned = command.trim()
            .removePrefix(".mb ")
            .removePrefix(".meteorbounce ")
            .removePrefix("goal ")
            .trim()
        if (cleaned.isBlank()) {
            return SplitCommandResult(false, "INVALID_ARGUMENT", "Empty goal command")
        }
        val err = computeOnMinecraftThread(mc) {
            try {
                if (cleaned.equals("cancel", true) || cleaned.equals("stop", true)) {
                    GoalTaskManager.cancel("Cancelled by Split Primary")
                } else {
                    CommandManager.execute("meteorbounce goal $cleaned")
                }
                null
            } catch (e: Exception) {
                e.message ?: e.javaClass.simpleName
            }
        }
        return if (err == null) {
            SplitCommandResult(true, "OK", "Executed goal command '$cleaned'")
        } else {
            SplitCommandResult(false, "COMMAND_ERROR", err)
        }
    }

    override fun toggleModule(moduleName: String, enabled: Boolean?): SplitCommandResult {
        val mc = NullableBypass.mc() ?: return SplitCommandResult(false, "NO_CLIENT", "Minecraft unavailable")
        val module = ModuleManager[moduleName]
            ?: return SplitCommandResult(false, "UNKNOWN_MODULE", "Module '$moduleName' not found")
        val finalState = computeOnMinecraftThread(mc) {
            module.enabled = enabled ?: !module.enabled
            module.enabled
        } ?: return SplitCommandResult(false, "TIMEOUT", "Timed out toggling '${module.name}'")
        return SplitCommandResult(
            ok = true,
            status = "OK",
            message = "${module.name} ${if (finalState) "enabled" else "disabled"}",
        )
    }

    override fun sendChatOrCommand(text: String): SplitCommandResult {
        val mc = NullableBypass.mc() ?: return SplitCommandResult(false, "NO_CLIENT", "Minecraft unavailable")
        val trimmed = text.trim()
        val ok = computeOnMinecraftThread(mc) { client ->
            val conn = client.player?.connection ?: return@computeOnMinecraftThread false
            val prefix = CommandManager.GlobalSettings.prefix
            when {
                trimmed.startsWith("/") -> conn.sendCommand(trimmed.substring(1))
                prefix.isNotEmpty() && trimmed.startsWith(prefix) ->
                    CommandManager.execute(trimmed.removePrefix(prefix))
                else -> conn.sendChat(trimmed)
            }
            true
        } ?: false
        return if (ok) {
            SplitCommandResult(true, "OK", "Sent chat/command")
        } else {
            SplitCommandResult(false, "NOT_IN_WORLD", "Secondary is not in a world")
        }
    }

    override fun updateWindow(cmd: SplitPeerCommand): SplitCommandResult {
        val current = SplitClientManager.statusSnapshot()
        SplitWindowController.applySplitWindow(
            role = SplitRole.SECONDARY,
            altLabel = NullableBypass.mc()?.user?.name,
            layout = cmd.layout ?: current.layout,
            swapSides = cmd.swapSides ?: current.swapSides,
            borderless = cmd.borderless ?: current.borderless,
            explicitRect = cmd.targetRect,
        )
        cmd.focusFollowsAudio?.let { SplitClientManager.applySecondaryFocusFollowsAudio(it) }
        return SplitCommandResult(true, "OK", "Updated Secondary window")
    }

    override fun focusWindow(): SplitCommandResult {
        SplitWindowController.focusThisWindow()
        return SplitCommandResult(true, "OK", "Focused Secondary window")
    }

    override fun disconnect(): SplitCommandResult {
        val mc = NullableBypass.mc() ?: return SplitCommandResult(false, "NO_CLIENT", "Minecraft unavailable")
        runOnMinecraftThread { client ->
            if (client.level != null || client.connection != null) {
                client.disconnectFromWorld(Component.literal("Disconnected by Split Primary"))
            }
            client.gui.setScreen(JoinMultiplayerScreen(TitleScreen()))
        }
        return SplitCommandResult(true, "OK", "Disconnected Secondary")
    }

    override fun shutdown(): SplitCommandResult {
        val mc = NullableBypass.mc()
        if (mc != null) {
            thread(name = "SplitPeerShutdown", isDaemon = true) {
                Thread.sleep(ASYNC_CONTROL_DELAY_MS)
                mc.execute { mc.stop() }
            }
        }
        return SplitCommandResult(true, "SHUTTING_DOWN", "Stopping Secondary process")
    }

    override fun detach(): SplitCommandResult {
        SplitClientManager.performSecondaryPeerDetach()
        return SplitCommandResult(true, "DETACHED", "Detached Secondary from Primary")
    }

    override fun selfDestruct(wipe: Boolean): SplitCommandResult {
        thread(name = "SplitPeerSelfDestruct", isDaemon = true) {
            Thread.sleep(ASYNC_CONTROL_DELAY_MS)
            SplitClientManager.performSecondaryPeerSelfDestruct(wipe)
        }
        return SplitCommandResult(true, "DESTRUCTING", "Secondary self-destruct initiated")
    }

    private fun startGoalWithFallback(x: Int, y: Int, z: Int, radius: Int): Boolean {
        val clampedRadius = BaritoneService.normalizeNearRadius(radius)
        if (BaritoneService.available) {
            val started = BaritoneService.gotoNear(
                x = x,
                y = y,
                z = z,
                radius = clampedRadius,
                owner = "split",
            )
            if (started) {
                return true
            }
        }
        val tungstenEnabled = runCatching { ModuleBaritone.TungstenSettings.enabled }.getOrDefault(false)
        if (TungstenNative.isAvailable && tungstenEnabled) {
            TungstenEngine.startStandaloneGoal(MacroGoalKind.NEAR_RADIUS, x, y, z, clampedRadius)
            return true
        }
        return false
    }
}

private fun distance3d(x1: Double, y1: Double, z1: Double, x2: Double, y2: Double, z2: Double): Double {
    val dx = x2 - x1
    val dy = y2 - y1
    val dz = z2 - z1
    return sqrt(dx * dx + dy * dy + dz * dz)
}

private inline fun runOnMinecraftThread(crossinline action: (Minecraft) -> Unit) {
    val mc = NullableBypass.mc() ?: return
    if (RenderSystem.isOnRenderThread()) {
        action(mc)
    } else {
        mc.execute { action(mc) }
    }
}

private inline fun <T> computeOnMinecraftThread(
    mc: Minecraft,
    crossinline action: (Minecraft) -> T?,
): T? {
    if (RenderSystem.isOnRenderThread()) {
        return action(mc)
    }
    val future = CompletableFuture<T?>()
    mc.execute {
        runCatching { action(mc) }
            .onSuccess { future.complete(it) }
            .onFailure { future.completeExceptionally(it) }
    }
    return runCatching { future.get(MINECRAFT_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrNull()
}
