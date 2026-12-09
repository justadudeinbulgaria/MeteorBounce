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

import com.google.gson.Gson
import io.netty.bootstrap.Bootstrap
import io.netty.buffer.ByteBuf
import io.netty.buffer.Unpooled
import io.netty.channel.Channel
import io.netty.channel.ChannelException
import io.netty.channel.ChannelFuture
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.channel.ChannelInitializer
import io.netty.channel.ChannelOption
import io.netty.channel.SimpleChannelInboundHandler
import io.netty.handler.proxy.ProxyConnectException
import io.netty.handler.proxy.ProxyHandler
import io.netty.handler.timeout.ReadTimeoutException
import io.netty.handler.timeout.ReadTimeoutHandler
import io.netty.resolver.NoopAddressResolverGroup
import io.netty.util.concurrent.ScheduledFuture
import net.ccbluex.liquidbounce.api.thirdparty.IpInfoApi
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.netty.clientChannelAndGroup
import net.minecraft.util.Util
import okhttp3.Request
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

private const val READ_TIMEOUT_SECONDS = 8
private const val CONNECT_TIMEOUT_MILLIS = 8_000
private const val OVERALL_PROBE_TIMEOUT_SECONDS = 10L
private const val GEO_LOOKUP_TIMEOUT_SECONDS = 6L
private const val NANOS_PER_MILLI = 1_000_000L
private const val SLP_PROTOCOL_VERSION = 776
private const val SLP_NEXT_STATE_STATUS = 1
private const val SLP_PACKET_HANDSHAKE_OR_STATUS = 0x00
private const val SLP_PACKET_PING_OR_PONG = 0x01
private const val VARINT_DATA_MASK = 0x7F
private const val VARINT_CONTINUE_BIT = 0x80
private const val VARINT_MAX_SHIFT = 35
private const val MAX_SLP_FRAME_BYTES = 1024 * 1024
private const val IP_INFO_ENDPOINT = "https://ipinfo.io/json"

private val ipInfoGson = Gson()

/**
 * Validates a [Proxy] in two strict stages:
 *
 * - **Stage 1 (Mandatory):** Opens a Netty TCP channel through the candidate proxy to a
 *   Minecraft SLP target (port 25565 or explicit custom port), sends a real Minecraft
 *   Status + Ping handshake, records [Proxy.lastPingMs], and always closes the channel cleanly.
 *   Never falls back to port 80/443 and never contacts CCBlueX / `ping.liquidproxy.net`.
 * - **Stage 2 (Opt-In Only, Non-Fatal):** When [lookupIpInfo] is `true`, fetches
 *   `https://ipinfo.io/json` strictly through [Proxy.toJavaProxy] using scoped per-request
 *   HTTP credentials (never mutating global `Authenticator.setDefault`, never using `NO_PROXY`).
 */
@Suppress("LongParameterList")
fun Proxy.check(
    probeHost: String? = null,
    probePort: Int? = null,
    lookupIpInfo: Boolean = ProxyManager.lookupIpInfo,
    success: (Proxy) -> Unit,
    failure: (Throwable) -> Unit,
) {
    if (!isConfigured) {
        failure(IllegalArgumentException("Proxy host or port is invalid"))
        return
    }

    val target = ProxyManager.resolveProbeTarget(probeHost, probePort)
    logger.info("Checking proxy [$effectiveType $host:$port] against $target (remoteDns=$effectiveResolveDnsRemotely)")

    Util.nonCriticalIoPool().execute {
        runStageOneProbe(
            proxy = this,
            target = target,
            lookupIpInfo = lookupIpInfo,
            success = success,
            failure = failure,
        )
    }
}

