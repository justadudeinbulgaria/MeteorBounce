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
package net.ccbluex.liquidbounce.utils.client

import com.mojang.brigadier.tree.ArgumentCommandNode
import com.mojang.brigadier.tree.CommandNode
import net.ccbluex.fastutil.objectRBTreeSetOf
import net.ccbluex.liquidbounce.api.thirdparty.IpInfoApi
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.ServerConnectEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.waitMatchesWithTimeout
import net.ccbluex.liquidbounce.features.module.modules.exploit.ModulePlugins
import net.ccbluex.liquidbounce.features.module.modules.misc.ModuleAntiCheatDetect
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatProfile
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatReport
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatScorer
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatSignals
import net.ccbluex.liquidbounce.frankenstein.anticheat.PingSample
import net.ccbluex.liquidbounce.frankenstein.anticheat.SetbackHint
import net.ccbluex.liquidbounce.features.misc.proxy.ProxyManager
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleProtocolAutoAdapter
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecStatusFeed
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PassiveFingerprintAnalyzer
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PingStreamAnalysis
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProtocolSessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProxySessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerPosture
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerSoftware
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCounters
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.FIRST_PRIORITY
import net.ccbluex.liquidbounce.utils.text.asPlainText
import net.fabricmc.fabric.impl.networking.CommonRegisterPayload
import net.fabricmc.fabric.impl.networking.CommonVersionPayload
import net.fabricmc.fabric.impl.networking.RegistrationPayload
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.commands.synchronization.SuggestionProviders
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.common.custom.BrandPayload
import net.minecraft.network.protocol.common.custom.CustomPacketPayload
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks
import net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket
import net.minecraft.network.protocol.game.ClientboundCommandsPacket
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ClientboundSetTimePacket
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ServerboundCommandSuggestionPacket
import net.minecraft.network.protocol.login.ClientboundHelloPacket
import net.minecraft.resources.Identifier
import net.minecraft.server.packs.repository.KnownPack
import java.net.InetAddress
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import java.util.NavigableSet
import java.util.concurrent.ConcurrentSkipListSet
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.time.Duration

@Suppress("TooManyFunctions")
object ServerObserver : EventListener {

    @Suppress("SpellCheckingInspection")
    private val knownAntiCheats = setOf(
        "nocheatplus",
        "grimac",
        "aac",
        "intave",
        "horizon",
        "vulcan",
        "Vulcan",
        "spartan",
        "kauri",
        "anticheatreloaded",
        "matrix",
        "themis",
        "negativity"
    )

    @Volatile
    var serverInfo: ServerData? = null
        private set
    @Volatile
    var serverAddress: ServerAddress? = null
        private set
    var serverId: String? = null
        private set
    var serverType: ServerType? = null
        private set
    val payloadChannels: NavigableSet<Identifier> = ConcurrentSkipListSet()

    val transactions: MutableList<Int> = CopyOnWriteArrayList()
    @Volatile
    var isCapturingTransactions = false

    @Volatile
    var serverContext: ServerContextSnapshot = ServerContextSnapshot()
    @Volatile
    var opSecContextBridge: (() -> OpSecStatusFeed)? = null
    @Volatile
    var onServerContextUpdated: ((ServerContextSnapshot) -> Unit)? = null

    val activeEndpointKey: String
        get() = contextTracker.activeEndpointKey.ifEmpty { serverContext.endpointKey }

    val previousEndpointKey: String?
        get() = contextTracker.previousEndpointKey

    private const val MAX_PING_HISTORY = 32
    private const val INITIAL_PING_LIMIT = 8
    private const val MAX_CHAT_HINTS = 8
    private const val MAX_CHAT_HINT_LENGTH = 160
    private const val MAX_SETBACK_HINTS = 8
    private const val PING_NOTIFY_INTERVAL = 64
    private const val MIN_HARDENED_AC_CONFIDENCE = 50

    private val signalLock = Any()
    private val contextTracker = ServerContextTracker(signalLock)
    private val pingHistoryDeque = ArrayDeque<PingSample>(MAX_PING_HISTORY)
    private val initialPingsBuffer = mutableListOf<PingSample>()
    private val commandRootsSet = LinkedHashSet<String>()
    private val chatHintsDeque = ArrayDeque<String>(MAX_CHAT_HINTS)
    private val setbackHintsDeque = ArrayDeque<SetbackHint>(MAX_SETBACK_HINTS)
    private var totalPingsReceived = 0
    private var notifiedInitialTransactions = false
    private var noPingGraceNotified = false

    @Volatile
    private var isConnectedSession = false
    @Volatile
    private var pendingCommandRootCapture = false
    @Volatile
    private var cachedServerBrand: String? = null
    @Volatile
    private var cachedIsSingleplayer = false
    @Volatile
    private var cachedCurrentServerIp: String? = null

    @Volatile
    var loginTimestampMs: Long = 0L
        private set

    val pingHistory: List<PingSample>
        get() = synchronized(signalLock) { pingHistoryDeque.toList() }

    val commandRoots: Set<String>
        get() = synchronized(signalLock) { commandRootsSet.toSet() }

    val chatHints: List<String>
        get() = synchronized(signalLock) { chatHintsDeque.toList() }

    val setbackHints: List<SetbackHint>
        get() = synchronized(signalLock) { setbackHintsDeque.toList() }

    val onSignalsUpdated: CopyOnWriteArrayList<() -> Unit> = CopyOnWriteArrayList()

    private const val AVERAGE_OF = 15
    private val intervals = ArrayDeque<Double>(AVERAGE_OF + 1)
    private val chronometer = Chronometer()
    @Volatile
    private var wasDisconnected = true

