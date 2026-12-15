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
package net.ccbluex.liquidbounce.features.misc.proxy

import io.netty.channel.Channel
import io.netty.channel.ChannelHandler
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelPipeline
import io.netty.channel.socket.DatagramChannel
import io.netty.util.AttributeKey
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.config.types.Config
import net.ccbluex.liquidbounce.config.types.ValueType
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PipelineEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProxySessionSnapshot
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerAuth
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game.ActiveServerList
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game.servers
import net.ccbluex.liquidbounce.utils.client.clientLogger
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ServerData
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress
import net.minecraft.network.Connection
import java.net.InetSocketAddress
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

private const val DEFAULT_MINECRAFT_PORT = 25565
private const val DEFAULT_FALLBACK_PROBE_HOST = "mc.hypixel.net"
private const val MAX_PORT = 65535

/**
 * Manages saved HTTP / SOCKS4 / SOCKS5 proxies, Netty pipeline injection, remote DNS
 * policy, server-list ping routing, and Bedrock UDP fail-closed/bypass policy.
 */
@Suppress("TooManyFunctions")
object ProxyManager : Config("proxy") {

    const val PROXY_HANDLER_NAME = "proxy"
    const val BEDROCK_FAIL_CLOSED_MESSAGE =
        "Active TCP proxy cannot tunnel Bedrock (UDP/RakNet). " +
            "Disable the proxy or enable Bedrock direct bypass in Proxy Manager."
    const val AUTO_DETECT_PROXY_BLOCK_MESSAGE =
        "Active proxy cannot safely tunnel ViaFabricPlus Auto Detect probe (would leak real IP/DNS). " +
            "Pick an explicit protocol version or disable the proxy."

    @JvmField
    val SKIP_PROXY_ATTR: AttributeKey<Boolean> = AttributeKey.valueOf("meteorbounce:skip_proxy")

    enum class BedrockProxyPolicy {
        ALLOW_PROXIED,
        FAIL_CLOSED_BEDROCK,
        BYPASS_BEDROCK,
    }

    data class ProbeTarget(
        val host: String,
        val port: Int,
    ) {
        override fun toString(): String = "$host:$port"
    }

    private val logger = clientLogger("ProxyManager")

    private val proxyListLock = Any()

    private val connectBypassDepth = ThreadLocal.withInitial { 0 }

    @Volatile
    private var sessionBypassed: Boolean = false

    @Volatile
    private var sessionBypassReason: String? = null

    /**
     * Decoupled Bedrock target detector wired by startup integration (e.g. ViaFabricPlus bridge).
     */
    @Volatile
    var bedrockTargetDetector: (ServerData?) -> Boolean = { false }

    /**
     * Decoupled ViaFabricPlus Auto Detect detector wired by startup integration.
     */
    @Volatile
    var autoDetectTargetDetector: (ServerData?) -> Boolean = { false }

    /**
     * Optional observer callback invoked whenever active proxy selection, validation metadata,
     * or Bedrock bypass state changes.
     */
    @Volatile
    var onProxyChanged: (() -> Unit)? = null

    var proxy by value("selectedProxy", Proxy.NONE, valueType = ValueType.PROXY).onChanged {
        sessionBypassed = false
        sessionBypassReason = null
        persistConfig()
        onProxyChanged?.invoke()
    }

    internal val proxies by list(name, mutableListOf<Proxy>(), valueType = ValueType.PROXY)

    var proxyServerListPings by boolean("proxyServerListPings", true).onChanged {
        persistConfig()
    }

    var allowDirectBedrockBypass by boolean("allowDirectBedrockBypass", false).onChanged {
        persistConfig()
    }

    var lookupIpInfo by boolean("lookupIpInfo", false).onChanged {
        persistConfig()
    }

    var probeTarget by text("probeTarget", "").onChanged {
        persistConfig()
    }