@Suppress("LongParameterList", "CognitiveComplexMethod", "LongMethod")
private fun runStageOneProbe(
    proxy: Proxy,
    target: ProxyManager.ProbeTarget,
    lookupIpInfo: Boolean,
    success: (Proxy) -> Unit,
    failure: (Throwable) -> Unit,
) {
    val socketAddress = runCatching {
        resolveTargetSocketAddress(proxy, target)
    }.getOrElse { throwable ->
        failure(IllegalStateException("Failed to resolve probe target $target: ${throwable.message}", throwable))
        return
    }

    val completed = AtomicBoolean(false)
    val timeoutFutureRef = AtomicReference<ScheduledFuture<*>?>(null)
    val channelRef = AtomicReference<Channel?>(null)

    fun cleanup() {
        timeoutFutureRef.getAndSet(null)?.cancel(false)
        runCatching {
            val ch = channelRef.getAndSet(null)
            if (ch != null && ch.isOpen) {
                ch.close()
            }
        }
    }

    fun failOnce(error: Throwable) {
        if (!completed.compareAndSet(false, true)) {
            return
        }
        cleanup()
        failure(error)
    }

    fun succeedOnce(pingMs: Long) {
        if (!completed.compareAndSet(false, true)) {
            return
        }
        proxy.lastPingMs = pingMs
        cleanup()

        if (lookupIpInfo) {
            Util.nonCriticalIoPool().execute {
                val geo = lookupIpInfoThroughProxy(proxy)
                if (geo != null) {
                    proxy.ipInfo = geo
                }
                success(proxy)
            }
        } else {
            success(proxy)
        }
    }

    val proxyHandler = proxy.handler()
    val slpHandler = MinecraftSlpProbeHandler(
        proxy = proxy,
        target = target,
        onPong = ::succeedOnce,
        onError = { cause -> failOnce(classifyProxyFailure(cause)) },
    )
    val channelFuture = runCatching {
        proxy.connectForValidation(socketAddress, proxyHandler, slpHandler)
    }.getOrElse { throwable ->
        failOnce(classifyProxyFailure(throwable))
        return
    }

    val channel = channelFuture.channel()
    channelRef.set(channel)
    val scheduledTimeout = channel.eventLoop().schedule(
        { failOnce(TimeoutException("Timed out probing $target through proxy")) },
        OVERALL_PROBE_TIMEOUT_SECONDS,
        TimeUnit.SECONDS,
    )
    timeoutFutureRef.set(scheduledTimeout)
    if (completed.get()) {
        cleanup()
        return
    }

    channelFuture.addListener(ChannelFutureListener { future ->
        if (!future.isSuccess) {
            failOnce(classifyProxyFailure(future.cause() ?: IllegalStateException("Proxy connection failed")))
        }
    })

    proxyHandler.connectFuture().addListener { tunnelFuture ->
        if (!tunnelFuture.isSuccess) {
            failOnce(classifyProxyFailure(tunnelFuture.cause() ?: IllegalStateException("Proxy handshake failed")))
        } else if (completed.get()) {
            cleanup()
        }
    }
}

private fun resolveTargetSocketAddress(
    proxy: Proxy,
    target: ProxyManager.ProbeTarget,
): InetSocketAddress = if (proxy.effectiveResolveDnsRemotely) {
    InetSocketAddress.createUnresolved(target.host, target.port)
} else {
    InetSocketAddress(InetAddress.getByName(target.host), target.port)
}

/**
 * Self-contained raw Netty Minecraft Server List Ping (SLP) probe handler.
 * Speaks the standard Minecraft 0x00 handshake + status request + 0x01 ping/pong framing
 * directly over the candidate [ProxyHandler] without triggering `Minecraft.getInstance()` or
 * third-party component codec hooks.
 */
