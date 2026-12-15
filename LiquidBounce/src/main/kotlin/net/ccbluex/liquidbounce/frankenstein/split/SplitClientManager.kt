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

import com.google.gson.Gson
import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.config.gson.fileGson
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.GameRenderEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.KeyboardKeyEvent
import net.ccbluex.liquidbounce.event.events.SplitStateChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.account.AccountManager
import net.ccbluex.liquidbounce.features.account.AccountService
import net.ccbluex.liquidbounce.features.account.CrackedAccount
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.misc.proxy.Proxy
import net.ccbluex.liquidbounce.features.misc.proxy.ProxyManager
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthVault
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthVaults
import net.ccbluex.liquidbounce.frankenstein.auth.VaultTier
import net.ccbluex.liquidbounce.integration.interop.ClientInteropServer
import net.ccbluex.liquidbounce.interfaces.ISplitLocalIntegratedServer
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.env
import net.ccbluex.liquidbounce.utils.client.getServerForcedProtocol
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.input.inputByName
import net.minecraft.client.Minecraft
import net.minecraft.client.server.IntegratedServer
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

private const val DEFAULT_SLOT_ID = "alt-1"
private const val DEFAULT_SECONDARY_HEAP_MB = 3072
private const val DEFAULT_FOCUS_SWAP_KEY = "key.keyboard.right.alt"
private const val UNBOUND_KEY_NAME = "key.keyboard.unknown"
private const val MAX_MINECRAFT_USERNAME_LEN = 16
private const val MAX_RECENT_LOGS = 120
private const val FOLLOW_PUSH_TICK_INTERVAL = 5
private const val FOCUS_AUDIO_CHECK_INTERVAL_MS = 100L
private const val DEFAULT_FOLLOW_RADIUS = 3.0
private const val PEER_HTTP_CONNECT_TIMEOUT_MS = 1500L
private const val PEER_HTTP_READ_TIMEOUT_MS = 15_000L
private const val PEER_FAST_TIMEOUT_MS = 800L
private const val REGISTER_MAX_ATTEMPTS = 20
private const val REGISTER_RETRY_DELAY_MS = 250L
private const val SHUTDOWN_GRACE_WAIT_MS = 1500L
private const val LAN_PUBLISH_TIMEOUT_MS = 5000L
private const val MAX_AUTO_VAULT_RETRIES = 25
private const val NEUTRAL_ONLINE_PLACEHOLDER = "SplitPlayer"

private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

/**
 * Snapshot of Primary's active Minecraft account identity used for same-account launch checks.
 */
data class PrimaryIdentity(
    val username: String,
    val profileId: UUID,
)

/**
 * Candidate saved account metadata used for same-account launch checks.
 */
data class AccountCandidate(
    val id: Int,
    val username: String,
    val profileId: UUID?,
    val isCracked: Boolean,
)

/**
 * Registration payload sent from Secondary (`P2`) to Primary (`P1`) over `/split-peer/register`.
 */
data class SplitPeerRegisterRequest(
    val pid: Long,
    val secondaryInteropPort: Int,
    val secondaryPeerSecret: String,
    val slotId: String = DEFAULT_SLOT_ID,
)

/**
 * Manual pairing-code redemption payload sent from an external Secondary to Primary over `/split-peer/pair`.
 */
data class SplitPeerPairRequest(
    val code: String,
    val pid: Long,
    val secondaryInteropPort: Int,
    val secondaryPeerSecret: String,
    val slotId: String = DEFAULT_SLOT_ID,
)

/**
 * Response returned by Primary to a manually paired Secondary over `/split-peer/pair`.
 */
data class SplitPeerPairResponse(
    val linkSecret: String,
    val primaryPort: Int,
    val layout: SplitLayout,
    val swapSides: Boolean,
    val borderless: Boolean,
    val focusFollowsAudio: Boolean,
    val targetRect: SplitRect?,
)

/**
 * Central Split Client coordinator managing Primary process spawning/lifecycle,
 * Secondary bootstrap/telemetry registration, loopback peer commands, focus-swap hotkey,
 * Vault credential grant/commit, and cascading SelfDestruct cleanup.
 */
@Suppress("LargeClass")
object SplitClientManager {

    private val stateLock = Any()
    private val pairingStore = SplitPeerAuth.PairingCodeStore()

    private var role: SplitRole = SplitRole.STANDALONE
    private var state: SplitLifecycleState = SplitLifecycleState.IDLE
    private var slotId: String = DEFAULT_SLOT_ID
    private var layout: SplitLayout = SplitLayout.SIDE_BY_SIDE_50_50
    private var swapSides: Boolean = false
    private var borderless: Boolean = false
    private var focusFollowsAudio: Boolean = true
    private var focusSwapKey: String = DEFAULT_FOCUS_SWAP_KEY
    private var secondaryHeapMb: Int = DEFAULT_SECONDARY_HEAP_MB

    private var childProcess: Process? = null
    private var childPid: Long? = null
    private var linkSecret: String? = null
    private var primaryPort: Int = 0
    private var secondaryPort: Int = 0
    private var secondarySecret: String? = null
    private var secondaryPeerSecret: String? = null
    private var pendingBootstrap: SplitBootstrapPayload? = null
    private var peerTelemetry: SplitPeerTelemetry? = null
    private var lastError: String? = null
    private val recentLogs = ArrayDeque<String>(MAX_RECENT_LOGS)

    private var savedPauseOnLostFocus: Boolean? = null
    private var primaryFollowActive: Boolean = false
    private var primaryFollowRadius: Double = DEFAULT_FOLLOW_RADIUS
    private var lastLaunchedUsername: String? = null
    private var lastLaunchedOnlineAccount: Boolean = false
    private var pendingAutoVaultLogin: Boolean = false
    private var autoVaultRetriesRemaining: Int = 0
    private var clientInitialized: Boolean = false
    private var pendingInteropPort: Int = 0

    private var testPrimaryGameDir: Path? = null
    private var testCommandDispatcher: ((Int, String, SplitPeerCommand) -> SplitCommandResult)? = null
    private var testWindowRestoreAction: (() -> Unit)? = null
    private var testDetachNotifier: ((Int, String) -> Unit)? = null
    private var testRegisterHandler: ((PendingRegisterParams) -> Unit)? = null