    /**
     * Active configured proxy for the current session, or `null` when direct connection is active.
     */
    val currentProxy: Proxy?
        get() = proxy.takeIf { it.isConfigured }

    internal val clientConnections = CopyOnWriteArrayList<Connection>()

    init {
        Listener
        if (isMinecraftAvailable()) {
            ensureRegistered()
        }
    }

    /**
     * Ensures [ProxyManager] is registered as a root config in [ConfigSystem] and its event
     * listener is active. Safe to invoke multiple times and safe in headless test environments.
     */
    fun ensureRegistered() {
        Listener
        if (!isMinecraftAvailable()) {
            return
        }
        if (this !in ConfigSystem.configs) {
            ConfigSystem.root(this)
        }
    }

    internal fun persistConfig() {
        if (!isMinecraftAvailable()) {
            return
        }
        synchronized(proxyListLock) {
            if (this in ConfigSystem.configs) {
                ConfigSystem.store(this)
            }
        }
    }

    /**
     * Thread-safe snapshot of saved proxies for REST/UI readers.
     */
    fun proxiesSnapshot(): List<Proxy> = synchronized(proxyListLock) {
        proxies.toList()
    }

    /**
     * Finds the index of the currently active proxy in [proxies] by stable identity
     * (`uid` / endpoint), resilient to metadata mutations (`favorite`, `lastPingMs`, `ipInfo`).
     */
    fun findActiveProxyIndex(): Int = synchronized(proxyListLock) {
        val active = currentProxy ?: return -1
        proxies.indexOfFirst { it.sameIdentityAs(active) }
    }

    fun getProxyAt(index: Int): Proxy? = synchronized(proxyListLock) {
        proxies.getOrNull(index)
    }

    fun selectProxyByIndex(index: Int): Boolean {
        val selected = synchronized(proxyListLock) {
            val item = proxies.getOrNull(index) ?: return false
            item.ensureUid()
            item
        }
        this.proxy = selected
        return true
    }

    fun removeProxyAt(index: Int): Boolean {
        var shouldClearActive = false
        synchronized(proxyListLock) {
            if (index !in proxies.indices) {
                return false
            }
            val removed = proxies.removeAt(index)
            val active = currentProxy
            if (active != null && removed.sameIdentityAs(active)) {
                shouldClearActive = true
            }
        }
        if (shouldClearActive) {
            this.proxy = Proxy.NONE
        } else {
            persistConfig()
        }
        return true
    }

    fun setProxyFavoriteAt(index: Int, favorite: Boolean): Boolean {
        var matchedActive = false
        synchronized(proxyListLock) {
            val target = proxies.getOrNull(index) ?: return false
            target.favorite = favorite
            val active = currentProxy
            if (active != null && target.sameIdentityAs(active)) {
                active.favorite = favorite
                matchedActive = true
            }
        }
        persistConfig()
        if (matchedActive) {
            onProxyChanged?.invoke()
        }
        return true
    }

    internal fun clearProxiesForTest() {
        synchronized(proxyListLock) {
            proxies.clear()
        }
    }

    internal fun addClientConnection(connection: Connection) {
        clientConnections.add(connection)
    }

    internal fun removeClientConnection(connection: Connection) {
        clientConnections.remove(connection)
    }

    /**
     * Ticks active proxy validation connections and removes closed ones.
     */
    internal fun tickClientConnections() {
        clientConnections.removeIf { conn ->
            if (conn.isConnected) {
                conn.tick()
                false
            } else {
                true
            }
        }
    }

