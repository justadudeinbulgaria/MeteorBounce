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

import com.google.common.net.InetAddresses
import net.ccbluex.liquidbounce.features.spoofer.SpooferFingerprint
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PassiveFingerprintAnalyzer
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.URI
import java.net.URL
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocketFactory

/**
 * Result of validating a remote resource pack URL against SSRF rules.
 */
data class UrlValidationResult(
    val allowed: Boolean,
    val reason: String? = null
)

/**
 * Functional callback allowing `MixinHttpUtil` to chain `Operation.call(url, proxy)` into
 * [OpSecResourcePackGuard.openSafeConnection].
 */
fun interface ResourcePackConnectionOpener {
    @Throws(IOException::class)
    fun open(url: URL, proxy: Proxy): HttpURLConnection
}

/**
 * Resource pack download SSRF validator, DNS-pinning manual redirect guard, HTTP header
 * sanitizer, and dual-key `(accountUUID, serverEndpointHash)` cache path isolator.
 */
object OpSecResourcePackGuard {

    const val MAX_REDIRECTS = 5

    internal const val CONNECT_TIMEOUT_MS = 10_000
    internal const val READ_TIMEOUT_MS = 30_000

    private val allowedProtocols = setOf("http", "https")
    private val rejectedRedirectStatuses = setOf(300, 305)
    private val followedRedirectStatuses = setOf(301, 302, 303, 307, 308)
    private val strippedHeaderNames = setOf("x-minecraft-username", "x-minecraft-uuid")
    private val ephemeralSessionKey = UUID.randomUUID().toString()
    private val defaultConnectionOpener: (URL, Proxy) -> HttpURLConnection = { target, p ->
        target.openConnection(p) as HttpURLConnection
    }

    /**
     * Validates that [url] uses `http`/`https` and resolves exclusively to globally routable
     * public IP addresses (rejecting loopback, RFC1918, link-local, any-local, multicast,
     * IPv4 CGNAT `100.64.0.0/10`, RFC 2544 `198.18.0.0/15`, IPv6 ULA `fc00::/7`, NAT64
     * `64:ff9b::/96` & `64:ff9b:1::/48`, 6to4 `2002::/16`, IPv4-translated `::ffff:0:0:0/96`,
     * and IPv4-mapped/compatible IPv6 encodings).
     */
    @JvmOverloads
    fun validateRemoteUrl(
        url: URL,
        resolver: (String) -> Array<InetAddress> = InetAddress::getAllByName
    ): UrlValidationResult {
        val protocol = url.protocol.lowercase(Locale.ROOT)
        val host = url.host?.trim()?.removePrefix("[")?.removeSuffix("]").orEmpty()
        val failureReason = when {
            protocol !in allowedProtocols -> "Disallowed protocol '$protocol'"
            host.isEmpty() -> "Empty host in resource pack URL"
            else -> SsrfAddressValidator.validateHostWithDns(host, resolver).second
        }
        return if (failureReason == null) {
            UrlValidationResult(allowed = true)
        } else {
            UrlValidationResult(allowed = false, reason = failureReason)
        }
    }

    /**
     * Strips identifying Minecraft download metadata headers (`X-Minecraft-Username`,
     * `X-Minecraft-UUID`) when [OpSecSettingsSnapshot.stripPackHttpMetadata] is enabled.
     */
    fun sanitizeHeaders(headers: Map<String, String>): Map<String, String> {
        val settings = OpSecPolicy.current()
        if (!settings.enabled || !settings.stripPackHttpMetadata) return headers
        return headers.filterKeys { it.lowercase(Locale.ROOT) !in strippedHeaderNames }
    }

    /**
     * Returns `true` when resource pack SSRF & redirect protection should guard remote downloads.
     */
    @JvmOverloads
    fun shouldGuardDownloads(ctx: ServerContextSnapshot = ServerObserver.serverContext): Boolean {
        val settings = OpSecPolicy.current()
        return settings.enabled && settings.blockResourcePackSsrf && !ctx.isSingleplayer
    }