private class MinecraftSlpProbeHandler(
    private val proxy: Proxy,
    private val target: ProxyManager.ProbeTarget,
    private val onPong: (Long) -> Unit,
    private val onError: (Throwable) -> Unit,
) : SimpleChannelInboundHandler<ByteBuf>() {

    private var accumulator: ByteBuf? = null
    private var statusReceived = false
    private var pongReceived = false
    private var terminated = false
    private var pingPayload = 0L
    private var pingStartNanos = 0L

    override fun channelActive(ctx: ChannelHandlerContext) {
        val handshakeFrame = buildFramedPacket {
            writeVarInt(SLP_PACKET_HANDSHAKE_OR_STATUS)
            writeVarInt(SLP_PROTOCOL_VERSION)
            val hostBytes = target.host.toByteArray(StandardCharsets.UTF_8)
            writeVarInt(hostBytes.size)
            writeBytes(hostBytes)
            writeShort(target.port)
            writeVarInt(SLP_NEXT_STATE_STATUS)
        }
        val statusRequestFrame = buildFramedPacket {
            writeVarInt(SLP_PACKET_HANDSHAKE_OR_STATUS)
        }
        ctx.write(handshakeFrame)
        ctx.writeAndFlush(statusRequestFrame)
        super.channelActive(ctx)
    }

    override fun channelRead0(ctx: ChannelHandlerContext, msg: ByteBuf) {
        if (terminated) {
            return
        }
        val buf = accumulator ?: ctx.alloc().buffer().also { accumulator = it }
        buf.writeBytes(msg)
        drainFrames(ctx, buf)
    }

    @Suppress("ReturnCount")
    private fun drainFrames(ctx: ChannelHandlerContext, buf: ByteBuf) {
        while (!terminated && !pongReceived && buf.isReadable) {
            buf.markReaderIndex()
            val frameLen = readVarIntOrNull(buf)
            if (frameLen == null) {
                buf.resetReaderIndex()
                return
            }
            if (frameLen <= 0 || frameLen > MAX_SLP_FRAME_BYTES) {
                failProtocol(ctx, IllegalStateException("Invalid Minecraft SLP frame length: $frameLen"))
                return
            }
            if (buf.readableBytes() < frameLen) {
                buf.resetReaderIndex()
                return
            }
            val frame = buf.readSlice(frameLen)
            handlePacket(ctx, frame)
        }
        if (!terminated && buf.refCnt() > 0) {
            buf.discardSomeReadBytes()
        }
    }

    @Suppress("ReturnCount")
    private fun handlePacket(ctx: ChannelHandlerContext, frame: ByteBuf) {
        val packetId = readVarIntOrNull(frame)
            ?: return failProtocol(ctx, IllegalStateException("Truncated Minecraft SLP packet ID"))
        when {
            !statusReceived && packetId == SLP_PACKET_HANDSHAKE_OR_STATUS -> {
                val jsonLen = readVarIntOrNull(frame)
                    ?: return failProtocol(ctx, IllegalStateException("Truncated Minecraft status JSON length"))
                if (jsonLen < 0 || frame.readableBytes() < jsonLen) {
                    return failProtocol(ctx, IllegalStateException("Malformed Minecraft status JSON payload"))
                }
                frame.skipBytes(jsonLen)
                statusReceived = true
                pingPayload = System.currentTimeMillis()
                pingStartNanos = System.nanoTime()
                val pingFrame = buildFramedPacket {
                    writeVarInt(SLP_PACKET_PING_OR_PONG)
                    writeLong(pingPayload)
                }
                ctx.writeAndFlush(pingFrame)
            }

            statusReceived && packetId == SLP_PACKET_PING_OR_PONG -> {
                if (frame.readableBytes() < Long.SIZE_BYTES) {
                    return failProtocol(ctx, IllegalStateException("Truncated Minecraft pong payload"))
                }
                val echoed = frame.readLong()
                if (echoed != pingPayload) {
                    return failProtocol(ctx, IllegalStateException("Mismatched Minecraft pong payload"))
                }
                pongReceived = true
                terminated = true
                val elapsedMs = ((System.nanoTime() - pingStartNanos) / NANOS_PER_MILLI).coerceAtLeast(0L)
                logger.info("Proxy SLP probe succeeded [${proxy.host}:${proxy.port}]: ${elapsedMs}ms")
                releaseAccumulator()
                onPong(elapsedMs)
                ctx.close()
            }

            else -> failProtocol(
                ctx,
                IllegalStateException("Unexpected Minecraft SLP packet ID 0x${packetId.toString(16)}"),
            )
        }
    }

    override fun channelInactive(ctx: ChannelHandlerContext) {
        releaseAccumulator()
        if (!pongReceived && !terminated) {
            terminated = true
            onError(IllegalStateException("Target unreachable through proxy: disconnected before pong"))
        }
        super.channelInactive(ctx)
    }

    override fun exceptionCaught(ctx: ChannelHandlerContext, cause: Throwable) {
        if (!terminated) {
            failProtocol(ctx, cause)
        } else {
            releaseAccumulator()
            ctx.close()
        }
    }

    override fun handlerRemoved(ctx: ChannelHandlerContext) {
        releaseAccumulator()
        super.handlerRemoved(ctx)
    }

    private fun failProtocol(ctx: ChannelHandlerContext, error: Throwable) {
        if (terminated) {
            releaseAccumulator()
            return
        }
        terminated = true
        releaseAccumulator()
        onError(error)
        ctx.close()
    }

    private fun releaseAccumulator() {
        accumulator?.let {
            if (it.refCnt() > 0) {
                it.release()
            }
        }
        accumulator = null
    }
}

private fun buildFramedPacket(writer: ByteBuf.() -> Unit): ByteBuf {
    val body = Unpooled.buffer()
    return try {
        body.writer()
        val framed = Unpooled.buffer(body.readableBytes() + 5)
        framed.writeVarInt(body.readableBytes())
        framed.writeBytes(body)
        framed
    } finally {
        body.release()
    }
}

private fun ByteBuf.writeVarInt(value: Int) {
    var current = value
    while ((current and VARINT_DATA_MASK.inv()) != 0) {
        writeByte((current and VARINT_DATA_MASK) or VARINT_CONTINUE_BIT)
        current = current ushr 7
    }
    writeByte(current)
}

@Suppress("ReturnCount")
private fun readVarIntOrNull(buf: ByteBuf): Int? {
    var numRead = 0
    var result = 0
    while (true) {
        if (!buf.isReadable) {
            return null
        }
        val read = buf.readByte().toInt()
        val value = read and VARINT_DATA_MASK
        result = result or (value shl (7 * numRead))
        numRead++
        if (numRead * 7 > VARINT_MAX_SHIFT) {
            throw IllegalStateException("VarInt too big")
        }
        if ((read and VARINT_CONTINUE_BIT) == 0) {
            return result
        }
    }
}