    /**
     * Evaluates Bedrock UDP/RakNet proxy policy for [serverData].
     *
     * When a TCP proxy is active and the target resolves to Bedrock:
     * - Default (`allowDirectBedrockBypass == false`): [BedrockProxyPolicy.FAIL_CLOSED_BEDROCK]
     * - Opt-in (`allowDirectBedrockBypass == true`): [BedrockProxyPolicy.BYPASS_BEDROCK]
     */
    @JvmOverloads
    fun evaluateBedrockPolicy(serverData: ServerData? = null): BedrockProxyPolicy {
        if (currentProxy == null) {
            return BedrockProxyPolicy.ALLOW_PROXIED
        }
        if (!bedrockTargetDetector(serverData)) {
            return BedrockProxyPolicy.ALLOW_PROXIED
        }
        return if (allowDirectBedrockBypass) {
            BedrockProxyPolicy.BYPASS_BEDROCK
        } else {
            BedrockProxyPolicy.FAIL_CLOSED_BEDROCK
        }
    }

    /**
     * True when an active proxy is configured and [serverData] would trigger ViaFabricPlus's
     * `Auto Detect` direct pre-connect socket probe (leaking real IP / local DNS).
     */
    @JvmOverloads
    fun shouldBlockAutoDetectWithProxy(serverData: ServerData? = null): Boolean =
        currentProxy != null && autoDetectTargetDetector(serverData)

    /**
     * True when hostnames should be sent unresolved through the active proxy to avoid local ISP DNS leaks.
     */
    @JvmOverloads
    fun shouldResolveDnsRemotely(serverData: ServerData? = null): Boolean {
        val active = currentProxy ?: return false
        if (!active.effectiveResolveDnsRemotely) {
            return false
        }
        if (isLoopbackTargetHost(serverData?.ip)) {
            return false
        }
        return evaluateBedrockPolicy(serverData) == BedrockProxyPolicy.ALLOW_PROXIED
    }

    /**
     * True when a multiplayer server-list ping for [serverData] should route through the active proxy.
     */
    @JvmOverloads
    fun shouldProxyServerListPing(serverData: ServerData? = null): Boolean {
        if (currentProxy == null || !proxyServerListPings) {
            return false
        }
        if (isLoopbackTargetHost(serverData?.ip)) {
            return false
        }
        return evaluateBedrockPolicy(serverData) == BedrockProxyPolicy.ALLOW_PROXIED
    }

    /**
     * True when `MixinConnection` should configure `NoopAddressResolverGroup` and connect
     * directly with an unresolved [InetSocketAddress].
     */
    fun shouldUseUnresolvedBootstrap(remoteAddress: InetSocketAddress): Boolean =
        remoteAddress.isUnresolved &&
            currentProxy != null &&
            !isCurrentConnectBypassed() &&
            !isLoopbackSocketAddress(remoteAddress)

    /**
     * Returns `true` when [host] (optionally with a `:port` suffix) targets loopback
     * (`localhost`, `127.0.0.1`, `::1`, `[::1]`, or any loopback IP literal).
     */
    @JvmStatic
    fun isLoopbackTargetHost(host: String?): Boolean {
        val trimmed = host?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (SplitPeerAuth.isLoopbackHost(trimmed)) {
            return true
        }
        val extracted = extractHostWithoutPort(trimmed)
        val lower = extracted.lowercase(Locale.ROOT)
        if (lower == "localhost" || lower == "localhost." || lower.endsWith(".localhost")) {
            return true
        }
        return SplitPeerAuth.isLoopbackHost(extracted)
    }

    /**
     * Returns `true` when [address] resolves to or targets a loopback host.
     */
    @JvmStatic
    fun isLoopbackSocketAddress(address: InetSocketAddress?): Boolean {
        if (address == null) {
            return false
        }
        if (!address.isUnresolved && address.address?.isLoopbackAddress == true) {
            return true
        }
        return isLoopbackTargetHost(address.hostString)
    }

    /**
     * Creates a [ResolvedServerAddress] wrapping an unresolved [InetSocketAddress] without
     * issuing a local DNS query or triggering NPEs if callers invoke `getHostName()` / `getHostIp()`.
     */
    fun unresolvedServerAddress(host: String, port: Int): ResolvedServerAddress {
        val unresolved = InetSocketAddress.createUnresolved(host, port)
        return object : ResolvedServerAddress {
            override fun getHostName(): String = host
            override fun getHostIp(): String = host
            override fun getPort(): Int = port
            override fun asInetSocketAddress(): InetSocketAddress = unresolved
        }
    }