    var tps = Double.NaN
        private set
    var serverVersion: String? = null
        private set
    var hostingInformation: IpInfoApi.IpData? = null
        private set

    @Volatile
    var plugins: Set<String>? = null
        private set

    val formattedPluginList: List<Component>?
        get() = plugins?.map { pluginName ->
            pluginName.asPlainText(
                if (knownAntiCheats.contains(pluginName)) {
                    ChatFormatting.GREEN
                } else {
                    ChatFormatting.RED
                }
            )
        }

    @Suppress("unused")
    private val handleServerConnect = handler<ServerConnectEvent> { event ->
        synchronized(signalLock) {
            this.serverInfo = event.serverInfo
            this.serverAddress = event.address
            this.payloadChannels.clear()
            this.cachedServerBrand = null
            this.cachedIsSingleplayer = false
            contextTracker.onServerConnectLocked(event.address)
        }
        refreshServerContext()
    }

    /**
     * Reconnects to the last server. This is safe to call from every thread since it records a render call and
     * therefore runs in the Minecraft thread
     */
    fun reconnect() {
        val serverInfo = serverInfo ?: return
        val serverAddress = ServerAddress.parseString(serverInfo.ip)

        mc.execute {
            ConnectScreen.startConnecting(
                JoinMultiplayerScreen(TitleScreen()),
                mc,
                serverAddress,
                serverInfo,
                false,
                null
            )
        }
    }

    /**
     * Requests completions for all given commands.
     * This is an exploit for servers that block the `/plugins` command.
     *
     * @see [ServerboundCommandSuggestionPacket]
     * @see [ModulePlugins]
     */
    suspend fun captureCommandSuggestions(timeout: Duration): Boolean {
        this.plugins = null
        val completionId = Random.nextInt(0, 32767)
        network.send(ServerboundCommandSuggestionPacket(completionId, "/"))
        val packet = waitMatchesWithTimeout<PacketEvent>(timeout, priority = FIRST_PRIORITY) {
            it.packet is ClientboundCommandSuggestionsPacket && it.packet.id == completionId
        }?.packet ?: return false

        packet as ClientboundCommandSuggestionsPacket

        this.plugins = packet.toSuggestions().list.mapNotNullTo(objectRBTreeSetOf()) { cmd ->
            val command = cmd.text.split(':')
            if (command.size > 1) {
                command[0].replace("/", "")
            } else {
                null
            }
        }
        synchronized(signalLock) {
            contextTracker.bumpGenerationLocked()
        }
        notifySignalsUpdated()
        return !this.plugins.isNullOrEmpty()
    }

    suspend fun requestHostingInformation() {
        val hostAddress: String = this.serverAddress?.host ?: return
        val ipAddress: InetAddress = try {
            InetAddress.getByName(hostAddress)
        } catch (e: Exception) {
            logger.error("Failed to resolve host address: $hostAddress", e)
            return
        }

        hostingInformation = runCatching {
            IpInfoApi.someoneElse(ipAddress.hostAddress)
        }.getOrNull()
    }

