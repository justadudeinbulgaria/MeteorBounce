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
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.FIRST_PRIORITY
import net.ccbluex.liquidbounce.utils.text.asPlainText
import net.minecraft.ChatFormatting
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ServerAddress
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.configuration.ClientboundSelectKnownPacks
import net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket
import net.minecraft.network.protocol.game.ClientboundCommandsPacket
import net.minecraft.network.protocol.game.ClientboundLoginPacket
import net.minecraft.network.protocol.game.ClientboundSetTimePacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ServerboundCommandSuggestionPacket
import net.minecraft.network.protocol.login.ClientboundHelloPacket
import net.minecraft.resources.Identifier
import java.net.InetAddress
import java.util.NavigableSet
import java.util.concurrent.ConcurrentSkipListSet
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.time.Duration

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

    private const val MAX_PING_HISTORY = 32
    private const val INITIAL_PING_LIMIT = 8
    private const val MAX_CHAT_HINTS = 8
    private const val MAX_CHAT_HINT_LENGTH = 160
    private const val MAX_SETBACK_HINTS = 8
    private const val PING_NOTIFY_INTERVAL = 64

    private val signalLock = Any()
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

    // defines how many packets are recorded to get the average
    private const val AVERAGE_OF = 15

    // stores last intervals between WorldTimeUpdateS2CPackets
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
        this.serverInfo = event.serverInfo
        this.serverAddress = event.address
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
     * Plugins will add themselves to the command suggestions list with a prefix like `/pluginname:command`.
     * This can be used to get a list of plugins on the server.
     *
     * @see [ServerboundCommandSuggestionPacket]
     * @see [ModulePlugins]
     */
    suspend fun captureCommandSuggestions(timeout: Duration): Boolean {
        this.plugins = null
        val completionId = Random.nextInt(0, 32767)
        network.send(ServerboundCommandSuggestionPacket(completionId, "/"))
        /**
         * Server sends a command suggestions packet with a list of commands.
         * These commands are usually prefixed with the plugin name and a colon.
         */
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
        notifySignalsUpdated()
        return !this.plugins.isNullOrEmpty()
    }

    suspend fun requestHostingInformation() {
        val hostAddress: String = this.serverAddress?.host ?: return
        val ipAddress: InetAddress = try {
            // If it's already an IP address, it will parse it directly
            // If it's a domain name, it will resolve it to an IP address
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
            /**
             * The world time update packet should be sent once every second.
             * This allows us to calculate the TPS (ticks per second) of the server.
             */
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

            /**
             * Server version detection reading the version from the server resource pack which
             * is not being spoofed by anything at the moment. Most realiable way to detect the version
             * of the server even when it spoofs the brand.
             *
             * @author nekosarekawaii
             */
            is ClientboundSelectKnownPacks -> {
                for (knownPack in packet.knownPacks()) {
                    if (knownPack.isVanilla && knownPack.id() == "core") { // Works for 1.20.5+ servers
                        this.serverVersion = knownPack.version()
                        break
                    }
                }
            }

            /**
             * Server sents a hello packet with the server id and public key,
             * as well as if the server is cracked or not.
             */
            is ClientboundHelloPacket -> {
                // The Server ID is not often present and likely reserved for official servers.
                if (packet.serverId.isNotEmpty()) {
                    this.serverId = packet.serverId
                }
                this.serverType = if (packet.shouldAuthenticate()) {
                    ServerType.PREMIUM
                } else {
                    ServerType.CRACKED
                }
            }

            /**
             * Watches for the payload channels that are being used by the server.
             */
            is ClientboundCustomPayloadPacket -> {
                val payload = packet.payload
                if (payloadChannels.add(payload.type().id)) {
                    notifySignalsUpdated()
                }
            }

            is ClientboundPingPacket -> handlePingPacket(packet)

            is ClientboundLoginPacket -> {
                this.plugins = null
                this.payloadChannels.clear()
                this.cachedServerBrand = null
                this.cachedIsSingleplayer = false
                this.cachedCurrentServerIp = null
                synchronized(signalLock) {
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
                }
                this.pendingCommandRootCapture = true
                this.isConnectedSession = true
                notifySignalsUpdated()
            }

            is ClientboundCommandsPacket -> {
                // Schedule passive command-root capture on the next render tick after MC 26.2 PacketProcessor
                // has applied the incoming command tree to mc.connection.commands.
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
        cachedServerBrand = nextBrand
        cachedIsSingleplayer = singleplayer
        cachedCurrentServerIp = nextServerIp

        if (pendingCommandRootCapture) {
            pendingCommandRootCapture = false
            val liveRoots = conn.commands.root.children.mapTo(LinkedHashSet()) { it.name }
            val changed = synchronized(signalLock) {
                if (liveRoots != commandRootsSet) {
                    commandRootsSet.clear()
                    commandRootsSet.addAll(liveRoots)
                    true
                } else {
                    false
                }
            }
            if (changed) {
                notifySignalsUpdated()
            }
        } else if (metadataChanged) {
            notifySignalsUpdated()
        }

        val now = System.currentTimeMillis()
        val graceExpired = synchronized(signalLock) {
            val elapsed = if (loginTimestampMs > 0L) now - loginTimestampMs else 0L
            if (!singleplayer &&
                !noPingGraceNotified &&
                loginTimestampMs > 0L &&
                pingHistoryDeque.isEmpty() &&
                elapsed >= AntiCheatSignals.NO_PING_GRACE_MS
            ) {
                noPingGraceNotified = true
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
        this.isConnectedSession = false
        this.pendingCommandRootCapture = false
        this.cachedServerBrand = null
        this.cachedIsSingleplayer = false
        this.cachedCurrentServerIp = null
        this.wasDisconnected = true
        this.intervals.clear()
        this.tps = Double.NaN
        // Do NOT set to NULL because we need to keep the server address for reconnecting
        // this.serverInfo = null
        this.serverVersion = null
        this.plugins = null
        this.serverAddress = null
        this.hostingInformation = null
        this.serverId = null
        this.serverType = null
        this.payloadChannels.clear()
        synchronized(signalLock) {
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
        notifySignalsUpdated()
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

        val loginTs: Long
        val pings: List<PingSample>
        val initialPings: List<PingSample>
        val storedRoots: Set<String>
        val chats: List<String>
        val setbacks: List<SetbackHint>
        synchronized(signalLock) {
            loginTs = loginTimestampMs
            pings = pingHistoryDeque.toList()
            initialPings = initialPingsBuffer.toList()
            storedRoots = commandRootsSet.toSet()
            chats = chatHintsDeque.toList()
            setbacks = setbackHintsDeque.toList()
        }

        val overrideAddress = addressOverride?.takeIf { it.isNotBlank() }
        if (!isConnectedSession || loginTs == 0L || !hasLiveConnection) {
            return AntiCheatSignals(
                serverAddress = overrideAddress,
                manualOverride = manualOverride,
                nowMs = nowMs
            )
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
        val roots = if (storedRoots.isEmpty() && onRenderThread) {
            runCatching {
                mc.connection?.commands?.root?.children?.mapTo(LinkedHashSet()) { it.name }.orEmpty()
            }.getOrDefault(emptySet())
        } else {
            storedRoots
        }

        return AntiCheatSignals(
            serverAddress = overrideAddress ?: liveIp ?: cachedCurrentServerIp ?: serverAddress?.host ?: serverInfo?.ip,
            serverBrand = brand,
            isSingleplayer = singleplayer,
            payloadChannels = payloadChannels.mapTo(LinkedHashSet()) { it.toString() },
            pingHistory = pings,
            initialPings = initialPings,
            commandRoots = roots,
            plugins = plugins?.toSet().orEmpty(),
            setbackHints = setbacks,
            chatHints = chats,
            connectedDurationMs = (nowMs - loginTs).coerceAtLeast(0L),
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
    ): AntiCheatReport = AntiCheatScorer.score(
        collectAntiCheatSignals(addressOverride = addressOverride, manualOverride = manualOverride)
    )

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

    private fun handlePingPacket(packet: ClientboundPingPacket) {
        val sample = PingSample(id = packet.id, timestampMs = System.currentTimeMillis())
        var triggerModuleCompleted = false
        var shouldNotify = false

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
        }

        if (triggerModuleCompleted) {
            mc.execute { ModuleAntiCheatDetect.completed() }
        }
        if (shouldNotify) {
            notifySignalsUpdated()
        }
    }

    private fun notifySignalsUpdated() {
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