    fun enterConnectBypass() {
        connectBypassDepth.set(connectBypassDepth.get() + 1)
    }

    fun exitConnectBypass() {
        val next = (connectBypassDepth.get() - 1).coerceAtLeast(0)
        if (next == 0) {
            connectBypassDepth.remove()
        } else {
            connectBypassDepth.set(next)
        }
    }

    fun isCurrentConnectBypassed(): Boolean = connectBypassDepth.get() > 0

    fun isSessionBypassed(): Boolean = sessionBypassed

    fun markSessionBypass(reason: String) {
        val changed = !sessionBypassed || sessionBypassReason != reason
        sessionBypassed = true
        sessionBypassReason = reason
        if (changed) {
            onProxyChanged?.invoke()
        }
    }

    fun clearSessionBypass() {
        val changed = sessionBypassed || sessionBypassReason != null
        sessionBypassed = false
        sessionBypassReason = null
        if (changed) {
            onProxyChanged?.invoke()
        }
    }

    /**
     * Returns a credential-free snapshot of active proxy routing state for HUD, OpSec, and MCP.
     */
    fun sessionSnapshot(): ProxySessionSnapshot {
        val active = currentProxy ?: return ProxySessionSnapshot()
        return active.toSessionSnapshot(
            bypassed = sessionBypassed,
            bypassReason = sessionBypassReason,
        )
    }

    /**
     * Returns the active [java.net.Proxy] for HTTP resource downloads, or [java.net.Proxy.NO_PROXY]
     * when no proxy is active, the session is bypassed, or the proxy type is unsupported by Java's
     * HTTP stack (`SOCKS4`, authenticated `SOCKS5`).
     */
    fun activeJavaProxy(): java.net.Proxy {
        if (sessionBypassed) {
            return java.net.Proxy.NO_PROXY
        }
        return currentProxy?.toJavaProxyForHttp() ?: java.net.Proxy.NO_PROXY
    }

    /**
     * Returns a [java.net.Proxy] for Yggdrasil server-join auth ONLY when `forwardAuthentication`
     * is explicitly enabled on the active proxy, the session is not bypassed, and the proxy type
     * is supported by Java's HTTP stack.
     */
    fun authJavaProxy(): java.net.Proxy? {
        if (sessionBypassed) {
            return null
        }
        val active = currentProxy ?: return null
        if (!active.forwardAuthentication) {
            return null
        }
        return active.toJavaProxyForHttp()
    }

    fun warnUnsupportedHttpProxy(context: String, proxy: Proxy) {
        logger.warn(
            "Skipping {} through unsupported HTTP proxy [{} {}:{}] " +
                "(only HTTP and unauthenticated SOCKS5 are supported by Java's HTTP stack)",
            context,
            proxy.effectiveType,
            proxy.host,
            proxy.port,
        )
    }

    /**
     * Resolves the Minecraft SLP probe target for [ProxyValidator] with precedence:
     * 1. Explicit [overrideHost]/[overridePort]
     * 2. User-configured [probeTarget]
     * 3. First non-local saved server in `servers.dat`
     * 4. Neutral fallback (`mc.hypixel.net:25565`)
     */
    fun resolveProbeTarget(overrideHost: String? = null, overridePort: Int? = null): ProbeTarget {
        if (!overrideHost.isNullOrBlank()) {
            val parsed = parseProbeTargetString(overrideHost, overridePort ?: DEFAULT_MINECRAFT_PORT)
            if (parsed != null) {
                return parsed
            }
        }

        if (probeTarget.isNotBlank()) {
            val parsed = parseProbeTargetString(probeTarget, DEFAULT_MINECRAFT_PORT)
            if (parsed != null) {
                return parsed
            }
        }

        findFirstNonLocalSavedServer()?.let { return it }

        return ProbeTarget(DEFAULT_FALLBACK_PROBE_HOST, DEFAULT_MINECRAFT_PORT)
    }