    @Suppress("unused")
    private val packetObserver = handler<PacketEvent> { event ->
        when (val packet = event.packet) {
            is ClientboundSetTimePacket -> {
                if (wasDisconnected && intervals.isEmpty()) {
                    wasDisconnected = false
                    chronometer.reset()
                    return@handler
                }

                val currentTime = System.currentTimeMillis()
                val elapsed = chronometer.elapsedUntil(currentTime).toDouble()
                chronometer.reset(currentTime)

                intervals.addLast(elapsed)
                while (intervals.size > AVERAGE_OF) {
                    intervals.removeFirst()
                }

                val averageInterval = intervals.average()
                mc.execute {
                    tps = if (averageInterval > 0 && !averageInterval.isNaN()) {
                        (20.0 / (averageInterval / 1000.0)).coerceIn(0.0, 20.0)
                    } else {
                        Double.NaN
                    }
                }
            }

            is ClientboundSelectKnownPacks -> {
                val packs = packet.knownPacks()
                for (knownPack in packs) {
                    if (knownPack.isVanilla && knownPack.id() == "core") {
                        this.serverVersion = knownPack.version()
                        break
                    }
                }
                contextTracker.onSelectKnownPacks(packs)
                refreshServerContext()
            }

            is ClientboundStartConfigurationPacket -> {
                this.payloadChannels.clear()
                this.cachedServerBrand = null
                contextTracker.onStartConfiguration()
            }

            is ClientboundHelloPacket -> {
                if (packet.serverId.isNotEmpty()) {
                    this.serverId = packet.serverId
                }
                this.serverType = if (packet.shouldAuthenticate()) {
                    ServerType.PREMIUM
                } else {
                    ServerType.CRACKED
                }
            }

            is ClientboundCustomPayloadPacket -> {
                val payload = packet.payload
                val addedChannel = payloadChannels.add(payload.type().id)
                val brand = (payload as? BrandPayload)?.brand()
                if (brand != null) {
                    cachedServerBrand = brand
                }
                val decodedChanged = contextTracker.onCustomPayload(payload)
                if (addedChannel || decodedChanged) {
                    if (!decodedChanged) {
                        synchronized(signalLock) { contextTracker.bumpGenerationLocked() }
                    }
                    notifySignalsUpdated()
                }
            }

            is ClientboundPingPacket -> handlePingPacket(packet)

            is ClientboundLoginPacket -> {
                val singleplayerNow = runCatching { mc.hasSingleplayerServer() || mc.isLocalServer }.getOrDefault(false)
                this.plugins = null
                this.payloadChannels.clear()
                this.cachedCurrentServerIp = null
                synchronized(signalLock) {
                    this.cachedIsSingleplayer = cachedIsSingleplayer || singleplayerNow
                    cachedServerBrand = contextTracker.configServerBrand
                    transactions.clear()
                    pingHistoryDeque.clear()
                    initialPingsBuffer.clear()
                    commandRootsSet.clear()
                    chatHintsDeque.clear()
                    setbackHintsDeque.clear()
                    totalPingsReceived = 0
                    notifiedInitialTransactions = false
                    noPingGraceNotified = false
                    isCapturingTransactions = true
                    loginTimestampMs = System.currentTimeMillis()
                    contextTracker.onLoginLocked(packet)
                }
                this.pendingCommandRootCapture = true
                this.isConnectedSession = true
                notifySignalsUpdated()
            }

            is ClientboundCommandsPacket -> {
                this.pendingCommandRootCapture = true
            }

            is ClientboundSystemChatPacket -> {
                if (!packet.overlay()) {
                    val matched = AntiCheatScorer.extractMatchingChatHint(packet.content().string)
                        ?.take(MAX_CHAT_HINT_LENGTH)
                    if (matched != null) {
                        synchronized(signalLock) {
                            if (chatHintsDeque.size >= MAX_CHAT_HINTS) {
                                chatHintsDeque.removeFirst()
                            }
                            chatHintsDeque.addLast(matched)
                            contextTracker.bumpGenerationLocked()
                        }
                        notifySignalsUpdated()
                    }
                }
            }
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (!isConnectedSession) return@handler
        val conn = mc.connection ?: return@handler

        val nextBrand = conn.serverBrand()
        val singleplayer = mc.hasSingleplayerServer() || mc.isLocalServer
        val nextServerIp = mc.currentServer?.ip
        val metadataChanged = nextBrand != cachedServerBrand ||
            singleplayer != cachedIsSingleplayer ||
            nextServerIp != cachedCurrentServerIp
        if (metadataChanged) {
            synchronized(signalLock) {
                cachedServerBrand = nextBrand
                cachedIsSingleplayer = singleplayer
                cachedCurrentServerIp = nextServerIp
                contextTracker.bumpGenerationLocked()
            }
        }

        if (pendingCommandRootCapture) {
            pendingCommandRootCapture = false
            val rootNode = conn.commands.root
            val liveRoots = rootNode.children.mapTo(LinkedHashSet()) { it.name }
            val namespacesChanged = contextTracker.captureCommandNamespaces(rootNode)
            val rootsChanged = synchronized(signalLock) {
                if (liveRoots != commandRootsSet) {
                    commandRootsSet.clear()
                    commandRootsSet.addAll(liveRoots)
                    contextTracker.bumpGenerationLocked()
                    true
                } else {
                    false
                }
            }
            if (rootsChanged || namespacesChanged || metadataChanged) {
                notifySignalsUpdated()
            }
        } else if (metadataChanged) {
            notifySignalsUpdated()
        }

        val now = System.currentTimeMillis()
        if (contextTracker.consumeProbeWindowExpired(singleplayer, loginTimestampMs, now)) {
            refreshServerContext()
        }

        val graceExpired = synchronized(signalLock) {
            val elapsed = if (loginTimestampMs > 0L) now - loginTimestampMs else 0L
            if (!singleplayer &&
                !noPingGraceNotified &&
                loginTimestampMs > 0L &&
                pingHistoryDeque.isEmpty() &&
                elapsed >= AntiCheatSignals.NO_PING_GRACE_MS
            ) {
                noPingGraceNotified = true
                contextTracker.bumpGenerationLocked()
                true
            } else {
                false
            }
        }
        if (graceExpired) {
            ModuleAntiCheatDetect.completed()
            notifySignalsUpdated()
        }
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        synchronized(signalLock) {
            this.isConnectedSession = false
            this.cachedIsSingleplayer = false
            // Do NOT clear serverInfo because we need to keep the server address for reconnecting
            this.serverAddress = null
            clearSessionSignalsLocked()
            contextTracker.onDisconnectLocked()
        }
        notifySignalsUpdated()
    }

    /**
     * Marks an in-memory integrated singleplayer connection immediately (e.g. during
     * Configuration phase before `ClientboundLoginPacket`), keeping singleplayer exempt
     * from multiplayer OpSec/Hardened-AC restrictions.
     */
    fun markMemoryConnection() {
        if (cachedIsSingleplayer && serverContext.isSingleplayer) return
        synchronized(signalLock) {
            this.cachedIsSingleplayer = true
            this.isConnectedSession = true
            contextTracker.bumpGenerationLocked()
        }
        refreshServerContext()
    }

    /**
     * Reports the passively inferred server enchantment RNG mode (e.g. `PAPER_SHARED_RNG`
     * vs `VANILLA_48BIT_SYNC`) into the unified [serverContext].
     */
    fun reportEnchantMode(modeName: String) {
        if (contextTracker.reportEnchantMode(modeName)) {
            notifySignalsUpdated()
        }
    }

    /**
     * Records the destination host and port of an incoming transfer target so cache
     * isolation, cookie guards, and [serverContext] track the target endpoint.
     */
    fun recordTransferTarget(host: String, port: Int) {
        if (contextTracker.recordTransferTarget(host, port)) {
            refreshServerContext()
        }
    }

    /**
     * Atomically resets all per-server session signals on a main-thread `ClientboundTransferPacket`,
     * advances [ServerContextSnapshot.sessionTransferEpoch], updates [activeEndpointKey] to the
     * normalized transfer target, clears [previousEndpointKey], and resets per-session [OpSecCounters].
     */
    fun recordTransferReset(targetHost: String, targetPort: Int) {
        val trimmedHost = targetHost.trim()
        synchronized(signalLock) {
            clearSessionSignalsLocked()
            this.serverInfo = null
            this.serverAddress = trimmedHost.takeIf { it.isNotEmpty() }?.let { ServerAddress(it, targetPort) }
            this.isConnectedSession = true
            this.cachedIsSingleplayer = false
            contextTracker.onTransferResetLocked(targetHost, targetPort)
        }
        runCatching { OpSecCounters.resetSession() }
        refreshServerContext()
    }

    /**
     * Recomputes the immutable [serverContext] snapshot from all passively collected signals
     * and publishes it monotonically (never allowing a stale concurrent snapshot to overwrite
     * a newer generation).
     */
    fun refreshServerContext() {
        val generated = contextTracker.buildSnapshot(
            inputsProvider = ::snapshotObserverInputsLocked,
            bridge = opSecContextBridge,
            antiCheatScorer = ::scoreActiveAntiCheat
        )
        contextTracker.publishSnapshot(
            generated = generated,
            getCurrent = { serverContext },
            setCurrent = { serverContext = it },
            callback = onServerContextUpdated
        )
    }

    /**
     * Records a confirmed anti-cheat setback hint for multi-signal correlation.
     */
    fun recordSetbackHint(hint: SetbackHint) {
        synchronized(signalLock) {
            if (setbackHintsDeque.size >= MAX_SETBACK_HINTS) {
                setbackHintsDeque.removeFirst()
            }
            setbackHintsDeque.addLast(hint)
            contextTracker.bumpGenerationLocked()
        }
        notifySignalsUpdated()
    }

    /**
     * Builds an immutable snapshot of all passively observed server anti-cheat signals.
     * Side-effect free and safe to invoke from render, Netty, or Ktor HTTP threads.
     */
    fun collectAntiCheatSignals(
        addressOverride: String? = null,
        manualOverride: AntiCheatProfile? = null
    ): AntiCheatSignals {
        val nowMs = System.currentTimeMillis()
        val onRenderThread = runCatching { mc.isSameThread }.getOrDefault(false)
        val hasLiveConnection = !onRenderThread || runCatching { mc.connection != null }.getOrDefault(false)
        val snapshot = synchronized(signalLock) {
            RawAntiCheatSnapshot(
                loginTs = loginTimestampMs,
                pings = pingHistoryDeque.toList(),
                initialPings = initialPingsBuffer.toList(),
                storedRoots = commandRootsSet.toSet(),
                decodedChannels = contextTracker.decodedChannelsLocked(),
                chats = chatHintsDeque.toList(),
                setbacks = setbackHintsDeque.toList()
            )
        }

        val overrideAddress = addressOverride?.takeIf { it.isNotBlank() }
        if (!isConnectedSession || snapshot.loginTs == 0L || !hasLiveConnection) {
            return AntiCheatSignals(serverAddress = overrideAddress, manualOverride = manualOverride, nowMs = nowMs)
        }

        val singleplayer = if (onRenderThread) {
            runCatching { mc.hasSingleplayerServer() || mc.isLocalServer }.getOrDefault(cachedIsSingleplayer)
        } else {
            cachedIsSingleplayer
        }
        val brand = if (onRenderThread) {
            runCatching { mc.connection?.serverBrand() }.getOrNull() ?: cachedServerBrand
        } else {
            cachedServerBrand
        }
        val liveIp = if (onRenderThread) runCatching { mc.currentServer?.ip }.getOrNull() else null
        val roots = if (snapshot.storedRoots.isEmpty() && onRenderThread) {
            runCatching {
                mc.connection?.commands?.root?.children?.mapTo(LinkedHashSet()) { it.name }.orEmpty()
            }.getOrDefault(emptySet())
        } else {
            snapshot.storedRoots
        }
        val mergedChannels = payloadChannels.mapTo(LinkedHashSet()) { it.toString() }.apply {
            addAll(snapshot.decodedChannels)
        }

        return AntiCheatSignals(
            serverAddress = overrideAddress ?: liveIp ?: cachedCurrentServerIp ?: serverAddress?.host ?: serverInfo?.ip,
            serverBrand = brand,
            isSingleplayer = singleplayer,
            payloadChannels = mergedChannels,
            pingHistory = snapshot.pings,
            initialPings = snapshot.initialPings,
            commandRoots = roots,
            plugins = plugins?.toSet().orEmpty(),
            setbackHints = snapshot.setbacks,
            chatHints = snapshot.chats,
            connectedDurationMs = (nowMs - snapshot.loginTs).coerceAtLeast(0L),
            manualOverride = manualOverride,
            nowMs = nowMs
        )
    }

    /**
     * Runs the deterministic multi-signal [AntiCheatScorer] over the live server snapshot.
     */
    fun analyzeAntiCheat(
        addressOverride: String? = null,
        manualOverride: AntiCheatProfile? = null
    ): AntiCheatReport {
        val signals = collectAntiCheatSignals(addressOverride = addressOverride, manualOverride = manualOverride)
        return AntiCheatScorer.score(signals, serverContext.takeIf { isConnectedSession })
    }

    /**
     * Legacy string summary delegating to the multi-signal [AntiCheatScorer].
     */
    fun guessAntiCheat(address: String?): String? {
        val report = analyzeAntiCheat(addressOverride = address)
        return if (report.detectedProfile == AntiCheatProfile.UNKNOWN && report.evidence.isEmpty()) {
            null
        } else {
            report.detectedProfile.displayName
        }
    }

    private fun clearSessionSignalsLocked() {
        this.pendingCommandRootCapture = false
        this.cachedServerBrand = null
        this.cachedCurrentServerIp = null
        this.wasDisconnected = true
        this.intervals.clear()
        this.tps = Double.NaN
        this.serverVersion = null
        this.plugins = null
        this.hostingInformation = null
        this.serverId = null
        this.serverType = null
        this.payloadChannels.clear()
        this.transactions.clear()
        this.pingHistoryDeque.clear()
        this.initialPingsBuffer.clear()
        this.commandRootsSet.clear()
        this.chatHintsDeque.clear()
        this.setbackHintsDeque.clear()
        this.totalPingsReceived = 0
        this.notifiedInitialTransactions = false
        this.noPingGraceNotified = false
        this.isCapturingTransactions = false
        this.loginTimestampMs = 0L
    }

    private fun snapshotObserverInputsLocked(): ObserverInputs = ObserverInputs(
        connected = isConnectedSession,
        loginTs = loginTimestampMs,
        cachedSingleplayer = cachedIsSingleplayer,
        cachedBrand = cachedServerBrand,
        cachedServerIp = cachedCurrentServerIp,
        serverAddress = serverAddress,
        serverInfoIp = serverInfo?.ip,
        serverVersion = serverVersion
    )

    private fun scoreActiveAntiCheat(prelim: ServerContextSnapshot): String? {
        val signals = collectAntiCheatSignals()
        val report = AntiCheatScorer.score(signals, prelim)
        return report.detectedProfile
            .takeIf { it.isRealAntiCheat && report.confidence >= MIN_HARDENED_AC_CONFIDENCE }
            ?.displayName
    }

    private fun handlePingPacket(packet: ClientboundPingPacket) {
        val sample = PingSample(id = packet.id, timestampMs = System.currentTimeMillis())
        var triggerModuleCompleted = false
        var shouldNotify = false
        var shouldRefreshContext = false

        synchronized(signalLock) {
            isCapturingTransactions = true
            val prevId = pingHistoryDeque.lastOrNull()?.id
            if (pingHistoryDeque.size >= MAX_PING_HISTORY) {
                pingHistoryDeque.removeFirst()
            }
            pingHistoryDeque.addLast(sample)
            if (initialPingsBuffer.size < INITIAL_PING_LIMIT) {
                initialPingsBuffer.add(sample)
            }
            if (transactions.size >= MAX_PING_HISTORY) {
                transactions.removeAt(0)
            }
            transactions.add(packet.id)
            totalPingsReceived++

            if (transactions.size >= 5 && !notifiedInitialTransactions) {
                notifiedInitialTransactions = true
                triggerModuleCompleted = true
            }

            val wrapped = prevId != null && (sample.id.toLong() - prevId.toLong()) >= 32767L
            shouldNotify = triggerModuleCompleted ||
                wrapped ||
                totalPingsReceived == 10 ||
                totalPingsReceived == 20 ||
                totalPingsReceived == MAX_PING_HISTORY ||
                totalPingsReceived % PING_NOTIFY_INTERVAL == 0
            shouldRefreshContext = contextTracker.recordPingLocked(sample, totalPingsReceived)
        }

        if (triggerModuleCompleted) {
            mc.execute { ModuleAntiCheatDetect.completed() }
        }
        when {
            shouldNotify -> notifySignalsUpdated()
            shouldRefreshContext -> refreshServerContext()
        }
    }

    private fun notifySignalsUpdated() {
        refreshServerContext()
        for (listener in onSignalsUpdated) {
            runCatching { listener() }
        }
    }

    enum class ServerType(override val tag: String) : Tagged {

        /**
         * Allows only premium players to join.
         */
        PREMIUM("Premium"),

        /**
         * Allows premium and cracked players to join.
         */
        CRACKED("Cracked");

    }

}

@Suppress("TooManyFunctions")
private class ServerContextTracker(private val lock: Any) {