    /**
     * Java-friendly overload invoked by `MixinHttpUtil` to chain MixinExtras `original.call(url, proxy)`.
     */
    @Throws(IOException::class)
    fun openSafeConnection(
        url: URL,
        proxy: Proxy,
        headers: Map<String, String>?,
        connectionOpener: ResourcePackConnectionOpener
    ): HttpURLConnection = openSafeConnection(
        url = url,
        proxy = proxy,
        headers = headers,
        resolver = InetAddress::getAllByName,
        connectionOpener = ChainedLiveOpener(connectionOpener)
    )

    /**
     * Opens an [HttpURLConnection] after validating [url] and manually following up to
     * [MAX_REDIRECTS] HTTP 30x redirects, re-validating every redirect target BEFORE opening
     * a socket to it and pinning resolved IPs to eliminate DNS-rebinding TOCTOU windows.
     */
    @Throws(IOException::class)
    @JvmOverloads
    fun openSafeConnection(
        url: URL,
        proxy: Proxy,
        headers: Map<String, String>? = null,
        resolver: (String) -> Array<InetAddress> = InetAddress::getAllByName,
        connectionOpener: (URL, Proxy) -> HttpURLConnection = defaultConnectionOpener
    ): HttpURLConnection {
        var currentUrl = url
        val effectiveHeaders = headers?.let(::sanitizeHeaders).orEmpty()

        for (hop in 0..MAX_REDIRECTS) {
            val pinnedAddress = validateHop(currentUrl, proxy, resolver)
            val conn = openPinnedConnection(
                logicalUrl = currentUrl,
                proxy = proxy,
                pinnedAddress = pinnedAddress,
                headers = effectiveHeaders,
                opener = connectionOpener
            )
            val status = readStatusOrDisconnect(conn)
            if (status in rejectedRedirectStatuses) {
                conn.disconnect()
                failSsrf("Blocked unsafe redirect status $status from $currentUrl")
            }
            if (status !in followedRedirectStatuses) {
                return PreConnectedHttpURLConnection(conn, currentUrl)
            }

            val location = conn.getHeaderField("Location")
            conn.disconnect()
            if (location.isNullOrBlank()) {
                failSsrf("Redirect ($status) missing Location header from $currentUrl")
            }
            if (hop == MAX_REDIRECTS) {
                failSsrf("Blocked resource pack download exceeding $MAX_REDIRECTS redirects")
            }
            currentUrl = SsrfAddressValidator.resolveRedirectUrl(currentUrl, location)
        }

        failSsrf("Blocked resource pack download exceeding $MAX_REDIRECTS redirects")
    }

    /**
     * Partitions `DownloadQueue` pack cache paths by `(accountUUID, serverEndpointSha256Prefix16, packId)`
     * when [OpSecSettingsSnapshot.isolatePackCachePerServer] is enabled. Handles both stock
     * `cacheDir/<packId>` and ExploitPreventer-rewritten `cacheDir/<accountUUID>/<packId>` paths.
     */
    @JvmOverloads
    fun isolateDownloadPath(
        cacheDir: Path,
        original: Path,
        accountId: UUID,
        packId: UUID,
        endpointKey: String = ServerObserver.serverContext.endpointKey,
        spooferFingerprintActive: Boolean? = null
    ): Path {
        val isDirectChild = original.parent == cacheDir
        val isAccountChild = original.parent?.parent == cacheDir &&
            original.parent?.fileName?.toString() == accountId.toString()
        if (!isDirectChild && !isAccountChild) return original

        val settings = OpSecPolicy.current()
        if (settings.enabled && settings.isolatePackCachePerServer) {
            val normalizedEndpoint = PassiveFingerprintAnalyzer.normalizeEndpointKey(endpointKey)
                .ifBlank { ephemeralSessionKey }
            val serverHash = SsrfAddressValidator.sha256Prefix16(normalizedEndpoint)
            OpSecCounters.increment(OpSecCounterKind.ISOLATED_CACHE_PATHS)
            return cacheDir
                .resolve(accountId.toString())
                .resolve(serverHash)
                .resolve(packId.toString())
        }

        val fingerprintRunning = spooferFingerprintActive
            ?: runCatching { SpooferFingerprint.running }.getOrDefault(false)
        return if (fingerprintRunning && !isAccountChild) {
            cacheDir.resolve(accountId.toString()).resolve(packId.toString())
        } else {
            original
        }
    }