    /**
     * Saves or updates [proxy] immediately without running a remote validation probe.
     */
    @JvmOverloads
    fun addOrUpdateWithoutCheck(
        proxy: Proxy,
        index: Int? = null,
        targetProxy: Proxy? = null,
    ): Proxy {
        var wasConnected = false
        synchronized(proxyListLock) {
            val resolvedIndex = when {
                targetProxy != null -> proxies.indexOfFirst {
                    it === targetProxy || it.sameIdentityAs(targetProxy)
                }.takeIf { it >= 0 }
                index != null && index in proxies.indices -> index
                else -> null
            }

            val replaced = resolvedIndex?.let { proxies[it] }
            val active = currentProxy
            wasConnected = active != null && (
                (replaced != null && replaced.sameIdentityAs(active)) ||
                    (targetProxy != null && targetProxy.sameIdentityAs(active)) ||
                    proxy.sameIdentityAs(active)
                )

            if (replaced != null && resolvedIndex != null) {
                proxy.uid = replaced.uid ?: replaced.ensureUid()
                proxies[resolvedIndex] = proxy
            } else {
                proxy.ensureUid()
                proxies.add(proxy)
            }
        }

        if (wasConnected) {
            this.proxy = proxy
        }
        persistConfig()
        EventManager.callEvent(ProxyCheckResultEvent(proxy = proxy, checked = false))
        return proxy
    }

    /**
     * Validates [proxy] using Stage 1 Minecraft SLP probe (and optional Stage 2 proxied geo lookup).
     *
     * When [checkOnly] is false, adds [proxy] (or replaces the stable target entry) on success.
     */
    @Suppress("LongParameterList")
    fun validateProxy(
        proxy: Proxy,
        index: Int? = null,
        checkOnly: Boolean = false,
        probeHost: String? = null,
        probePort: Int? = null,
        targetProxy: Proxy? = null,
    ) {
        val isEdit = targetProxy != null || index != null
        val stableTarget: Proxy? = synchronized(proxyListLock) {
            val resolved = targetProxy ?: index?.let { proxies.getOrNull(it) }
            resolved?.ensureUid()
            if (resolved != null && proxy.uid.isNullOrBlank()) {
                proxy.uid = resolved.uid
            }
            resolved
        }

        proxy.check(
            probeHost = probeHost,
            probePort = probePort,
            lookupIpInfo = lookupIpInfo,
            success = { checkedProxy ->
                logger.info("Successfully checked proxy [${checkedProxy.host}:${checkedProxy.port}]")
                val (resyncActiveProxy, notifyActiveChanged) = synchronized(proxyListLock) {
                    if (checkOnly) {
                        null to syncCheckedProxyMetadataLocked(checkedProxy, stableTarget)
                    } else {
                        applyValidatedProxyMutationLocked(checkedProxy, stableTarget, isEdit) to false
                    }
                }
                resyncActiveProxy?.let {
                    this@ProxyManager.proxy = it
                }
                persistConfig()
                if (notifyActiveChanged) {
                    onProxyChanged?.invoke()
                }
                EventManager.callEvent(ProxyCheckResultEvent(proxy = checkedProxy, checked = true))
            },
            failure = { throwable ->
                logger.error("Failed to check proxy [${proxy.host}:${proxy.port}]: ${throwable.message}")
                EventManager.callEvent(
                    ProxyCheckResultEvent(
                        proxy = proxy,
                        error = throwable.message ?: "Unknown proxy error",
                        checked = true,
                    )
                )
            },
        )
    }