    private val streamPingHistory = ArrayDeque<PingSample>(MAX_STREAM_PING_HISTORY)
    private val knownPacksOffered = mutableListOf<String>()
    private val decodedServerChannels = LinkedHashSet<String>()
    private val commandNamespaces = LinkedHashSet<String>()
    private val callbackDepth = ThreadLocal.withInitial { 0 }
    private val publishLock = Any()

    private var stateGeneration = 0L
    private var lastPublishedGeneration = -1L
    private var transferEpoch = 0L
    private var loginOnlineMode: Boolean? = null
    private var loginEnforcesSecureChat = false
    private var loginReducedDebugInfo = false
    private var loginChunkRadius = 0
    private var loginSimulationDistance = 0
    private var reportedEnchantMode: String? = null
    private var pendingTransferEndpointKey: String? = null
    private var probeWindowExpiredNotified = false

    @Volatile
    var activeEndpointKey: String = ""
        private set
    @Volatile
    var previousEndpointKey: String? = null
        private set
    @Volatile
    var configServerBrand: String? = null
        private set

    fun bumpGenerationLocked() {
        stateGeneration++
    }

    fun onServerConnectLocked(address: ServerAddress) {
        val normalized = PassiveFingerprintAnalyzer.normalizeEndpointKey(formatHostPort(address.host, address.port))
        activeEndpointKey = normalized
        previousEndpointKey = null
        pendingTransferEndpointKey = null
        clearContextFieldsLocked()
        stateGeneration++
    }