    @Throws(IOException::class)
    private fun validateHop(
        url: URL,
        proxy: Proxy,
        resolver: (String) -> Array<InetAddress>
    ): InetAddress? {
        val protocol = url.protocol.lowercase(Locale.ROOT)
        if (protocol !in allowedProtocols) {
            failSsrf("Blocked unsafe resource pack target: Disallowed protocol '$protocol'")
        }
        val host = url.host?.trim()?.removePrefix("[")?.removeSuffix("]").orEmpty()
        if (host.isEmpty()) {
            failSsrf("Blocked unsafe resource pack target: Empty host in resource pack URL")
        }

        if (proxy != Proxy.NO_PROXY) {
            val proxyError = SsrfAddressValidator.validateProxiedHost(host)
            if (proxyError != null) {
                failSsrf("Blocked unsafe resource pack target: $proxyError")
            }
            return null
        }

        val (pinned, reason) = SsrfAddressValidator.validateHostWithDns(host, resolver)
        if (reason != null || pinned == null) {
            failSsrf("Blocked unsafe resource pack target: ${reason ?: "unresolved host"}")
        }
        return pinned
    }

    @Throws(IOException::class)
    private fun openPinnedConnection(
        logicalUrl: URL,
        proxy: Proxy,
        pinnedAddress: InetAddress?,
        headers: Map<String, String>,
        opener: (URL, Proxy) -> HttpURLConnection
    ): HttpURLConnection {
        val isHttp = logicalUrl.protocol.equals("http", ignoreCase = true)
        val useLiveOkHttp = isHttp &&
            pinnedAddress != null &&
            proxy == Proxy.NO_PROXY &&
            (opener === defaultConnectionOpener || opener is ChainedLiveOpener)
        if (useLiveOkHttp) {
            return PinnedOkHttpTransport.open(logicalUrl, pinnedAddress, headers)
        }

        val connectUrl = if (isHttp && pinnedAddress != null) {
            SsrfAddressValidator.buildPinnedHttpUrl(logicalUrl, pinnedAddress)
        } else {
            logicalUrl
        }

        val conn = opener(connectUrl, proxy)
        conn.instanceFollowRedirects = false
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        if (isHttp && pinnedAddress != null) {
            conn.setRequestProperty("Host", SsrfAddressValidator.formatHostHeader(logicalUrl))
        } else if (conn is HttpsURLConnection && pinnedAddress != null) {
            val baseFactory = conn.sslSocketFactory ?: HttpsURLConnection.getDefaultSSLSocketFactory()
            conn.sslSocketFactory = PinnedSSLSocketFactory(baseFactory, pinnedAddress, logicalUrl.host)
        }
        for ((key, value) in headers) {
            conn.setRequestProperty(key, value)
        }
        return conn
    }

    @Throws(IOException::class)
    private fun readStatusOrDisconnect(conn: HttpURLConnection): Int = try {
        conn.responseCode
    } catch (ex: IOException) {
        conn.disconnect()
        throw ex
    }

    @Throws(IOException::class)
    private fun failSsrf(message: String): Nothing {
        OpSecCounters.increment(OpSecCounterKind.BLOCKED_SSRF_URLS)
        throw IOException(message)
    }

    /**
     * Delegating [HttpURLConnection] wrapping an already-validated final HTTP response so
     * `HttpUtil.downloadFile`'s subsequent `setInstanceFollowRedirects(true)` and
     * `headers.forEach(conn::setRequestProperty)` calls are safe no-ops.
     */
    @Suppress("TooManyFunctions")
    private class PreConnectedHttpURLConnection(
        private val delegate: HttpURLConnection,
        logicalUrl: URL
    ) : HttpURLConnection(logicalUrl) {

        init {
            this.connected = true
            this.instanceFollowRedirects = false
        }

        override fun connect() = Unit

        override fun disconnect() = delegate.disconnect()

        override fun usingProxy(): Boolean = delegate.usingProxy()

        override fun setInstanceFollowRedirects(followRedirects: Boolean) = Unit

        override fun setRequestProperty(key: String, value: String?) = Unit

        override fun getInputStream(): InputStream = delegate.inputStream

        override fun getErrorStream(): InputStream? = delegate.errorStream

        override fun getContentLength(): Int = delegate.contentLength

        override fun getContentLengthLong(): Long = delegate.contentLengthLong

        override fun getContentType(): String? = delegate.contentType

        override fun getResponseCode(): Int = delegate.responseCode

        override fun getResponseMessage(): String? = delegate.responseMessage

        override fun getHeaderField(name: String?): String? = delegate.getHeaderField(name)

        override fun getHeaderField(n: Int): String? = delegate.getHeaderField(n)

        override fun getHeaderFieldKey(n: Int): String? = delegate.getHeaderFieldKey(n)

        override fun getHeaderFields(): Map<String, List<String>> = delegate.headerFields

    }

}