    private var tickCounter: Int = 0
    private var lastFocusAudioCheckMs: Long = 0L
    private val followPushInFlight = AtomicBoolean(false)
    private val focusSwapInFlight = AtomicBoolean(false)
    private val autoVaultInFlight = AtomicBoolean(false)
    private val initialized = AtomicBoolean(false)
    private val splitIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val peerHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(PEER_HTTP_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(PEER_HTTP_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    private val fastHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(PEER_FAST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(PEER_FAST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .build()

    /**
     * Initializes role detection from `MB_SPLIT_*` environment variables and registers event listeners.
     */
    fun ensureInitialized() {
        Listener
        if (!initialized.compareAndSet(false, true)) {
            return
        }
        val envRole = System.getenv("MB_SPLIT_ROLE")?.trim()
        val envPrimaryPort = System.getenv("MB_SPLIT_PRIMARY_PORT")?.trim()?.toIntOrNull()
        val envLinkSecret = System.getenv("MB_SPLIT_LINK_SECRET")?.trim()
        val envSlot = System.getenv("MB_SPLIT_SLOT")?.trim()?.takeIf { SplitProfileIsolator.SLOT_ID_REGEX.matches(it) }

        if (envRole.equals("SECONDARY", ignoreCase = true) &&
            envPrimaryPort != null &&
            envPrimaryPort in 1..65535 &&
            !envLinkSecret.isNullOrEmpty()
        ) {
            synchronized(stateLock) {
                role = SplitRole.SECONDARY
                state = SplitLifecycleState.HANDSHAKING
                slotId = envSlot ?: DEFAULT_SLOT_ID
                primaryPort = envPrimaryPort
                linkSecret = envLinkSecret
                secondaryPeerSecret = SplitPeerAuth.generateSecret()
                lastError = null
            }
            emitStateChange()
        }
    }

    /**
     * Called once [ClientInteropServer] is listening so a spawned Secondary automatically
     * completes registration and receives its bootstrap payload.
     */
    fun onInteropServerReady(localInteropPort: Int) {
        ensureInitialized()
        val params = synchronized(stateLock) {
            pendingInteropPort = localInteropPort
            if (clientInitialized) {
                capturePendingRegisterParamsLocked(localInteropPort)
            } else {
                null
            }
        } ?: return
        launchSecondaryRegistration(params)
    }

    /**
     * Called once [net.ccbluex.liquidbounce.LiquidBounce] finishes `ConfigSystem.loadAll()` so
     * Secondary bootstrap never races with `proxy.json` loading on startup.
     */
    fun onClientInitialized() {
        ensureInitialized()
        val params = synchronized(stateLock) {
            clientInitialized = true
            if (pendingInteropPort > 0) {
                capturePendingRegisterParamsLocked(pendingInteropPort)
            } else {
                null
            }
        } ?: return
        launchSecondaryRegistration(params)
    }

    private fun capturePendingRegisterParamsLocked(localInteropPort: Int): PendingRegisterParams? {
        if (role != SplitRole.SECONDARY || state != SplitLifecycleState.HANDSHAKING) {
            return null
        }
        val secret = linkSecret ?: return null
        val incomingSecret = secondaryPeerSecret ?: return null
        return PendingRegisterParams(
            targetPrimaryPort = primaryPort,
            linkSecret = secret,
            secondaryInteropPort = localInteropPort,
            secondaryIncomingSecret = incomingSecret,
            activeSlot = slotId,
        )
    }

    private fun launchSecondaryRegistration(params: PendingRegisterParams) {
        val customRegister = synchronized(stateLock) { testRegisterHandler }
        if (customRegister != null) {
            customRegister.invoke(params)
            return
        }
        splitIoScope.launch {
            registerSecondaryWithPrimary(
                targetPrimaryPort = params.targetPrimaryPort,
                linkSecret = params.linkSecret,
                secondaryInteropPort = params.secondaryInteropPort,
                secondaryIncomingSecret = params.secondaryIncomingSecret,
                activeSlot = params.activeSlot,
            )
        }
    }

    /**
     * Returns an immutable snapshot of current Split Client state for UI, HUD, CLI, and WebSocket clients.
     */
    fun statusSnapshot(): SplitStatusSnapshot = synchronized(stateLock) {
        val activePairing = pairingStore.currentValid()
        SplitStatusSnapshot(
            role = role,
            state = state,
            slotId = slotId,
            layout = layout,
            swapSides = swapSides,
            borderless = borderless,
            focusFollowsAudio = focusFollowsAudio,
            focusSwapKey = focusSwapKey,
            secondaryHeapMb = secondaryHeapMb,
            childPid = childPid,
            pairingCode = activePairing?.code,
            pairingExpiresAtMs = activePairing?.expiresAtMs,
            lastError = lastError,
            recentLogs = recentLogs.toList(),
            peer = peerTelemetry,
        )
    }

    /**
     * Validates that the requested Secondary account does not collide with Primary's active session.
     */
    fun validateAccountCollision(
        req: SplitLaunchRequest,
        primary: PrimaryIdentity,
        savedAccount: AccountCandidate?,
    ) {
        when (req.accountMode) {
            SplitAccountMode.CRACKED -> {
                val requestedName = req.offlineUsername?.trim().orEmpty()
                require(requestedName.isNotEmpty() && requestedName.length <= MAX_MINECRAFT_USERNAME_LEN) {
                    "Offline username must be 1..$MAX_MINECRAFT_USERNAME_LEN characters"
                }
                require(!requestedName.equals(primary.username, ignoreCase = true)) {
                    "Secondary account '$requestedName' matches Primary's active username '${primary.username}'"
                }
            }
            SplitAccountMode.SAVED_ALT -> {
                val candidate = savedAccount
                    ?: throw IllegalArgumentException("Saved account #${req.savedAccountId} not found")
                require(!candidate.username.equals(primary.username, ignoreCase = true)) {
                    "Saved account '${candidate.username}' matches Primary's active username '${primary.username}'"
                }
                require(candidate.profileId == null || candidate.profileId != primary.profileId) {
                    "Saved account '${candidate.username}' shares Primary's active UUID"
                }
            }
        }
    }

    /**
     * Launches an isolated Secondary client JVM, tiles Primary's window, and prepares the
     * one-time authenticated loopback bootstrap handshake.
     */
    fun launchSecondary(req: SplitLaunchRequest): SplitStatusSnapshot {
        check(!SelfDestruct.isDestructed) { "Client is destructed" }
        ensureInitialized()

        val mc = NullableBypass.mc() ?: error("Minecraft client is unavailable")
        validateLaunchPreconditions(req)

        val (accountBootstrap, cliUsername) = resolveAccountBootstrap(mc, req)
        val selectedProxy = resolveSelectedProxy(req.proxyId)
        val (autoJoinServer, autoJoinProtocol, autoJoinLanPort) = resolveAutoJoinTarget(mc, req)
        if (autoJoinLanPort != null) {
            updateLocalSplitAllowedOfflineForBootstrap(mc, accountBootstrap)
        }

        val primaryGameDir = mc.gameDirectory.toPath()
        val slotDir = SplitProfileIsolator.prepareSlotDirectory(primaryGameDir, req.slotId, seedServersDat = true)

        SplitWindowController.captureBaselineIfNeeded()
        val tilePair = SplitWindowController.applySplitWindow(
            role = SplitRole.PRIMARY,
            altLabel = null,
            layout = req.layout,
            swapSides = req.swapSides,
            borderless = req.borderless,
        )
        val secondaryRect = tilePair?.second
        captureAndDisablePauseOnLostFocus(mc)

        val generatedSecret = SplitPeerAuth.generateSecret()
        val bootstrap = SplitBootstrapPayload(
            primaryPort = ClientInteropServer.PORT,
            layout = req.layout,
            swapSides = req.swapSides,
            borderless = req.borderless,
            focusFollowsAudio = req.focusFollowsAudio,
            targetRect = secondaryRect,
            proxy = selectedProxy,
            account = accountBootstrap,
            autoJoinServerAddress = autoJoinServer,
            autoJoinForcedProtocol = autoJoinProtocol,
            autoJoinLanPort = autoJoinLanPort,
            autoVaultLogin = req.autoVaultLogin,
        )

        val process = startSecondaryProcessOrRollback(
            mc = mc,
            primaryGameDir = primaryGameDir,
            slotDir = slotDir,
            generatedSecret = generatedSecret,
            cliUsername = cliUsername,
            heapMb = req.secondaryHeapMb,
            initialSize = secondaryRect?.let { it.width to it.height },
        )

        recordLaunchedSecondaryState(req, process, generatedSecret, bootstrap, accountBootstrap.username, autoJoinServer)
        startChildLogTailer(process)
        watchChildExit(process)
        emitStateChange()
        return statusSnapshot()
    }

    private fun validateLaunchPreconditions(req: SplitLaunchRequest) {
        synchronized(stateLock) {
            check(role != SplitRole.SECONDARY) { "Secondary instance cannot spawn another Split Client" }
            val activeProcess = childProcess?.isAlive == true
            val activeState = state in setOf(
                SplitLifecycleState.SPAWNING,
                SplitLifecycleState.HANDSHAKING,
                SplitLifecycleState.LINKED,
            )
            check(!activeProcess && !activeState) { "A Split Client session is already active ($state)" }
        }
        require(SplitProfileIsolator.SLOT_ID_REGEX.matches(req.slotId)) {
            "Invalid slotId '${req.slotId}'"
        }
        check(!ClientInteropServer.isSkipping && ClientInteropServer.PORT > 0) {
            "ClientInteropServer must be running to link Split Client"
        }
    }

    @Suppress("LongParameterList")
    private fun startSecondaryProcessOrRollback(
        mc: Minecraft,
        primaryGameDir: Path,
        slotDir: Path,
        generatedSecret: String,
        cliUsername: String,
        heapMb: Int,
        initialSize: Pair<Int, Int>?,
    ): Process {
        val hostSnapshot = HostJvmSnapshot.captureCurrent(
            primaryGameDir = primaryGameDir,
            primaryAssetsDir = resolveAssetsDir(primaryGameDir),
            primaryMcefLibrariesDir = resolveMcefLibrariesDir(),
        )
        val spawnSpec = SplitJvmCommandBuilder.buildSpawnSpec(
            input = hostSnapshot,
            slotDir = slotDir,
            primaryPort = ClientInteropServer.PORT,
            linkSecret = generatedSecret,
            initialUsername = cliUsername,
            heapMb = heapMb,
            initialSize = initialSize,
        )
        return try {
            startChildProcess(spawnSpec)
        } catch (err: Exception) {
            restorePauseOnLostFocus(mc)
            SplitWindowController.restoreBaseline()
            synchronized(stateLock) {
                role = SplitRole.STANDALONE
                state = SplitLifecycleState.ERROR
                lastError = "Failed to spawn Secondary JVM: ${err.message ?: err.javaClass.simpleName}"
            }
            emitStateChange()
            throw err
        }
    }

    @Suppress("LongParameterList")
    private fun recordLaunchedSecondaryState(
        req: SplitLaunchRequest,
        process: Process,
        generatedSecret: String,
        bootstrap: SplitBootstrapPayload,
        accountUsername: String,
        autoJoinServer: String?,
    ) {
        synchronized(stateLock) {
            role = SplitRole.PRIMARY
            state = SplitLifecycleState.SPAWNING
            slotId = req.slotId
            layout = req.layout
            swapSides = req.swapSides
            borderless = req.borderless
            focusFollowsAudio = req.focusFollowsAudio
            secondaryHeapMb = req.secondaryHeapMb
            childProcess = process
            childPid = process.pid()
            linkSecret = generatedSecret
            secondaryPort = 0
            secondarySecret = null
            pendingBootstrap = bootstrap
            peerTelemetry = null
            lastError = null
            recentLogs.clear()
            primaryFollowActive = false
            lastLaunchedUsername = accountUsername
            lastLaunchedOnlineAccount = isBootstrapAccountOnline(bootstrap.account)
            pendingAutoVaultLogin = req.autoVaultLogin && !autoJoinServer.isNullOrBlank()
            autoVaultRetriesRemaining = if (pendingAutoVaultLogin) MAX_AUTO_VAULT_RETRIES else 0
        }
    }

    /**
     * Updates Split window tiling, Focus-Follows-Audio, and optional focus-swap hotkey,
     * propagating layout updates to Secondary when linked.
     */
    fun updateLayout(
        layout: SplitLayout,
        swapSides: Boolean,
        borderless: Boolean,
        focusFollowsAudio: Boolean,
        focusSwapKey: String? = null,
    ): SplitStatusSnapshot {
        val normalizedKey = focusSwapKey?.let(::normalizeFocusSwapKey)
        val (activeRole, targetPort, targetSecret) = synchronized(stateLock) {
            this.layout = layout
            this.swapSides = swapSides
            this.borderless = borderless
            this.focusFollowsAudio = focusFollowsAudio
            if (normalizedKey != null) {
                this.focusSwapKey = normalizedKey
            }
            pendingBootstrap = pendingBootstrap?.copy(
                layout = layout,
                swapSides = swapSides,
                borderless = borderless,
                focusFollowsAudio = focusFollowsAudio,
            )
            Triple(role, secondaryPort, secondarySecret)
        }

        if (activeRole == SplitRole.PRIMARY && NullableBypass.mc() != null) {
            val pair = SplitWindowController.applySplitWindow(
                role = SplitRole.PRIMARY,
                altLabel = null,
                layout = layout,
                swapSides = swapSides,
                borderless = borderless,
            )
            if (targetPort > 0 && targetSecret != null) {
                val cmd = SplitPeerCommand(
                    type = SplitCommandType.UPDATE_WINDOW,
                    layout = layout,
                    swapSides = swapSides,
                    borderless = borderless,
                    focusFollowsAudio = focusFollowsAudio,
                    targetRect = pair?.second,
                )
                splitIoScope.launch {
                    runCatching { dispatchCommand(targetPort, targetSecret, cmd) }
                }
            }
        } else if (activeRole == SplitRole.SECONDARY && NullableBypass.mc() != null) {
            SplitWindowController.applySplitWindow(
                role = SplitRole.SECONDARY,
                altLabel = NullableBypass.mc()?.user?.name,
                layout = layout,
                swapSides = swapSides,
                borderless = borderless,
            )
        }

        emitStateChange()
        return statusSnapshot()
    }

    /**
     * Releases grabbed mouse input on the active window and transfers OS focus to the sibling instance.
     */
    fun swapFocus(): SplitCommandResult {
        val (activeRole, targetPort, targetSecret) = synchronized(stateLock) {
            when (role) {
                SplitRole.PRIMARY -> Triple(role, secondaryPort, secondarySecret)
                SplitRole.SECONDARY -> Triple(role, primaryPort, linkSecret)
                SplitRole.STANDALONE -> Triple(role, 0, null)
            }
        }
        if (activeRole == SplitRole.STANDALONE || targetPort <= 0 || targetSecret == null) {
            return SplitCommandResult(false, "NOT_LINKED", "Split Client peer is not linked")
        }

        SplitWindowController.releaseMouseAndPrepareFocusHandoff()
        return sendFocusRequest(targetPort, targetSecret)
    }

    /**
     * Dispatches a companion command from Primary to Secondary, updating follow-mode tracking
     * and committing any newly auto-registered Vault credentials returned by Secondary.
     */
    fun sendCommandToPeer(cmd: SplitPeerCommand): SplitCommandResult {
        val ctx = capturePeerDispatchContext()
        if (ctx.role != SplitRole.PRIMARY || ctx.secondaryPort <= 0 || ctx.secondarySecret == null) {
            return SplitCommandResult(false, "NOT_LINKED", "No Secondary peer is linked")
        }

        val effectiveCmd = prepareOutgoingCommand(cmd)
        val result = dispatchCommand(ctx.secondaryPort, ctx.secondarySecret, effectiveCmd)

        if (effectiveCmd.type == SplitCommandType.FOLLOW_MAIN &&
            !result.ok &&
            (result.status == "LOCKED_BY_OPSEC" || result.status == "DIMENSION_MISMATCH")
        ) {
            synchronized(stateLock) {
                primaryFollowActive = false
            }
        }

        if (effectiveCmd.type == SplitCommandType.VAULT_LOGIN &&
            result.ok &&
            !result.registeredPassword.isNullOrBlank()
        ) {
            val serverKey = effectiveCmd.serverAddress ?: ctx.serverKey
            val username = effectiveCmd.vaultUsername ?: ctx.username
            if (!serverKey.isNullOrBlank() && !username.isNullOrBlank()) {
                commitRegisteredVaultPassword(
                    vault = ServerAuthVaults.active,
                    serverKey = serverKey,
                    username = username,
                    password = result.registeredPassword,
                )
            }
        }

        emitStateChange()
        return result
    }

    /**
     * Commands Secondary to join Primary's current multiplayer server or loopback-published singleplayer world.
     */
    fun joinCurrentWorldOnSecondary(openLocalLanIfSingleplayer: Boolean = false): SplitCommandResult {
        val mc = NullableBypass.mc() ?: return SplitCommandResult(false, "NO_CLIENT", "Minecraft unavailable")
        val currentServer = mc.currentServer
        if (currentServer != null) {
            val forcedProto = getServerForcedProtocol(currentServer)?.version
            return sendCommandToPeer(
                SplitPeerCommand(
                    type = SplitCommandType.JOIN_SERVER,
                    serverAddress = currentServer.ip,
                    forcedProtocolVersion = forcedProto,
                ),
            )
        }

        val integrated = mc.singleplayerServer
            ?: return SplitCommandResult(false, "NOT_IN_WORLD", "Primary is not connected to a world")
        val splitServer = integrated as? ISplitLocalIntegratedServer
            ?: return SplitCommandResult(false, "UNSUPPORTED", "IntegratedServer split publish unavailable")

        val allowedOffline = synchronized(stateLock) {
            resolveAllowedOfflineLanUsername(
                telemetry = peerTelemetry,
                lastLaunchedUsername = lastLaunchedUsername,
                lastLaunchedOnlineAccount = lastLaunchedOnlineAccount,
            )
        }
        val alreadyPublished = splitServer.`liquidbounce$isLocalSplitPublished`()
        if (!alreadyPublished && !openLocalLanIfSingleplayer) {
            return SplitCommandResult(
                false,
                "LAN_NOT_PUBLISHED",
                "Singleplayer world is not published; enable openLocalLanIfSingleplayer to publish on 127.0.0.1",
            )
        }
        val port = runCatching {
            publishLocalSplitOnClientThread(mc, integrated, splitServer, allowedOffline)
        }.getOrElse { err ->
            return SplitCommandResult(
                false,
                "LAN_PUBLISH_FAILED",
                err.message ?: "Failed to publish local LAN",
            )
        }

        return sendCommandToPeer(
            SplitPeerCommand(
                type = SplitCommandType.JOIN_LAN,
                lanPort = port,
            ),
        )
    }

    private fun updateLocalSplitAllowedOfflineForBootstrap(
        mc: Minecraft,
        accountBootstrap: SplitAccountBootstrap,
    ) {
        val integrated = mc.singleplayerServer ?: return
        val splitServer = integrated as? ISplitLocalIntegratedServer ?: return
        if (!splitServer.`liquidbounce$isLocalSplitPublished`()) {
            return
        }
        val allowedOffline = if (isBootstrapAccountOnline(accountBootstrap)) null else accountBootstrap.username
        runCatching {
            publishLocalSplitOnClientThread(mc, integrated, splitServer, allowedOffline)
        }
    }

    private fun publishLocalSplitOnClientThread(
        mc: Minecraft,
        integrated: IntegratedServer,
        splitServer: ISplitLocalIntegratedServer,
        allowedOffline: String?,
    ): Int {
        val publishAction = {
            val port = splitServer.`liquidbounce$publishLocalSplit`(
                integrated.defaultGameType,
                integrated.worldData.isAllowCommands,
                allowedOffline,
            )
            splitServer.`liquidbounce$setAllowedOfflineSplitUsername`(allowedOffline)
            port
        }
        if (RenderSystem.isOnRenderThread()) {
            return publishAction()
        }
        val future = CompletableFuture<Int>()
        mc.execute {
            runCatching(publishAction).onSuccess(future::complete).onFailure(future::completeExceptionally)
        }
        return future.get(LAN_PUBLISH_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    }

    /**
     * Resolves Secondary's credential from Primary's [ServerAuthVaults.active] and sends a single
     * in-memory `VAULT_LOGIN` command to Secondary, committing any newly registered password back to Primary.
     */
    fun triggerVaultLoginOnSecondary(): SplitCommandResult {
        val ctx = capturePeerDispatchContext()
        val preconditionError = when {
            ctx.role != SplitRole.PRIMARY || ctx.secondaryPort <= 0 || ctx.secondarySecret == null ->
                SplitCommandResult(false, "NOT_LINKED", "No Secondary peer is linked")
            ctx.serverKey.isNullOrBlank() ->
                SplitCommandResult(false, "NO_SERVER", "Secondary is not connected to a server")
            ctx.username.isNullOrBlank() ->
                SplitCommandResult(false, "NO_USERNAME", "Secondary username is unknown")
            else -> null
        }
        if (preconditionError != null) {
            return preconditionError
        }

        val serverKey = ctx.serverKey!!
        val p2Username = ctx.username!!
        val (resolvedPassword, lookupError) = resolveVaultCredentialForPeer(
            vault = ServerAuthVaults.active,
            serverKey = serverKey,
            username = p2Username,
        )
        if (lookupError != null) {
            return lookupError
        }

        return sendCommandToPeer(
            SplitPeerCommand(
                type = SplitCommandType.VAULT_LOGIN,
                serverAddress = serverKey,
                vaultUsername = p2Username,
                vaultPassword = resolvedPassword,
            ),
        )
    }

    private fun capturePeerDispatchContext(): PeerDispatchContext = synchronized(stateLock) {
        val srv = peerTelemetry?.connectedServer?.takeIf { it.isNotBlank() }
            ?: NullableBypass.mc()?.currentServer?.ip
            ?: ServerObserver.activeEndpointKey.takeIf { it.isNotBlank() }
        val usr = peerTelemetry?.username?.takeIf { it.isNotBlank() } ?: lastLaunchedUsername
        PeerDispatchContext(role, secondaryPort, secondarySecret, srv, usr)
    }

    /**
     * Creates a single-use, 5-minute manual pairing code on Primary for attaching an externally launched client.
     */
    fun createManualPairingCode(): SplitStatusSnapshot {
        synchronized(stateLock) {
            check(role != SplitRole.SECONDARY) { "Secondary instance cannot create pairing codes" }
            pairingStore.create()
        }
        emitStateChange()
        return statusSnapshot()
    }

    /**
     * Redeems a single-use manual pairing code against a running Primary on loopback.
     */
    fun redeemManualPairingCode(primaryPort: Int, code: String): SplitCommandResult {
        require(primaryPort in 1..65535) { "Invalid primaryPort $primaryPort" }
        val trimmedCode = code.trim()
        require(trimmedCode.isNotEmpty()) { "Pairing code cannot be blank" }
        check(!ClientInteropServer.isSkipping && ClientInteropServer.PORT > 0) {
            "ClientInteropServer must be running to pair"
        }

        val (currentRole, currentState) = synchronized(stateLock) { role to state }
        if (currentRole != SplitRole.STANDALONE || currentState == SplitLifecycleState.LINKED) {
            return SplitCommandResult(false, "ALREADY_ACTIVE", "Client is already in a Split session")
        }

        val incomingSecret = SplitPeerAuth.generateSecret()
        val req = SplitPeerPairRequest(
            code = trimmedCode,
            pid = ProcessHandle.current().pid(),
            secondaryInteropPort = ClientInteropServer.PORT,
            secondaryPeerSecret = incomingSecret,
            slotId = DEFAULT_SLOT_ID,
        )
        val resp = postJson<SplitPeerPairResponse>(
            client = peerHttpClient,
            url = "http://127.0.0.1:$primaryPort/split-peer/pair",
            secret = null,
            bodyObj = req,
        ) ?: return SplitCommandResult(false, "PAIR_FAILED", "Pairing code rejected or Primary unreachable")

        synchronized(stateLock) {
            role = SplitRole.SECONDARY
            state = SplitLifecycleState.LINKED
            slotId = DEFAULT_SLOT_ID
            layout = resp.layout
            swapSides = resp.swapSides
            borderless = resp.borderless
            focusFollowsAudio = resp.focusFollowsAudio
            this.primaryPort = primaryPort
            linkSecret = resp.linkSecret
            secondaryPeerSecret = incomingSecret
            lastError = null
        }

        if (NullableBypass.mc() != null) {
            SplitWindowController.applySplitWindow(
                role = SplitRole.SECONDARY,
                altLabel = NullableBypass.mc()?.user?.name,
                layout = resp.layout,
                swapSides = resp.swapSides,
                borderless = resp.borderless,
                explicitRect = resp.targetRect,
            )
            NullableBypass.mc()?.let { mc ->
                captureAndDisablePauseOnLostFocus(mc)
            }
        }

        SplitCompanionAgent.startTelemetryLoop { telemetry ->
            postTelemetryToPrimary(telemetry)
        }
        emitStateChange()
        return SplitCommandResult(true, "LINKED", "Paired with Primary on port $primaryPort")
    }

    /**
     * Stops the linked Secondary session (gracefully or forcibly) and restores Primary's window baseline.
     */
    fun closeSecondary(killProcess: Boolean = true): SplitStatusSnapshot {
        val (activeRole, targetPort, targetSecret, proc) = synchronized(stateLock) {
            when (role) {
                SplitRole.PRIMARY -> Quad(role, secondaryPort, secondarySecret, childProcess)
                SplitRole.SECONDARY -> Quad(role, primaryPort, linkSecret, null)
                SplitRole.STANDALONE -> Quad(role, 0, null, null)
            }
        }

        when (activeRole) {
            SplitRole.PRIMARY -> {
                shutdownPrimaryPeer(targetPort, targetSecret, killProcess, proc)
                restoreWindowAndAudioWithTestHook()
            }
            SplitRole.SECONDARY -> {
                if (targetPort > 0 && targetSecret != null) {
                    notifyPrimaryOfDetach(targetPort, targetSecret)
                }
                SplitCompanionAgent.stopTelemetryLoop()
                restoreWindowAndAudioWithTestHook()
            }
            SplitRole.STANDALONE -> Unit
        }

        clearSessionToStandalone(newState = SplitLifecycleState.IDLE, clearLogs = false)
        emitStateChange()
        return statusSnapshot()
    }

    private fun shutdownPrimaryPeer(
        targetPort: Int,
        targetSecret: String?,
        killProcess: Boolean,
        proc: Process?,
    ) {
        if (targetPort > 0 && targetSecret != null) {
            val cmdType = if (killProcess) SplitCommandType.SHUTDOWN else SplitCommandType.PEER_DETACH
            runCatching {
                dispatchCommand(targetPort, targetSecret, SplitPeerCommand(type = cmdType), fast = true)
            }
        }
        if (killProcess && proc != null && proc.isAlive) {
            terminateProcessWithGrace(proc)
        }
    }

    private fun notifyPrimaryOfDetach(targetPort: Int, targetSecret: String) {
        val customNotifier = synchronized(stateLock) { testDetachNotifier }
        if (customNotifier != null) {
            runCatching { customNotifier.invoke(targetPort, targetSecret) }
            return
        }
        val request = Request.Builder()
            .url("http://127.0.0.1:$targetPort/split-peer/detach")
            .header(SplitPeerAuth.HEADER_SPLIT_SECRET, targetSecret)
            .post("{}".toRequestBody(JSON_MEDIA_TYPE))
            .build()
        runCatching {
            fastHttpClient.newCall(request).execute().close()
        }
    }

    private fun terminateProcessWithGrace(proc: Process) {
        thread(name = "SplitKillWatcher", isDaemon = true) {
            if (!proc.waitFor(SHUTDOWN_GRACE_WAIT_MS, TimeUnit.MILLISECONDS)) {
                proc.destroy()
                if (!proc.waitFor(SHUTDOWN_GRACE_WAIT_MS, TimeUnit.MILLISECONDS)) {
                    proc.destroyForcibly()
                }
            }
        }
    }

    /**
     * Cascades SelfDestruct from Primary to Secondary before wiping in-memory secrets and
     * client-only artifacts under `split/<slot>/`.
     */
    fun onSelfDestruct(wipe: Boolean) {
        val (activeRole, targetPort, targetSecret, gameDirOverride) = synchronized(stateLock) {
            Quad(role, secondaryPort, secondarySecret, testPrimaryGameDir)
        }

        if (activeRole == SplitRole.PRIMARY && targetPort > 0 && targetSecret != null) {
            runCatching {
                dispatchCommand(
                    port = targetPort,
                    secret = targetSecret,
                    cmd = SplitPeerCommand(type = SplitCommandType.PEER_SELF_DESTRUCT, boolArg = wipe),
                    fast = true,
                )
            }
        }

        if (activeRole == SplitRole.SECONDARY) {
            SplitCompanionAgent.stopTelemetryLoop()
        }

        restoreWindowAndAudioWithTestHook()

        clearSessionToStandalone(newState = SplitLifecycleState.IDLE, clearLogs = true)
        splitIoScope.coroutineContext.cancelChildren()

        if (wipe) {
            val resolvedDir = gameDirOverride ?: NullableBypass.mc()?.gameDirectory?.toPath()
            if (resolvedDir != null) {
                runCatching { SplitProfileIsolator.wipeSplitClientArtifacts(resolvedDir) }
            }
        }

        runCatching { emitStateChange() }
    }

    /**
     * Called on normal client exit (`LiquidBounce.shutdownClient`) to clean up spawned children.
     */
    fun onClientShutdown() {
        val (activeRole, proc, targetPort, targetSecret) = synchronized(stateLock) {
            Quad(role, childProcess, secondaryPort, secondarySecret)
        }
        if (activeRole == SplitRole.PRIMARY) {
            if (targetPort > 0 && targetSecret != null) {
                runCatching {
                    dispatchCommand(
                        targetPort,
                        targetSecret,
                        SplitPeerCommand(type = SplitCommandType.SHUTDOWN),
                        fast = true,
                    )
                }
            }
            if (proc != null && proc.isAlive) {
                runCatching { proc.destroy() }
            }
            clearSessionToStandalone(newState = SplitLifecycleState.IDLE, clearLogs = true)
        splitIoScope.coroutineContext.cancelChildren()
        } else if (activeRole == SplitRole.SECONDARY) {
            SplitCompanionAgent.stopTelemetryLoop()
        }
    }

    /**
     * Executes an in-place vanilla-reversion SelfDestruct on Secondary when commanded by Primary.
     */
    internal fun performSecondaryPeerSelfDestruct(wipe: Boolean) {
        SplitCompanionAgent.stopTelemetryLoop()
        restoreWindowAndAudioWithTestHook()
        clearSessionToStandalone(newState = SplitLifecycleState.IDLE, clearLogs = true)
        splitIoScope.coroutineContext.cancelChildren()

        SelfDestruct.destructClient(wipe = false)
        if (wipe) {
            SelfDestruct.wipeClient()
        }
    }

    internal fun performSecondaryPeerDetach() {
        SplitCompanionAgent.stopTelemetryLoop()
        restoreWindowAndAudioWithTestHook()
        clearSessionToStandalone(newState = SplitLifecycleState.IDLE, clearLogs = false)
        emitStateChange()
    }

    internal fun handleIncomingPeerDetach(): SplitCommandResult {
        val wasPrimary = synchronized(stateLock) { role == SplitRole.PRIMARY }
        if (!wasPrimary) {
            return SplitCommandResult(false, "NOT_PRIMARY", "Instance is not acting as Split Primary")
        }
        restoreWindowAndAudioWithTestHook()
        clearSessionToStandalone(newState = SplitLifecycleState.IDLE, clearLogs = false)
        emitStateChange()
        return SplitCommandResult(true, "DETACHED", "Secondary detached cleanly")
    }

    internal fun applySecondaryFocusFollowsAudio(enabled: Boolean) {
        synchronized(stateLock) {
            focusFollowsAudio = enabled
        }
        emitStateChange()
    }

    internal fun verifyIncomingPeerSecret(secret: String?): Boolean {
        val expected = synchronized(stateLock) {
            when (role) {
                SplitRole.SECONDARY -> secondaryPeerSecret
                SplitRole.PRIMARY, SplitRole.STANDALONE -> linkSecret
            }
        }
        return SplitPeerAuth.constantTimeEquals(expected, secret)
    }

    internal fun handleIncomingPeerRegister(req: SplitPeerRegisterRequest): SplitBootstrapPayload {
        require(req.secondaryInteropPort in 1..65535) { "Invalid secondaryInteropPort" }
        val bootstrap = synchronized(stateLock) {
            check(role == SplitRole.PRIMARY || state == SplitLifecycleState.SPAWNING || state == SplitLifecycleState.HANDSHAKING) {
                "Primary is not awaiting Secondary registration"
            }
            val payload = pendingBootstrap ?: error("No pending Split bootstrap payload")
            pendingBootstrap = null
            role = SplitRole.PRIMARY
            state = SplitLifecycleState.LINKED
            slotId = req.slotId
            childPid = req.pid
            secondaryPort = req.secondaryInteropPort
            secondarySecret = req.secondaryPeerSecret
            lastError = null
            payload
        }
        emitStateChange()
        return bootstrap
    }

    internal fun handleIncomingPeerPair(req: SplitPeerPairRequest): SplitPeerPairResponse {
        require(req.secondaryInteropPort in 1..65535) { "Invalid secondaryInteropPort" }
        val activeState = synchronized(stateLock) { role to state }
        if (activeState.first == SplitRole.SECONDARY || activeState.second == SplitLifecycleState.LINKED) {
            throw IllegalStateException("Split session is already active")
        }

        val redeemedSecret = pairingStore.redeem(req.code)
            ?: throw SecurityException("Invalid or expired pairing code")

        var secondaryRect: SplitRect? = null
        val snapshot = synchronized(stateLock) {
            Triple(layout, swapSides, borderless)
        }
        if (NullableBypass.mc() != null) {
            SplitWindowController.captureBaselineIfNeeded()
            secondaryRect = SplitWindowController.applySplitWindow(
                role = SplitRole.PRIMARY,
                altLabel = null,
                layout = snapshot.first,
                swapSides = snapshot.second,
                borderless = snapshot.third,
            )?.second
            NullableBypass.mc()?.let(::captureAndDisablePauseOnLostFocus)
        }

        val response = synchronized(stateLock) {
            role = SplitRole.PRIMARY
            state = SplitLifecycleState.LINKED
            slotId = req.slotId.takeIf { SplitProfileIsolator.SLOT_ID_REGEX.matches(it) } ?: DEFAULT_SLOT_ID
            childPid = req.pid
            linkSecret = redeemedSecret
            secondaryPort = req.secondaryInteropPort
            secondarySecret = req.secondaryPeerSecret
            pendingBootstrap = null
            lastError = null
            SplitPeerPairResponse(
                linkSecret = redeemedSecret,
                primaryPort = ClientInteropServer.PORT,
                layout = layout,
                swapSides = swapSides,
                borderless = borderless,
                focusFollowsAudio = focusFollowsAudio,
                targetRect = secondaryRect,
            )
        }
        emitStateChange()
        return response
    }

    internal fun handleIncomingPeerTelemetry(telemetry: SplitPeerTelemetry) {
        val shouldTriggerVaultLogin = synchronized(stateLock) {
            peerTelemetry = telemetry
            if (state == SplitLifecycleState.HANDSHAKING || state == SplitLifecycleState.SPAWNING) {
                state = SplitLifecycleState.LINKED
            }
            pendingAutoVaultLogin &&
                autoVaultRetriesRemaining > 0 &&
                !telemetry.connectedServer.isNullOrBlank() &&
                !telemetry.isLanWorld &&
                telemetry.x != null
        }
        if (shouldTriggerVaultLogin && autoVaultInFlight.compareAndSet(false, true)) {
            splitIoScope.launch {
                try {
                    executeAutoVaultLoginAttempt()
                } finally {
                    autoVaultInFlight.set(false)
                }
            }
        }
        emitStateChange()
    }

    private fun executeAutoVaultLoginAttempt() {
        val result = triggerVaultLoginOnSecondary()
        synchronized(stateLock) {
            if (result.status != "NOT_CONNECTED") {
                pendingAutoVaultLogin = false
                autoVaultRetriesRemaining = 0
            } else {
                autoVaultRetriesRemaining -= 1
                if (autoVaultRetriesRemaining <= 0) {
                    pendingAutoVaultLogin = false
                }
            }
        }
    }

    internal fun handleIncomingPeerCommand(cmd: SplitPeerCommand): SplitCommandResult =
        SplitCompanionAgent.handleCommand(cmd)

    internal fun handleIncomingPeerFocus(): SplitCommandResult {
        SplitWindowController.focusThisWindow()
        return SplitCommandResult(true, "OK", "Focused window")
    }

    /**
     * Resolves a single credential from [vault] for `(serverKey, username)` preferring unlocked
     * `VaultTier.USER`, falling back to `VaultTier.MCP`, or reporting `VAULT_LOCKED_ON_PRIMARY`.
     */
    internal fun resolveVaultCredentialForPeer(
        vault: ServerAuthVault,
        serverKey: String,
        username: String,
    ): Pair<String?, SplitCommandResult?> {
        val userEntry = vault.lookup(
            server = serverKey,
            username = username,
            includeUserVault = true,
            includeMcpVault = false,
        )
        if (userEntry != null) {
            return userEntry.entry.password to null
        }

        val mcpEntry = vault.lookup(
            server = serverKey,
            username = username,
            includeUserVault = false,
            includeMcpVault = true,
        )
        if (mcpEntry != null) {
            return mcpEntry.entry.password to null
        }

        if (vault.isUserVaultInitialized() && !vault.isUserVaultUnlocked()) {
            return null to SplitCommandResult(
                ok = false,
                status = "VAULT_LOCKED_ON_PRIMARY",
                message = "Primary User Vault is locked; unlock it on Primary before granting credentials",
            )
        }
        return null to null
    }

    /**
     * Commits a newly registered Secondary password back into Primary's [vault]
     * (`VaultTier.USER` when unlocked, otherwise `VaultTier.MCP`).
     */
    internal fun commitRegisteredVaultPassword(
        vault: ServerAuthVault,
        serverKey: String,
        username: String,
        password: String,
    ) {
        val targetTier = if (vault.isUserVaultUnlocked()) VaultTier.USER else VaultTier.MCP
        vault.recordSuccessfulLogin(
            server = serverKey,
            username = username,
            usedPassword = password,
            preferredTier = targetTier,
            lastResult = "AUTHENTICATED",
        )
    }

    internal fun isAutoVaultInFlightForTest(): Boolean = autoVaultInFlight.get()

    internal fun isAutoVaultPendingForTest(): Boolean = synchronized(stateLock) { pendingAutoVaultLogin }

    internal fun resetForTest() {
        synchronized(stateLock) {
            role = SplitRole.STANDALONE
            state = SplitLifecycleState.IDLE
            slotId = DEFAULT_SLOT_ID
            layout = SplitLayout.SIDE_BY_SIDE_50_50
            swapSides = false
            borderless = false
            focusFollowsAudio = true
            focusSwapKey = DEFAULT_FOCUS_SWAP_KEY
            secondaryHeapMb = DEFAULT_SECONDARY_HEAP_MB
            childProcess = null
            childPid = null
            linkSecret = null
            primaryPort = 0
            secondaryPort = 0
            secondarySecret = null
            secondaryPeerSecret = null
            pendingBootstrap = null
            peerTelemetry = null
            lastError = null
            recentLogs.clear()
            savedPauseOnLostFocus = null
            primaryFollowActive = false
            primaryFollowRadius = DEFAULT_FOLLOW_RADIUS
            lastLaunchedUsername = null
            lastLaunchedOnlineAccount = false
            pendingAutoVaultLogin = false
            autoVaultRetriesRemaining = 0
            clientInitialized = false
            pendingInteropPort = 0
            testPrimaryGameDir = null
            testCommandDispatcher = null
            testWindowRestoreAction = null
            testDetachNotifier = null
            testRegisterHandler = null
            pairingStore.clear()
        }
    }

    @Suppress("LongParameterList")
    internal fun installTestLinkedSession(
        linkSecret: String,
        secondaryPort: Int,
        secondarySecret: String,
        slotId: String = DEFAULT_SLOT_ID,
        primaryGameDir: Path,
        pendingAutoVaultLogin: Boolean = false,
        maxAutoVaultRetries: Int = MAX_AUTO_VAULT_RETRIES,
        commandDispatcher: ((Int, String, SplitPeerCommand) -> SplitCommandResult)? = null,
        windowRestoreAction: (() -> Unit)? = null,
    ) {
        synchronized(stateLock) {
            role = SplitRole.PRIMARY
            state = SplitLifecycleState.LINKED
            this.slotId = slotId
            this.linkSecret = linkSecret
            this.secondaryPort = secondaryPort
            this.secondarySecret = secondarySecret
            this.pendingAutoVaultLogin = pendingAutoVaultLogin
            this.autoVaultRetriesRemaining = if (pendingAutoVaultLogin) maxAutoVaultRetries else 0
            this.testPrimaryGameDir = primaryGameDir
            this.testCommandDispatcher = commandDispatcher
            this.testWindowRestoreAction = windowRestoreAction
        }
    }

    internal fun installTestSecondarySession(
        primaryPort: Int,
        linkSecret: String,
        secondaryPeerSecret: String,
        slotId: String = DEFAULT_SLOT_ID,
        windowRestoreAction: (() -> Unit)? = null,
        detachNotifier: ((Int, String) -> Unit)? = null,
    ) {
        synchronized(stateLock) {
            role = SplitRole.SECONDARY
            state = SplitLifecycleState.LINKED
            this.slotId = slotId
            this.primaryPort = primaryPort
            this.linkSecret = linkSecret
            this.secondaryPeerSecret = secondaryPeerSecret
            this.testWindowRestoreAction = windowRestoreAction
            this.testDetachNotifier = detachNotifier
        }
    }

    internal fun installTestHandshakingSecondaryForInitTest(
        primaryPort: Int,
        linkSecret: String,
        secondaryPeerSecret: String,
        registerHandler: (PendingRegisterParams) -> Unit,
    ) {
        synchronized(stateLock) {
            role = SplitRole.SECONDARY
            state = SplitLifecycleState.HANDSHAKING
            this.primaryPort = primaryPort
            this.linkSecret = linkSecret
            this.secondaryPeerSecret = secondaryPeerSecret
            this.clientInitialized = false
            this.pendingInteropPort = 0
            this.testRegisterHandler = registerHandler
        }
    }

    internal fun resolveAllowedOfflineLanUsername(
        telemetry: SplitPeerTelemetry?,
        lastLaunchedUsername: String?,
        lastLaunchedOnlineAccount: Boolean,
    ): String? {
        val isPeerOnline = telemetry?.onlineAccount ?: lastLaunchedOnlineAccount
        if (isPeerOnline) {
            return null
        }
        return telemetry?.username?.takeIf { it.isNotBlank() }
            ?: lastLaunchedUsername?.takeIf { it.isNotBlank() }
    }

    private fun isBootstrapAccountOnline(account: SplitAccountBootstrap): Boolean =
        account.onlineUuid ||
            (account.mode == SplitAccountMode.SAVED_ALT && !account.accessToken.isNullOrBlank())

    internal fun installTestPendingLaunch(
        linkSecret: String,
        slotId: String = DEFAULT_SLOT_ID,
        primaryGameDir: Path,
        bootstrap: SplitBootstrapPayload,
    ) {
        synchronized(stateLock) {
            role = SplitRole.PRIMARY
            state = SplitLifecycleState.SPAWNING
            this.slotId = slotId
            this.linkSecret = linkSecret
            this.testPrimaryGameDir = primaryGameDir
            this.pendingBootstrap = bootstrap
        }
    }

    private fun resolveAccountBootstrap(
        mc: Minecraft,
        req: SplitLaunchRequest,
    ): Pair<SplitAccountBootstrap, String> {
        val primary = PrimaryIdentity(mc.user.name, mc.user.profileId)
        if (req.accountMode == SplitAccountMode.CRACKED) {
            validateAccountCollision(req, primary, savedAccount = null)
            val username = req.offlineUsername!!.trim()
            return SplitAccountBootstrap(
                mode = SplitAccountMode.CRACKED,
                username = username,
                uuid = null,
                accessToken = null,
                accountType = AccountService.CRACKED.serialName,
                onlineUuid = false,
            ) to username
        }

        val idx = req.savedAccountId ?: throw IllegalArgumentException("Missing savedAccountId")
        val account = AccountManager.accounts.getOrNull(idx)
            ?: throw IllegalArgumentException("Saved account #$idx not found")
        if (account.profile == null) {
            wrapSavedAltAuthFailure(account.username) { account.refresh() }
        }
        val candidate = AccountCandidate(
            id = idx,
            username = account.profile?.name ?: account.username,
            profileId = account.profile?.id,
            isCracked = account is CrackedAccount,
        )
        validateAccountCollision(req, primary, candidate)

        if (account is CrackedAccount) {
            val crackedName = candidate.username
            return SplitAccountBootstrap(
                mode = SplitAccountMode.CRACKED,
                username = crackedName,
                uuid = candidate.profileId?.toString(),
                accessToken = null,
                accountType = AccountService.CRACKED.serialName,
                onlineUuid = false,
            ) to crackedName
        }

        return buildSavedAltBootstrap(
            req = req,
            primary = primary,
            candidate = candidate,
            accountType = account.service.serialName,
        ) {
            val (session, _) = account.login()
            Triple(session.name, session.profileId, session.accessToken)
        } to NEUTRAL_ONLINE_PLACEHOLDER
    }

    internal fun buildSavedAltBootstrap(
        req: SplitLaunchRequest,
        primary: PrimaryIdentity,
        candidate: AccountCandidate,
        accountType: String,
        loginBlock: () -> Triple<String, UUID, String>,
    ): SplitAccountBootstrap {
        validateAccountCollision(req, primary, candidate)
        val (sessionName, sessionUuid, accessToken) = wrapSavedAltAuthFailure(candidate.username) {
            loginBlock()
        }
        validateAccountCollision(
            req = req,
            primary = primary,
            savedAccount = AccountCandidate(
                id = candidate.id,
                username = sessionName,
                profileId = sessionUuid,
                isCracked = false,
            ),
        )
        return SplitAccountBootstrap(
            mode = SplitAccountMode.SAVED_ALT,
            username = sessionName,
            uuid = sessionUuid.toString(),
            accessToken = accessToken,
            accountType = accountType,
            onlineUuid = true,
        )
    }

    private fun resolveSelectedProxy(proxyId: Int?): Proxy? {
        if (proxyId == null || proxyId < 0) {
            return null
        }
        return ProxyManager.getProxyAt(proxyId)
            ?: throw IllegalArgumentException("Saved proxy #$proxyId not found")
    }

    private fun resolveAutoJoinTarget(
        mc: Minecraft,
        req: SplitLaunchRequest,
    ): Triple<String?, Int?, Int?> {
        if (!req.autoJoinCurrentWorld) {
            return Triple(null, null, null)
        }
        val currentServer = mc.currentServer
        if (currentServer != null) {
            val forcedProto = getServerForcedProtocol(currentServer)?.version
            return Triple(currentServer.ip, forcedProto, null)
        }
        val integrated = mc.singleplayerServer
        val splitServer = integrated as? ISplitLocalIntegratedServer
        if (integrated != null && splitServer != null && splitServer.`liquidbounce$isLocalSplitPublished`()) {
            return Triple(null, null, integrated.port)
        }
        return Triple(null, null, null)
    }

    private fun resolveAssetsDir(primaryGameDir: Path): Path? =
        primaryGameDir.resolve("assets").takeIf { Files.isDirectory(it) }

    private fun resolveMcefLibrariesDir(): Path? {
        val fromEnv = env("LB_BROWSER_LIBRARIES", "net.ccbluex.liquidbounce.browser.libraries")?.let(Path::of)
        val candidate = fromEnv ?: ConfigSystem.rootFolder.toPath().resolve("mcef").resolve("libraries")
        return candidate.takeIf { Files.isDirectory(it) }
    }

    private fun startChildProcess(spec: SpawnProcessSpec): Process {
        val builder = ProcessBuilder(spec.command)
            .directory(spec.workingDirectory.toFile())
            .redirectErrorStream(true)
        builder.environment().apply {
            clear()
            putAll(spec.environment)
        }
        return builder.start()
    }

    private fun startChildLogTailer(process: Process) {
        thread(name = "SplitChildLog-${process.pid()}", isDaemon = true) {
            runCatching {
                process.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        synchronized(stateLock) {
                            if (recentLogs.size >= MAX_RECENT_LOGS) {
                                recentLogs.removeFirst()
                            }
                            recentLogs.addLast(line)
                        }
                    }
                }
            }
        }
    }

    private fun watchChildExit(process: Process) {
        process.onExit().thenRun {
            val exitedUnexpectedly = synchronized(stateLock) {
                if (childProcess !== process) {
                    return@thenRun
                }
                val code = runCatching { process.exitValue() }.getOrDefault(0)
                val wasActive = state != SplitLifecycleState.IDLE
                childProcess = null
                childPid = null
                secondaryPort = 0
                secondarySecret = null
                linkSecret = null
                pendingBootstrap = null
                peerTelemetry = null
                primaryFollowActive = false
                role = SplitRole.STANDALONE
                if (wasActive && code != 0) {
                    state = SplitLifecycleState.ERROR
                    lastError = "Secondary exited with code $code"
                    true
                } else {
                    state = SplitLifecycleState.IDLE
                    false
                }
            }
            if (exitedUnexpectedly) {
                logger.warn("[Split] Secondary JVM exited unexpectedly")
            }
            restorePrimaryWindowAndAudio()
            emitStateChange()
        }
    }

    private suspend fun registerSecondaryWithPrimary(
        targetPrimaryPort: Int,
        linkSecret: String,
        secondaryInteropPort: Int,
        secondaryIncomingSecret: String,
        activeSlot: String,
    ) {
        val req = SplitPeerRegisterRequest(
            pid = ProcessHandle.current().pid(),
            secondaryInteropPort = secondaryInteropPort,
            secondaryPeerSecret = secondaryIncomingSecret,
            slotId = activeSlot,
        )
        var bootstrap: SplitBootstrapPayload? = null
        for (attempt in 1..REGISTER_MAX_ATTEMPTS) {
            if (SelfDestruct.isDestructed) {
                return
            }
            bootstrap = postJson<SplitBootstrapPayload>(
                client = peerHttpClient,
                url = "http://127.0.0.1:$targetPrimaryPort/split-peer/register",
                secret = linkSecret,
                bodyObj = req,
                gson = fileGson,
            )
            if (bootstrap != null) {
                break
            }
            if (attempt < REGISTER_MAX_ATTEMPTS) {
                delay(REGISTER_RETRY_DELAY_MS)
            }
        }

        if (bootstrap == null) {
            synchronized(stateLock) {
                state = SplitLifecycleState.ERROR
                lastError = "Failed to register Secondary with Primary on port $targetPrimaryPort"
            }
            emitStateChange()
            return
        }

        synchronized(stateLock) {
            state = SplitLifecycleState.LINKED
            layout = bootstrap.layout
            swapSides = bootstrap.swapSides
            borderless = bootstrap.borderless
            focusFollowsAudio = bootstrap.focusFollowsAudio
            lastError = null
        }

        NullableBypass.mc()?.let(::captureAndDisablePauseOnLostFocus)
        SplitCompanionAgent.applyBootstrap(bootstrap)
        SplitCompanionAgent.startTelemetryLoop { telemetry ->
            postTelemetryToPrimary(telemetry)
        }
        emitStateChange()
    }

    private fun postTelemetryToPrimary(telemetry: SplitPeerTelemetry) {
        val (targetPort, secret) = synchronized(stateLock) {
            if (role != SplitRole.SECONDARY) {
                return
            }
            primaryPort to linkSecret
        }
        if (targetPort <= 0 || secret.isNullOrEmpty()) {
            return
        }
        val body = interopGson.toJson(telemetry).toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("http://127.0.0.1:$targetPort/split-peer/telemetry")
            .header(SplitPeerAuth.HEADER_SPLIT_SECRET, secret)
            .post(body)
            .build()
        peerHttpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) {
                logger.debug("[Split] Telemetry rejected by Primary: HTTP {}", resp.code)
            }
        }
    }

    private fun dispatchCommand(
        port: Int,
        secret: String,
        cmd: SplitPeerCommand,
        fast: Boolean = false,
    ): SplitCommandResult {
        val customDispatcher = synchronized(stateLock) { testCommandDispatcher }
        if (customDispatcher != null) {
            return customDispatcher.invoke(port, secret, cmd)
        }
        val client = if (fast) fastHttpClient else peerHttpClient
        return postJson<SplitCommandResult>(
            client = client,
            url = "http://127.0.0.1:$port/split-peer/command",
            secret = secret,
            bodyObj = cmd,
        ) ?: SplitCommandResult(false, "PEER_UNREACHABLE", "Secondary peer is unreachable")
    }

    private fun sendFocusRequest(port: Int, secret: String): SplitCommandResult {
        val body = "{}".toRequestBody(JSON_MEDIA_TYPE)
        val request = Request.Builder()
            .url("http://127.0.0.1:$port/split-peer/focus")
            .header(SplitPeerAuth.HEADER_SPLIT_SECRET, secret)
            .post(body)
            .build()
        return runCatching {
            fastHttpClient.newCall(request).execute().use { resp ->
                val raw = resp.body.string()
                if (resp.isSuccessful && raw.isNotBlank()) {
                    interopGson.fromJson(raw, SplitCommandResult::class.java)
                } else if (resp.isSuccessful) {
                    SplitCommandResult(true, "OK", "Swapped focus")
                } else {
                    SplitCommandResult(false, "HTTP_${resp.code}", "Focus request failed (${resp.code})")
                }
            }
        }.getOrElse { err ->
            SplitCommandResult(false, "PEER_UNREACHABLE", err.message ?: "Focus swap failed")
        }
    }

    private inline fun <reified T> postJson(
        client: OkHttpClient,
        url: String,
        secret: String?,
        bodyObj: Any,
        gson: Gson = interopGson,
    ): T? {
        val body = gson.toJson(bodyObj).toRequestBody(JSON_MEDIA_TYPE)
        val builder = Request.Builder()
            .url(url)
            .post(body)
        if (!secret.isNullOrEmpty()) {
            builder.header(SplitPeerAuth.HEADER_SPLIT_SECRET, secret)
        }
        return runCatching {
            client.newCall(builder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@use null
                }
                val raw = resp.body.string()
                if (raw.isBlank()) null else gson.fromJson(raw, T::class.java)
            }
        }.getOrNull()
    }