    fun onSelectKnownPacks(packs: List<KnownPack>) {
        val formatted = packs.map { "${it.namespace()}:${it.id()}@${it.version()}" }
        synchronized(lock) {
            knownPacksOffered.clear()
            knownPacksOffered.addAll(formatted)
            stateGeneration++
        }
    }

    fun onStartConfiguration() {
        synchronized(lock) {
            knownPacksOffered.clear()
            decodedServerChannels.clear()
            reportedEnchantMode = null
            configServerBrand = null
            stateGeneration++
        }
    }

    fun onCustomPayload(payload: CustomPacketPayload): Boolean = synchronized(lock) {
        val changed = when (payload) {
            is BrandPayload -> {
                val brand = payload.brand()
                (configServerBrand != brand).also { configServerBrand = brand }
            }
            is RegistrationPayload -> {
                val ids = payload.channels().map { it.toString() }
                if (payload.type() == RegistrationPayload.UNREGISTER) {
                    decodedServerChannels.removeAll(ids.toSet())
                } else {
                    decodedServerChannels.addAll(ids)
                }
            }
            is CommonRegisterPayload -> decodedServerChannels.addAll(payload.channels().map { it.toString() })
            is CommonVersionPayload -> decodedServerChannels.add(payload.type().id.toString())
            else -> {
                val idStr = payload.type().id.toString()
                idStr !in wrapperChannelIds && decodedServerChannels.add(idStr)
            }
        }
        if (changed) stateGeneration++
        changed
    }