private class PinnedRawSocket(
    private val pinnedAddress: InetAddress
) : Socket() {

    @Throws(IOException::class)
    override fun connect(endpoint: SocketAddress) {
        connect(endpoint, 0)
    }

    @Throws(IOException::class)
    override fun connect(endpoint: SocketAddress, timeout: Int) {
        val port = (endpoint as? InetSocketAddress)?.port
            ?: throw IOException("Unsupported socket endpoint for pinned HTTPS connection")
        super.connect(InetSocketAddress(pinnedAddress, port), timeout)
    }

}

private class PinnedSSLSocketFactory(
    private val delegate: SSLSocketFactory,
    private val pinnedAddress: InetAddress,
    private val originalHost: String
) : SSLSocketFactory() {

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    @Throws(IOException::class)
    override fun createSocket(): Socket = PinnedRawSocket(pinnedAddress)

    @Throws(IOException::class)
    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        delegate.createSocket(s, originalHost, port, autoClose)

    @Throws(IOException::class)
    override fun createSocket(host: String, port: Int): Socket =
        openPinnedSsl(port, localAddress = null, localPort = 0)

    @Throws(IOException::class)
    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        openPinnedSsl(port, localAddress = localHost, localPort = localPort)

    @Throws(IOException::class)
    override fun createSocket(host: InetAddress, port: Int): Socket =
        openPinnedSsl(port, localAddress = null, localPort = 0)

    @Throws(IOException::class)
    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int
    ): Socket = openPinnedSsl(port, localAddress = localAddress, localPort = localPort)

    @Throws(IOException::class)
    private fun openPinnedSsl(port: Int, localAddress: InetAddress?, localPort: Int): Socket {
        val raw = Socket()
        try {
            if (localAddress != null) {
                raw.bind(InetSocketAddress(localAddress, localPort))
            }
            raw.connect(InetSocketAddress(pinnedAddress, port), OpSecResourcePackGuard.CONNECT_TIMEOUT_MS)
            return delegate.createSocket(raw, originalHost, port, true)
        } catch (ex: IOException) {
            runCatching { raw.close() }
            throw ex
        }
    }

}

private class ChainedLiveOpener(
    private val delegate: ResourcePackConnectionOpener
) : (URL, Proxy) -> HttpURLConnection {
    override fun invoke(url: URL, proxy: Proxy): HttpURLConnection = delegate.open(url, proxy)
}