    private fun prepareOutgoingCommand(cmd: SplitPeerCommand): SplitPeerCommand {
        val mc = NullableBypass.mc()
        val player = mc?.player
        val level = mc?.level
        return when (cmd.type) {
            SplitCommandType.FOLLOW_MAIN -> {
                val radius = (cmd.followRadius ?: DEFAULT_FOLLOW_RADIUS).coerceAtLeast(1.0)
                synchronized(stateLock) {
                    primaryFollowActive = true
                    primaryFollowRadius = radius
                }
                cmd.copy(
                    targetX = cmd.targetX ?: player?.x,
                    targetY = cmd.targetY ?: player?.y,
                    targetZ = cmd.targetZ ?: player?.z,
                    targetDimension = cmd.targetDimension ?: level?.dimension()?.identifier()?.toString(),
                    followRadius = radius,
                )
            }
            SplitCommandType.COME_HERE -> {
                synchronized(stateLock) {
                    primaryFollowActive = false
                }
                cmd.copy(
                    targetX = cmd.targetX ?: player?.x,
                    targetY = cmd.targetY ?: player?.y,
                    targetZ = cmd.targetZ ?: player?.z,
                    targetDimension = cmd.targetDimension ?: level?.dimension()?.identifier()?.toString(),
                )
            }
            SplitCommandType.HOLD_POSITION,
            SplitCommandType.STOP_ALL,
            SplitCommandType.BARITONE_CMD,
            SplitCommandType.GOAL_CMD,
            SplitCommandType.DISCONNECT,
            SplitCommandType.SHUTDOWN,
            SplitCommandType.PEER_DETACH,
            SplitCommandType.PEER_SELF_DESTRUCT,
            SplitCommandType.JOIN_SERVER,
            SplitCommandType.JOIN_LAN -> {
                synchronized(stateLock) {
                    primaryFollowActive = false
                }
                cmd
            }
            else -> cmd
        }
    }