private fun Proxy.connectForValidation(
    address: InetSocketAddress,
    proxyHandler: ProxyHandler,
    slpHandler: MinecraftSlpProbeHandler,
): ChannelFuture {
    val bootstrap = Bootstrap()
        .clientChannelAndGroup(useEpoll = true)
        .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MILLIS)

    if (address.isUnresolved) {
        bootstrap.resolver(NoopAddressResolverGroup.INSTANCE)
    }

    bootstrap.handler(object : ChannelInitializer<Channel>() {
        override fun initChannel(channel: Channel) {
            try {
                channel.config().setOption(ChannelOption.TCP_NODELAY, true)
            } catch (_: ChannelException) {
            }

            val channelPipeline = channel.pipeline()
            channelPipeline.addFirst(ProxyManager.PROXY_HANDLER_NAME, proxyHandler)
            channelPipeline.addLast("timeout", ReadTimeoutHandler(READ_TIMEOUT_SECONDS))
            channelPipeline.addLast("slp_probe", slpHandler)
        }
    })

    return bootstrap.connect(address)
}

private val authFailureMarkers = listOf(
    "authstatus:",
    "unexpected authmethod:",
    "status: 407",
    "407 proxy",
    "authentication failed",
)
private val unreachableFailureMarkers = listOf(
    "connection_refused",
    "host_unreachable",
    "network_unreachable",
    "ttl_expired",
    "command_unsupported",
    "status: 403",
    "status: 502",
    "status: 503",
    "status: 504",
    "general_failure",
    "rejected",
)

internal fun classifyProxyFailure(throwable: Throwable): Throwable {
    val message = throwable.message.orEmpty()
    val lower = message.lowercase(Locale.ROOT)
    return when {
        throwable is TimeoutException || throwable is ReadTimeoutException || "timed out" in lower ->
            IllegalStateException("Timed out connecting through proxy", throwable)

        authFailureMarkers.any { it in lower } ->
            IllegalStateException("Proxy auth failed", throwable)

        throwable is ConnectException && throwable !is ProxyConnectException ->
            IllegalStateException("Proxy refused connection", throwable)

        throwable is ProxyConnectException && unreachableFailureMarkers.any { it in lower } ->
            IllegalStateException("Target unreachable through proxy", throwable)

        throwable is ProxyConnectException ->
            IllegalStateException("Proxy handshake failed", throwable)

        else -> IllegalStateException(
            if (message.isBlank()) "Proxy check failed" else message,
            throwable,
        )
    }
}

/**
 * Opt-in Stage 2 geo/IP lookup strictly routed through [ProxiedHttpBridge].
 * Never mutates global [java.net.Authenticator], never falls back to [java.net.Proxy.NO_PROXY],
 * skips unsupported `SOCKS4` and authenticated `SOCKS5` proxies cleanly, and never throws or
 * fails a Stage 1 check.
 */
internal fun lookupIpInfoThroughProxy(
    proxy: Proxy,
    endpointUrl: String = IP_INFO_ENDPOINT,
): IpInfoApi.IpData? = runCatching {
    if (proxy.toJavaProxyForHttp() == null) {
        logger.debug(
            "Skipping Stage 2 geo lookup for unsupported HTTP bridge proxy " +
                "[${proxy.effectiveType} ${proxy.host}:${proxy.port}]"
        )
        return@runCatching null
    }

    val client = ProxiedHttpBridge.buildClient(
        proxy = proxy,
        timeoutSeconds = GEO_LOOKUP_TIMEOUT_SECONDS,
        followRedirects = false,
    )
    val request = Request.Builder()
        .url(endpointUrl)
        .header("Accept", "application/json")
        .get()
        .build()

    client.newCall(request).execute().use { response ->
        parseIpInfoBody(proxy, response.isSuccessful, response.code, response.body.string())
    }
}.onFailure { throwable ->
    logger.debug("Opt-in proxied geo lookup failed for [${proxy.host}:${proxy.port}]: ${throwable.message}")
}.getOrNull()

private fun parseIpInfoBody(
    proxy: Proxy,
    successful: Boolean,
    code: Int,
    body: String,
): IpInfoApi.IpData? {
    if (!successful) {
        logger.debug("Proxied geo lookup returned HTTP $code for [${proxy.host}:${proxy.port}]")
        return null
    }
    if (body.isBlank()) {
        return null
    }
    return ipInfoGson.fromJson(body, IpInfoApi.IpData::class.java)
}