internal object PinnedOkHttpTransport {

    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(OpSecResourcePackGuard.CONNECT_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(OpSecResourcePackGuard.READ_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            .build()
    }

    @Throws(IOException::class)
    fun open(logicalUrl: URL, pinnedAddress: InetAddress, headers: Map<String, String>): HttpURLConnection {
        val pinnedClient = baseClient.newBuilder()
            .dns { listOf(pinnedAddress) }
            .build()
        val requestBuilder = Request.Builder().url(logicalUrl)
        for ((key, value) in headers) {
            if (!key.equals("Host", ignoreCase = true)) {
                requestBuilder.header(key, value)
            }
        }
        val response = pinnedClient.newCall(requestBuilder.build()).execute()
        return OkHttpBackedHttpURLConnection(response, logicalUrl)
    }

}

@Suppress("TooManyFunctions")
private class OkHttpBackedHttpURLConnection(
    private val response: Response,
    logicalUrl: URL
) : HttpURLConnection(logicalUrl) {

    init {
        this.connected = true
        this.instanceFollowRedirects = false
    }

    override fun connect() = Unit

    override fun disconnect() = response.close()

    override fun usingProxy(): Boolean = false

    override fun setInstanceFollowRedirects(followRedirects: Boolean) = Unit

    override fun setRequestProperty(key: String, value: String?) = Unit

    @Throws(IOException::class)
    override fun getInputStream(): InputStream {
        if (response.code >= HTTP_BAD_REQUEST) {
            throw IOException("Server returned HTTP response code: ${response.code} for URL: $url")
        }
        return response.body.byteStream()
    }

    override fun getErrorStream(): InputStream? =
        if (response.code >= HTTP_BAD_REQUEST) response.body.byteStream() else null

    override fun getContentLength(): Int {
        val length = contentLengthLong
        return if (length in 0L..Int.MAX_VALUE.toLong()) length.toInt() else -1
    }

    override fun getContentLengthLong(): Long = response.body.contentLength()

    override fun getContentType(): String? = response.header("Content-Type")

    override fun getResponseCode(): Int = response.code

    override fun getResponseMessage(): String = response.message

    override fun getHeaderField(name: String?): String? =
        if (name == null) statusLine() else response.header(name)

    override fun getHeaderField(n: Int): String? = when {
        n == 0 -> statusLine()
        n in 1..response.headers.size -> response.headers.value(n - 1)
        else -> null
    }

    override fun getHeaderFieldKey(n: Int): String? =
        if (n in 1..response.headers.size) response.headers.name(n - 1) else null

    override fun getHeaderFields(): Map<String, List<String>> = response.headers.toMultimap()

    private fun statusLine(): String = "HTTP/1.1 ${response.code} ${response.message}"

}

private object SsrfAddressValidator {

    private const val HASH_HEX_LENGTH = 16
    private val blockedLocalSuffixes = listOf(
        ".localhost",
        ".local",
        ".internal",
        ".lan",
        ".home.arpa",
        ".localdomain"
    )

    fun validateHostWithDns(host: String, resolver: (String) -> Array<InetAddress>): Pair<InetAddress?, String?> {
        val addresses = runCatching { resolver(host) }.getOrElse { ex ->
            return null to "DNS resolution failed for '$host': ${ex.message}"
        }
        if (addresses.isEmpty()) return null to "DNS returned no addresses for '$host'"

        for (address in addresses) {
            val unsafeReason = classifyUnsafeAddress(address)
            if (unsafeReason != null) {
                return null to "Host '$host' resolved to blocked address ${address.hostAddress} ($unsafeReason)"
            }
        }
        return addresses.first() to null
    }

    /**
     * Static host/literal validator used when `proxy != Proxy.NO_PROXY` so no local DNS query
     * leaks outside the configured proxy.
     */
    fun validateProxiedHost(rawHost: String): String? {
        val cleaned = rawHost.trim().removePrefix("[").removeSuffix("]").substringBefore('%')
            .trimEnd('.').lowercase(Locale.ROOT)
        if (cleaned.isEmpty()) return "Empty host in resource pack URL"

        if (InetAddresses.isInetAddress(cleaned)) {
            val addr = InetAddresses.forString(cleaned)
            val reason = classifyUnsafeAddress(addr)
            return reason?.let { "Proxied IP literal '$cleaned' is blocked ($it)" }
        }

        val isBlockedLocalName = cleaned == "localhost" ||
            '.' !in cleaned ||
            blockedLocalSuffixes.any { cleaned.endsWith(it) }
        if (isBlockedLocalName) return "Local or internal hostname '$cleaned' is blocked"

        val isNumericShorthand = cleaned.split('.').all { label ->
            label.isNotEmpty() && (label[0].isDigit() || label.startsWith("0x"))
        }
        return if (isNumericShorthand) "Non-canonical numeric host '$cleaned' is blocked" else null
    }

    @Throws(IOException::class)
    fun resolveRedirectUrl(baseUrl: URL, rawLocation: String): URL {
        val trimmed = rawLocation.trim()
        @Suppress("DEPRECATION")
        return runCatching { baseUrl.toURI().resolve(trimmed).toURL() }
            .recoverCatching { URL(baseUrl, trimmed) }
            .recoverCatching { URI(trimmed).toURL() }
            .getOrElse { ex ->
                OpSecCounters.increment(OpSecCounterKind.BLOCKED_SSRF_URLS)
                throw IOException("Invalid redirect Location '$rawLocation'", ex)
            }
    }