    private fun captureAndDisablePauseOnLostFocus(mc: Minecraft) {
        mc.execute {
            val saved = synchronized(stateLock) { savedPauseOnLostFocus }
            if (saved == null) {
                synchronized(stateLock) {
                    savedPauseOnLostFocus = mc.options.pauseOnLostFocus
                }
            }
            mc.options.pauseOnLostFocus = false
        }
    }

    private fun restorePauseOnLostFocus(mc: Minecraft) {
        val previous = synchronized(stateLock) {
            savedPauseOnLostFocus.also { savedPauseOnLostFocus = null }
        } ?: return
        mc.execute {
            mc.options.pauseOnLostFocus = previous
        }
    }

    private inline fun <T> wrapSavedAltAuthFailure(username: String, block: () -> T): T =
        try {
            block()
        } catch (e: Exception) {
            throw IllegalStateException(
                "Failed to authenticate saved Alt '$username': ${sanitizeAuthExceptionMessage(e)}",
                e,
            )
        }

    private fun sanitizeAuthExceptionMessage(e: Exception): String {
        val raw = e.message?.trim()
        if (raw.isNullOrEmpty()) {
            return e.javaClass.simpleName
        }
        return raw.replace(Regex("(?i)(bearer\\s+|access_token=|token=)[A-Za-z0-9._-]+"), "$1<redacted>")
    }