    private fun applyValidatedProxyMutationLocked(
        checkedProxy: Proxy,
        stableTarget: Proxy?,
        isEdit: Boolean,
    ): Proxy? {
        val currentIdx = stableTarget?.let { target ->
            proxies.indexOfFirst { it === target || it.sameIdentityAs(target) }.takeIf { it >= 0 }
        }
        val replaced = currentIdx?.let { proxies[it] }
        val active = currentProxy
        val wasConnected = active != null && (
            (replaced != null && replaced.sameIdentityAs(active)) ||
                (stableTarget != null && stableTarget.sameIdentityAs(active)) ||
                checkedProxy.sameIdentityAs(active)
            )

        if (replaced != null && currentIdx != null) {
            checkedProxy.uid = replaced.uid ?: replaced.ensureUid()
            proxies[currentIdx] = checkedProxy
        } else if (!isEdit) {
            checkedProxy.ensureUid()
            proxies.add(checkedProxy)
        }

        return if (wasConnected && (!isEdit || replaced != null)) checkedProxy else null
    }

    private fun syncCheckedProxyMetadataLocked(
        checkedProxy: Proxy,
        stableTarget: Proxy?,
    ): Boolean {
        val listEntry = if (stableTarget != null) {
            proxies.firstOrNull { it === stableTarget || it.sameIdentityAs(stableTarget) }
        } else {
            proxies.firstOrNull { it.sameIdentityAs(checkedProxy) }
        }
        if (listEntry != null && listEntry !== checkedProxy) {
            copyValidationMetadata(from = checkedProxy, to = listEntry)
        }
        val active = currentProxy ?: return false
        if (!active.sameIdentityAs(checkedProxy)) {
            return false
        }
        if (active !== checkedProxy) {
            copyValidationMetadata(from = checkedProxy, to = active)
        }
        return true
    }

    private fun copyValidationMetadata(from: Proxy, to: Proxy) {
        to.lastPingMs = from.lastPingMs
        if (from.ipInfo != null) {
            to.ipInfo = from.ipInfo
        }
    }

    internal fun applyProxyToPipeline(pipeline: ChannelPipeline, local: Boolean): Boolean {
        if (local) {
            return false
        }
        if (pipeline.get(PROXY_HANDLER_NAME) != null) {
            return false
        }

        val channel = pipeline.channel()
        if (channel?.attr(SKIP_PROXY_ATTR)?.get() == true) {
            return false
        }
        if (isLoopbackSocketAddress(channel?.remoteAddress() as? InetSocketAddress)) {
            return false
        }
        if (isNonTcpChannel(channel)) {
            return false
        }

        val active = currentProxy ?: return false
        pipeline.addFirst(PROXY_HANDLER_NAME, active.handler())
        return true
    }

    fun isNonTcpChannel(channel: Channel?): Boolean {
        if (channel == null) {
            return false
        }
        if (channel is DatagramChannel) {
            return true
        }
        val className = channel.javaClass.name
        return "Rak" in className || "NetherNet" in className
    }

    /**
     * Wraps a legacy status-ping [ChannelHandler] so the active proxy handler is installed
     * before legacy ping codecs without declaring an inner class inside a Mixin.
     */
    fun wrapLegacyPingHandler(delegate: ChannelHandler): ChannelHandler {
        val active = currentProxy ?: return delegate
        return object : ChannelInitializer<Channel>() {
            override fun initChannel(channel: Channel) {
                val pipeline = channel.pipeline()
                if (!isNonTcpChannel(channel) &&
                    !isLoopbackSocketAddress(channel.remoteAddress() as? InetSocketAddress) &&
                    pipeline.get(PROXY_HANDLER_NAME) == null
                ) {
                    pipeline.addFirst(PROXY_HANDLER_NAME, active.handler())
                }
                pipeline.addLast(delegate)
            }
        }
    }