    fun buildPinnedHttpUrl(logicalUrl: URL, pinnedAddress: InetAddress): URL {
        val literalHost = if (pinnedAddress is Inet6Address) {
            "[${pinnedAddress.hostAddress}]"
        } else {
            pinnedAddress.hostAddress
        }
        @Suppress("DEPRECATION")
        return URL(logicalUrl.protocol, literalHost, logicalUrl.port, logicalUrl.file)
    }

    fun formatHostHeader(url: URL): String {
        val host = url.host
        return if (url.port != -1 && url.port != url.defaultPort) "$host:${url.port}" else host
    }

    fun sha256Prefix16(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(StandardCharsets.UTF_8))
        val sb = StringBuilder(HASH_HEX_LENGTH)
        for (i in 0 until HASH_HEX_LENGTH / 2) {
            val byteVal = digest[i].toInt() and 0xFF
            sb.append(Character.forDigit(byteVal ushr 4, 16))
            sb.append(Character.forDigit(byteVal and 0x0F, 16))
        }
        return sb.toString()
    }

    private fun classifyUnsafeAddress(address: InetAddress): String? {
        val standardFlag = when {
            address.isLoopbackAddress -> "loopback"
            address.isAnyLocalAddress -> "any-local"
            address.isLinkLocalAddress -> "link-local"
            address.isSiteLocalAddress -> "site-local"
            address.isMulticastAddress -> "multicast"
            else -> null
        }
        if (standardFlag != null) return standardFlag

        val bytes = address.address
        return when (bytes.size) {
            4 -> if (isUnsafeIpv4Bytes(bytes[0].toInt() and 0xFF, bytes[1].toInt() and 0xFF)) {
                "private-or-reserved-ipv4"
            } else {
                null
            }
            16 -> if (isUnsafeIpv6Bytes(bytes)) "private-or-mapped-ipv6" else null
            else -> "unknown-address-family"
        }
    }

    private fun isUnsafeIpv4Bytes(b0: Int, b1: Int): Boolean = when (b0) {
        0, 10, 127 -> true
        100 -> (b1 and 0xC0) == 64
        169 -> b1 == 254
        172 -> b1 in 16..31
        192 -> b1 == 168
        198 -> b1 == 18 || b1 == 19
        else -> b0 >= 224
    }

    private fun isUnsafeIpv6Bytes(bytes: ByteArray): Boolean {
        val b0 = bytes[0].toInt() and 0xFF
        val b1 = bytes[1].toInt() and 0xFF
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        if ((b0 and 0xFE) == 0xFC || (b0 == 0xFE && (b1 and 0xC0) == 0x80)) return true

        val isNat64Head = b0 == 0x00 && b1 == 0x64 && b2 == 0xFF && b3 == 0x9B
        val isNat64LocalUse = isNat64Head && bytes[4].toInt() == 0 && (bytes[5].toInt() and 0xFF) == 0x01
        if (isNat64LocalUse) return true

        if (b0 == 0x20 && b1 == 0x02 && isUnsafeIpv4Bytes(b2, b3)) return true

        return hasUnsafeTailIpv4(bytes, isNat64Head)
    }

    private fun hasUnsafeTailIpv4(bytes: ByteArray, isNat64Head: Boolean): Boolean {
        val isMapped = (0..9).all { bytes[it].toInt() == 0 } &&
            (10..11).all { (bytes[it].toInt() and 0xFF) == 0xFF }
        val isCompatible = (0..11).all { bytes[it].toInt() == 0 } && (12..15).any { bytes[it].toInt() != 0 }
        val isTranslated = (0..7).all { bytes[it].toInt() == 0 } &&
            (8..9).all { (bytes[it].toInt() and 0xFF) == 0xFF } &&
            (10..11).all { bytes[it].toInt() == 0 }
        val isNat64WellKnown = isNat64Head && (4..11).all { bytes[it].toInt() == 0 }
        val isEmbeddedPrefix = isMapped || isCompatible || isTranslated || isNat64WellKnown

        return isEmbeddedPrefix && isUnsafeIpv4Bytes(bytes[12].toInt() and 0xFF, bytes[13].toInt() and 0xFF)
    }

}