    fun onLoginLocked(packet: ClientboundLoginPacket) {
        streamPingHistory.clear()
        commandNamespaces.clear()
        probeWindowExpiredNotified = false
        transferEpoch++
        reportedEnchantMode = null
        loginEnforcesSecureChat = packet.enforcesSecureChat()
        loginOnlineMode = packet.onlineMode()
        loginReducedDebugInfo = packet.reducedDebugInfo()
        loginChunkRadius = packet.chunkRadius()
        loginSimulationDistance = packet.simulationDistance()
        stateGeneration++
    }

    fun onDisconnectLocked() {
        streamPingHistory.clear()
        clearContextFieldsLocked()
        previousEndpointKey = null
        val pendingTransfer = pendingTransferEndpointKey
        if (pendingTransfer != null) {
            activeEndpointKey = pendingTransfer
            pendingTransferEndpointKey = null
        } else {
            activeEndpointKey = ""
        }
        stateGeneration++
    }

    fun onTransferResetLocked(targetHost: String, targetPort: Int) {
        val normalized = PassiveFingerprintAnalyzer.normalizeEndpointKey(formatHostPort(targetHost, targetPort))
        streamPingHistory.clear()
        clearContextFieldsLocked()
        transferEpoch++
        activeEndpointKey = normalized
        pendingTransferEndpointKey = normalized.takeIf { it.isNotEmpty() }
        previousEndpointKey = null
        stateGeneration++
    }

    fun recordPingLocked(sample: PingSample, totalPings: Int): Boolean {
        if (streamPingHistory.size >= MAX_STREAM_PING_HISTORY) {
            streamPingHistory.removeFirst()
        }
        streamPingHistory.addLast(sample)
        stateGeneration++
        return totalPings in earlyContextPingMarks || (totalPings <= 40 && totalPings % 5 == 0)
    }

    fun decodedChannelsLocked(): Set<String> = decodedServerChannels.toSet()

    fun reportEnchantMode(modeName: String): Boolean {
        val normalized = modeName.trim().ifEmpty { null }
        return synchronized(lock) {
            val diff = reportedEnchantMode != normalized
            reportedEnchantMode = normalized
            if (diff) stateGeneration++
            diff
        }
    }

    fun recordTransferTarget(host: String, port: Int): Boolean {
        val normalized = PassiveFingerprintAnalyzer.normalizeEndpointKey(formatHostPort(host, port))
        if (normalized.isEmpty()) return false
        synchronized(lock) {
            if (activeEndpointKey.isNotEmpty() && activeEndpointKey != normalized) {
                previousEndpointKey = activeEndpointKey
            }
            activeEndpointKey = normalized
            pendingTransferEndpointKey = normalized
            stateGeneration++
        }
        return true
    }

    fun consumeProbeWindowExpired(singleplayer: Boolean, loginTs: Long, nowMs: Long): Boolean = synchronized(lock) {
        val elapsed = if (loginTs > 0L) nowMs - loginTs else 0L
        val expired = !singleplayer &&
            !probeWindowExpiredNotified &&
            loginTs > 0L &&
            elapsed >= PassiveFingerprintAnalyzer.JOIN_PROBE_WINDOW_MS
        if (expired) {
            probeWindowExpiredNotified = true
            stateGeneration++
        }
        expired
    }

    fun captureCommandNamespaces(root: CommandNode<*>): Boolean {
        val namespaces = LinkedHashSet<String>()
        val visited = Collections.newSetFromMap(IdentityHashMap<CommandNode<*>, Boolean>())
        val queue = ArrayDeque<CommandNode<*>>()

        for (child in root.children) {
            child.name.takeIf { ':' in it }?.substringBefore(':')?.trim()?.lowercase(Locale.ROOT)
                ?.takeIf { it.isNotEmpty() }
                ?.let { namespaces.add(it) }
            if (visited.add(child)) queue.addLast(child)
        }

        while (queue.isNotEmpty() && visited.size < MAX_COMMAND_TREE_NODES) {
            val node = queue.removeFirst()
            extractSuggestionNamespace(node)?.let { namespaces.add(it) }
            for (next in node.children) {
                if (visited.size < MAX_COMMAND_TREE_NODES && visited.add(next)) {
                    queue.addLast(next)
                }
            }
        }

        return synchronized(lock) {
            if (namespaces != commandNamespaces) {
                commandNamespaces.clear()
                commandNamespaces.addAll(namespaces)
                stateGeneration++
                true
            } else {
                false
            }
        }
    }