    @Suppress("unused")
    private object Listener : EventListener {
        private val pipelineHandler = handler<PipelineEvent> { event ->
            applyProxyToPipeline(event.channelPipeline, event.local)
        }

        private val connectionTickerHandler = handler<GameTickEvent> {
            tickClientConnections()
        }

        private val disconnectHandler = handler<DisconnectEvent> {
            clearSessionBypass()
        }
    }

    private fun isMinecraftAvailable(): Boolean = runCatching {
        Minecraft.getInstance() != null
    }.getOrDefault(false)

    private fun findFirstNonLocalSavedServer(): ProbeTarget? {
        if (!isMinecraftAvailable()) {
            return null
        }
        return runCatching {
            ActiveServerList.serverList.servers
                .asSequence()
                .mapNotNull { parseProbeTargetString(it.ip, DEFAULT_MINECRAFT_PORT) }
                .firstOrNull { !isLocalAddress(it.host) }
        }.getOrNull()
    }

    internal fun parseProbeTargetString(raw: String, defaultPort: Int): ProbeTarget? {
        val cleaned = raw.trim()
        return when {
            cleaned.isEmpty() -> null
            cleaned.startsWith("[") -> parseBracketedProbeTarget(cleaned, defaultPort)
            else -> parseUnbracketedProbeTarget(cleaned, defaultPort)
        }
    }

    private fun parseBracketedProbeTarget(cleaned: String, defaultPort: Int): ProbeTarget? {
        val closeIdx = cleaned.indexOf(']')
        if (closeIdx <= 1) return null
        val host = cleaned.substring(1, closeIdx)
        val rest = cleaned.substring(closeIdx + 1)
        val port = if (rest.startsWith(":")) rest.substring(1).toIntOrNull() else defaultPort
        return port?.takeIf { it in 1..MAX_PORT }?.let { ProbeTarget(host, it) }
    }

    private fun parseUnbracketedProbeTarget(cleaned: String, defaultPort: Int): ProbeTarget? {
        val colonIdx = cleaned.lastIndexOf(':')
        val parsed = if (colonIdx > 0 && cleaned.indexOf(':') == colonIdx) {
            val host = cleaned.substring(0, colonIdx).trim()
            val port = cleaned.substring(colonIdx + 1).trim().toIntOrNull()
            if (host.isNotEmpty() && port != null && port in 1..MAX_PORT) ProbeTarget(host, port) else null
        } else if (defaultPort in 1..MAX_PORT && !cleaned.any(Char::isWhitespace)) {
            ProbeTarget(cleaned, defaultPort)
        } else {
            null
        }
        return parsed
    }

    private val localHostNames = setOf("localhost", "::1", "0.0.0.0")
    private val localHostPrefixes = listOf("127.", "10.", "192.168.", "169.254.")
    private val localHostSuffixes = listOf(".local", ".lan", ".localhost", ".internal")

    private fun isLocalAddress(rawHost: String): Boolean {
        val host = rawHost.trim().removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)
        return host in localHostNames ||
            localHostPrefixes.any { host.startsWith(it) } ||
            localHostSuffixes.any { host.endsWith(it) } ||
            isPrivate172(host)
    }

    private fun extractHostWithoutPort(trimmed: String): String {
        if (trimmed.startsWith('[')) {
            val closeIdx = trimmed.indexOf(']')
            if (closeIdx > 1) {
                return trimmed.substring(1, closeIdx).trim()
            }
        }
        val firstColon = trimmed.indexOf(':')
        if (firstColon > 0 && firstColon == trimmed.lastIndexOf(':')) {
            return trimmed.substring(0, firstColon).trim()
        }
        return trimmed
    }

    private fun isPrivate172(host: String): Boolean {
        if (!host.startsWith("172.")) {
            return false
        }
        val secondOctet = host.removePrefix("172.").substringBefore('.').toIntOrNull() ?: return false
        return secondOctet in 16..31
    }

}