    private fun restoreWindowAndAudioWithTestHook() {
        val customRestore = synchronized(stateLock) { testWindowRestoreAction }
        if (customRestore != null) {
            runCatching { customRestore.invoke() }
        } else {
            restorePrimaryWindowAndAudio()
        }
    }

    private fun restorePrimaryWindowAndAudio() {
        val mc = NullableBypass.mc()
        if (mc != null) {
            restorePauseOnLostFocus(mc)
        }
        SplitWindowController.restoreBaseline()
    }

    private fun clearSessionToStandalone(newState: SplitLifecycleState, clearLogs: Boolean) {
        synchronized(stateLock) {
            role = SplitRole.STANDALONE
            state = newState
            childProcess = null
            childPid = null
            linkSecret = null
            primaryPort = 0
            secondaryPort = 0
            secondarySecret = null
            secondaryPeerSecret = null
            pendingBootstrap = null
            peerTelemetry = null
            primaryFollowActive = false
            lastLaunchedUsername = null
            lastLaunchedOnlineAccount = false
            pendingAutoVaultLogin = false
            autoVaultRetriesRemaining = 0
            pairingStore.clear()
            if (clearLogs) {
                recentLogs.clear()
                lastError = null
            }
        }
    }

    private fun normalizeFocusSwapKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals("none", ignoreCase = true)) {
            return UNBOUND_KEY_NAME
        }
        return inputByName(trimmed).name
    }

    private fun emitStateChange() {
        runCatching {
            EventManager.callEvent(SplitStateChangeEvent(statusSnapshot()))
        }
    }

    private fun onGameTick() {
        if (SelfDestruct.isDestructed) {
            return
        }
        val shouldPushFollow = synchronized(stateLock) {
            tickCounter++
            role == SplitRole.PRIMARY &&
                state == SplitLifecycleState.LINKED &&
                primaryFollowActive &&
                tickCounter % FOLLOW_PUSH_TICK_INTERVAL == 0
        }
        if (!shouldPushFollow) {
            return
        }

        val mc = NullableBypass.mc() ?: return
        val player = mc.player ?: return
        val level = mc.level ?: return
        val (targetPort, targetSecret, radius) = synchronized(stateLock) {
            Triple(secondaryPort, secondarySecret, primaryFollowRadius)
        }
        if (targetPort <= 0 || targetSecret == null || !followPushInFlight.compareAndSet(false, true)) {
            return
        }

        val cmd = SplitPeerCommand(
            type = SplitCommandType.FOLLOW_MAIN,
            targetX = player.x,
            targetY = player.y,
            targetZ = player.z,
            targetDimension = level.dimension().identifier().toString(),
            followRadius = radius,
        )
        splitIoScope.launch {
            try {
                val res = dispatchCommand(targetPort, targetSecret, cmd, fast = true)
                if (!res.ok && (res.status == "LOCKED_BY_OPSEC" || res.status == "DIMENSION_MISMATCH")) {
                    synchronized(stateLock) {
                        primaryFollowActive = false
                    }
                    emitStateChange()
                }
            } finally {
                followPushInFlight.set(false)
            }
        }
    }

    private fun onGameRender() {
        if (SelfDestruct.isDestructed) {
            return
        }
        val (activeRole, activeState, audioFollowsFocus) = synchronized(stateLock) {
            Triple(role, state, focusFollowsAudio)
        }
        if (activeRole == SplitRole.SECONDARY) {
            SplitCompanionAgent.captureRenderTickSnapshot()
        }
        val now = System.currentTimeMillis()
        if (now - lastFocusAudioCheckMs >= FOCUS_AUDIO_CHECK_INTERVAL_MS) {
            lastFocusAudioCheckMs = now
            val splitActive = activeRole != SplitRole.STANDALONE && activeState == SplitLifecycleState.LINKED
            SplitWindowController.tickFocusAndAudio(
                splitActive = splitActive,
                focusFollowsAudio = audioFollowsFocus,
            )
        }
    }

    private fun onKeyboardKey(event: KeyboardKeyEvent) {
        if (SelfDestruct.isDestructed || !event.isPressed || event.screen != null) {
            return
        }
        val mc = NullableBypass.mc() ?: return
        if (mc.gui.screen() != null) {
            return
        }
        val (activeRole, activeState, configuredKey) = synchronized(stateLock) {
            Triple(role, state, focusSwapKey)
        }
        if (activeRole == SplitRole.STANDALONE || activeState != SplitLifecycleState.LINKED) {
            return
        }
        if (configuredKey.isBlank() || configuredKey == UNBOUND_KEY_NAME) {
            return
        }
        val targetKey = inputByName(configuredKey)
        if (targetKey == InputConstants.UNKNOWN || event.key != targetKey) {
            return
        }
        if (!focusSwapInFlight.compareAndSet(false, true)) {
            return
        }
        SplitWindowController.releaseMouseAndPrepareFocusHandoff()
        splitIoScope.launch {
            try {
                swapFocus()
            } finally {
                focusSwapInFlight.set(false)
            }
        }
    }

    private object Listener : EventListener {
        @Suppress("unused")
        private val tickHandler = handler<GameTickEvent> {
            onGameTick()
        }

        @Suppress("unused")
        private val renderHandler = handler<GameRenderEvent> {
            onGameRender()
        }

        @Suppress("unused")
        private val keyHandler = handler<KeyboardKeyEvent> { event ->
            onKeyboardKey(event)
        }

        override val running: Boolean
            get() = !SelfDestruct.isDestructed
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    internal data class PendingRegisterParams(
        val targetPrimaryPort: Int,
        val linkSecret: String,
        val secondaryInteropPort: Int,
        val secondaryIncomingSecret: String,
        val activeSlot: String,
    )

    private data class PeerDispatchContext(
        val role: SplitRole,
        val secondaryPort: Int,
        val secondarySecret: String?,
        val serverKey: String?,
        val username: String?,
    )
}