    fun buildSnapshot(
        inputsProvider: () -> ObserverInputs,
        bridge: (() -> OpSecStatusFeed)?,
        antiCheatScorer: (ServerContextSnapshot) -> String?
    ): GeneratedContextSnapshot {
        val nowMs = System.currentTimeMillis()
        val state = readLockedState(inputsProvider)
        val inputs = state.inputs
        val pingAnalysis = PassiveFingerprintAnalyzer.analyzePingStreams(state.streamPings, inputs.loginTs, nowMs)
        val (software, spoofSuspected) = PassiveFingerprintAnalyzer.inferServerSoftware(
            rawBrand = state.rawBrand,
            commandNamespaces = state.commandNamespaces,
            decodedChannels = state.decodedChannels,
            knownPacks = state.knownPacks,
            enforcesSecureChat = state.enforcesSecureChat.takeIf { inputs.connected },
            enchantMode = state.enchantMode,
            isSingleplayer = state.singleplayer
        )
        val detectedAcName = if (inputs.connected) {
            antiCheatScorer(buildPrelimSnapshot(state, software, spoofSuspected, pingAnalysis))
        } else {
            null
        }
        val feed = runCatching { bridge?.invoke() }.getOrNull() ?: OpSecStatusFeed()
        val elapsedMs = if (inputs.connected && inputs.loginTs > 0L) (nowMs - inputs.loginTs).coerceAtLeast(0L) else -1L
        val posture = PassiveFingerprintAnalyzer.resolvePosture(
            software = software,
            pingAnalysis = pingAnalysis,
            detectedAcName = detectedAcName,
            isSingleplayer = state.singleplayer,
            isTrustedFabricServer = feed.isTrustedFabricServer,
            elapsedSinceLoginMs = elapsedMs,
            lockOnHardenedAc = feed.lockOnHardenedAc
        )
        val protocolSnapshot = runCatching {
            ModuleProtocolAutoAdapter.activeProtocolSnapshot()
        }.getOrDefault(ProtocolSessionSnapshot())
        val proxySnapshot = runCatching {
            ProxyManager.sessionSnapshot()
        }.getOrDefault(ProxySessionSnapshot())
        val effectiveSpoofSuspected = spoofSuspected &&
            !ModuleProtocolAutoAdapter.shouldSuppressLegacyOpSecWarnings(protocolSnapshot)
        val snapshot = assembleSnapshot(
            state = state,
            software = software,
            spoofSuspected = effectiveSpoofSuspected,
            pingAnalysis = pingAnalysis,
            detectedAcName = detectedAcName,
            posture = posture,
            feed = feed,
            protocol = protocolSnapshot,
            proxy = proxySnapshot,
            nowMs = nowMs
        )
        return GeneratedContextSnapshot(generation = state.generation, snapshot = snapshot)
    }

    fun publishSnapshot(
        generated: GeneratedContextSnapshot,
        getCurrent: () -> ServerContextSnapshot,
        setCurrent: (ServerContextSnapshot) -> Unit,
        callback: ((ServerContextSnapshot) -> Unit)?
    ) {
        val shouldNotify: Boolean
        synchronized(publishLock) {
            if (generated.generation < lastPublishedGeneration) return
            lastPublishedGeneration = generated.generation
            val prev = getCurrent()
            setCurrent(generated.snapshot)
            shouldNotify = prev.copy(capturedAtMs = 0L) != generated.snapshot.copy(capturedAtMs = 0L)
        }
        if (!shouldNotify || callback == null) return
        val depth = callbackDepth.get()
        if (depth >= MAX_CONTEXT_CALLBACK_DEPTH) return
        callbackDepth.set(depth + 1)
        try {
            runCatching { callback(generated.snapshot) }
        } finally {
            callbackDepth.set(depth)
        }
    }

    private fun clearContextFieldsLocked() {
        knownPacksOffered.clear()
        decodedServerChannels.clear()
        commandNamespaces.clear()
        reportedEnchantMode = null
        configServerBrand = null
        loginOnlineMode = null
        loginEnforcesSecureChat = false
        loginReducedDebugInfo = false
        loginChunkRadius = 0
        loginSimulationDistance = 0
        probeWindowExpiredNotified = false
    }

    private fun readLockedState(inputsProvider: () -> ObserverInputs): LockedContextState {
        val onRenderThread = runCatching { mc.isSameThread }.getOrDefault(false)
        val liveBrand = if (onRenderThread) runCatching { mc.connection?.serverBrand() }.getOrNull() else null
        val liveIp = if (onRenderThread) runCatching { mc.currentServer?.ip }.getOrNull() else null
        val mcLocal = runCatching { mc.hasSingleplayerServer() || mc.isLocalServer }.getOrDefault(false)

        return synchronized(lock) {
            val inputs = inputsProvider()
            val singleplayer = inputs.cachedSingleplayer || (inputs.connected && mcLocal)
            val endpoint = when {
                singleplayer -> "singleplayer"
                activeEndpointKey.isNotEmpty() -> activeEndpointKey
                inputs.connected -> {
                    val fallback = inputs.serverAddress?.let { formatHostPort(it.host, it.port) }
                        ?: liveIp ?: inputs.cachedServerIp ?: inputs.serverInfoIp
                    PassiveFingerprintAnalyzer.normalizeEndpointKey(fallback)
                }
                else -> ""
            }
            LockedContextState(
                generation = stateGeneration,
                inputs = inputs,
                transferEpoch = transferEpoch,
                singleplayer = singleplayer,
                endpointKey = endpoint,
                rawBrand = liveBrand ?: inputs.cachedBrand ?: configServerBrand,
                onlineMode = loginOnlineMode,
                enforcesSecureChat = loginEnforcesSecureChat,
                reducedDebugInfo = loginReducedDebugInfo,
                chunkRadius = loginChunkRadius,
                simulationDistance = loginSimulationDistance,
                knownPacks = knownPacksOffered.toList(),
                decodedChannels = decodedServerChannels.toSet(),
                commandNamespaces = commandNamespaces.toSet(),
                streamPings = streamPingHistory.toList(),
                enchantMode = reportedEnchantMode
            )
        }
    }

    @Suppress("LongParameterList")
    private fun assembleSnapshot(
        state: LockedContextState,
        software: ServerSoftware,
        spoofSuspected: Boolean,
        pingAnalysis: PingStreamAnalysis,
        detectedAcName: String?,
        posture: ServerPosture,
        feed: OpSecStatusFeed,
        protocol: ProtocolSessionSnapshot,
        proxy: ProxySessionSnapshot,
        nowMs: Long
    ): ServerContextSnapshot = ServerContextSnapshot(
        endpointKey = state.endpointKey,
        sessionTransferEpoch = state.transferEpoch,
        isSingleplayer = state.singleplayer,
        rawBrand = state.rawBrand,
        inferredSoftware = software,
        brandSpoofSuspected = spoofSuspected,
        serverVersion = state.inputs.serverVersion,
        onlineMode = state.onlineMode,
        enforcesSecureChat = state.enforcesSecureChat,
        reducedDebugInfo = state.reducedDebugInfo,
        chunkRadius = state.chunkRadius,
        simulationDistance = state.simulationDistance,
        knownPacksOffered = state.knownPacks,
        decodedServerChannels = state.decodedChannels,
        commandNamespaces = state.commandNamespaces,
        pingAnalysis = pingAnalysis,
        detectedAntiCheat = detectedAcName,
        enchantMode = state.enchantMode,
        posture = posture,
        hardenedLockActive = feed.hardenedLockActive,
        hardenedLockOverridden = feed.hardenedLockOverridden,
        officialAccount = feed.officialAccount,
        accountProfile = feed.accountProfile,
        blockedProbes = feed.counters,
        protocol = protocol,
        proxy = proxy,
        capturedAtMs = nowMs
    )

    private fun buildPrelimSnapshot(
        state: LockedContextState,
        software: ServerSoftware,
        spoofSuspected: Boolean,
        pingAnalysis: PingStreamAnalysis
    ): ServerContextSnapshot = ServerContextSnapshot(
        endpointKey = state.endpointKey,
        isSingleplayer = state.singleplayer,
        rawBrand = state.rawBrand,
        inferredSoftware = software,
        brandSpoofSuspected = spoofSuspected,
        decodedServerChannels = state.decodedChannels,
        commandNamespaces = state.commandNamespaces,
        pingAnalysis = pingAnalysis,
        enchantMode = state.enchantMode
    )

    private fun extractSuggestionNamespace(node: CommandNode<*>): String? {
        val provider = (node as? ArgumentCommandNode<*, *>)?.customSuggestions ?: return null
        val suggestionId = SuggestionProviders.getName(provider)
        return suggestionId.namespace.lowercase(Locale.ROOT).takeIf { it != "minecraft" }
    }

    private fun formatHostPort(host: String, port: Int): String {
        val trimmed = host.trim()
        val wrapped = if (':' in trimmed && !trimmed.startsWith('[')) "[$trimmed]" else trimmed
        return "$wrapped:$port"
    }

    private data class LockedContextState(
        val generation: Long,
        val inputs: ObserverInputs,
        val transferEpoch: Long,
        val singleplayer: Boolean,
        val endpointKey: String,
        val rawBrand: String?,
        val onlineMode: Boolean?,
        val enforcesSecureChat: Boolean,
        val reducedDebugInfo: Boolean,
        val chunkRadius: Int,
        val simulationDistance: Int,
        val knownPacks: List<String>,
        val decodedChannels: Set<String>,
        val commandNamespaces: Set<String>,
        val streamPings: List<PingSample>,
        val enchantMode: String?
    )

    private companion object {
        const val MAX_STREAM_PING_HISTORY = 96
        const val MAX_COMMAND_TREE_NODES = 2048
        const val MAX_CONTEXT_CALLBACK_DEPTH = 2
        val earlyContextPingMarks = setOf(3, 6, 15)
        val wrapperChannelIds = setOf(
            "minecraft:brand",
            "minecraft:register",
            "minecraft:unregister",
            "c:register"
        )
    }
}

private data class RawAntiCheatSnapshot(
    val loginTs: Long,
    val pings: List<PingSample>,
    val initialPings: List<PingSample>,
    val storedRoots: Set<String>,
    val decodedChannels: Set<String>,
    val chats: List<String>,
    val setbacks: List<SetbackHint>
)

private data class GeneratedContextSnapshot(
    val generation: Long,
    val snapshot: ServerContextSnapshot
)

private data class ObserverInputs(
    val connected: Boolean,
    val loginTs: Long,
    val cachedSingleplayer: Boolean,
    val cachedBrand: String?,
    val cachedServerIp: String?,
    val serverAddress: ServerAddress?,
    val serverInfoIp: String?,
    val serverVersion: String?
)
