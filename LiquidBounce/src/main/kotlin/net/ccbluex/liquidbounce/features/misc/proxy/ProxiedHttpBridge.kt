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

import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.ProtocolException
import java.net.URL
import java.util.Collections
import java.util.concurrent.TimeUnit

private const val MAX_IDLE_CONNECTIONS = 8
private const val KEEP_ALIVE_DURATION_MINUTES = 2L
private const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000L
private const val DEFAULT_READ_TIMEOUT_MS = 30_000L
private const val PROXY_AUTH_HEADER = "Proxy-Authorization"

/**
 * Shared OkHttp-backed bridge for routing HTTP/HTTPS requests through a [Proxy] safely.
 *
 * Key security and resource guarantees:
 * - Holds a single shared base [OkHttpClient] (reusing its dispatcher and connection pool across
 *   geo lookups, resource pack downloads, and opt-in auth forwarding).
 * - Supplies `Proxy-Authorization` ONLY via OkHttp's `proxyAuthenticator` on HTTP proxy
 *   `CONNECT`/407 hops — NEVER placing `Proxy-Authorization` on origin requests, HTTPS tunnel
 *   payloads, or cross-origin redirects.
 * - Refuses to forward `Proxy-Authorization` to an HTTPS origin that responds with HTTP 407
 *   inside an established TLS tunnel.
 */
object ProxiedHttpBridge {

    private val baseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(
                ConnectionPool(
                    MAX_IDLE_CONNECTIONS,
                    KEEP_ALIVE_DURATION_MINUTES,
                    TimeUnit.MINUTES,
                )
            )
            .build()
    }

    /**
     * Derives a scoped [OkHttpClient] from the shared base client for [proxy].
     *
     * Throws [IllegalArgumentException] if [proxy] is unsupported by the Java/OkHttp HTTP stack
     * (`SOCKS4`, authenticated `SOCKS5`, or unconfigured).
     */
    @JvmStatic
    @JvmOverloads
    fun buildClient(
        proxy: Proxy,
        timeoutSeconds: Long = 10L,
        followRedirects: Boolean = false,
    ): OkHttpClient {
        val timeoutMs = TimeUnit.SECONDS.toMillis(timeoutSeconds.coerceAtLeast(1L))
        return buildClientMillis(
            proxy = proxy,
            connectTimeoutMs = timeoutMs,
            readTimeoutMs = timeoutMs,
            followRedirects = followRedirects,
        )
    }

    internal fun buildClientMillis(
        proxy: Proxy,
        connectTimeoutMs: Long,
        readTimeoutMs: Long,
        followRedirects: Boolean,
    ): OkHttpClient {
        val javaProxy = proxy.toJavaProxyForHttp()
            ?: throw IllegalArgumentException(
                "Proxy type ${proxy.effectiveType} is not supported for HTTP bridge"
            )

        val authHeader = proxy.httpProxyAuthorizationHeader()
        val authenticator: Authenticator = if (authHeader != null) {
            BasicProxyAuthenticator(authHeader)
        } else {
            Authenticator.NONE
        }

        return baseClient.newBuilder()
            .proxy(javaProxy)
            .proxyAuthenticator(authenticator)
            .followRedirects(followRedirects)
            .followSslRedirects(followRedirects)
            .connectTimeout(connectTimeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            .build()
    }

    /**
     * Fails closed if [proxy] requests Mojang auth forwarding (`forwardAuthentication = true`)
     * using a proxy type unsupported by Java/OkHttp HTTP tunneling (`SOCKS4` or authenticated `SOCKS5`).
     */
    @JvmStatic
    @Throws(IOException::class)
    fun ensureAuthForwardingSupported(proxy: Proxy) {
        if (proxy.forwardAuthentication && proxy.toJavaProxyForHttp() == null) {
            throw IOException(
                "Split/Proxy fail-closed: Proxy type ${proxy.effectiveType} does not support HTTPS Mojang " +
                    "authentication forwarding (fail-closed) for /session/minecraft/join. " +
                    "Use an HTTP proxy, unauthenticated SOCKS5, or disable forwardAuthentication."
            )
        }
    }

    /**
     * Opens an [HttpURLConnection] backed by [OkHttpClient] so callers like authlib
     * `MinecraftClient`, `HttpUtil.downloadFile`, and `OpSecResourcePackGuard` can route over
     * authenticated HTTP/HTTPS or unauthenticated SOCKS5 proxies without ever attaching
     * `Proxy-Authorization` as an origin request header.
     */
    @JvmStatic
    @Throws(IOException::class)
    fun openProxiedUrlConnection(url: URL, proxy: Proxy): HttpURLConnection {
        if (proxy.toJavaProxyForHttp() == null) {
            throw IOException(
                "Proxy type ${proxy.effectiveType} is not supported for proxied HTTP URLConnection"
            )
        }
        return OkHttpUrlConnectionAdapter(url, proxy)
    }

}

/**
 * Value-equal [Authenticator] that injects `Proxy-Authorization` ONLY on legitimate HTTP proxy
 * 407/CONNECT challenges and never on origin HTTPS requests or repeated failed auth attempts.
 */
private class BasicProxyAuthenticator(
    private val headerValue: String,
) : Authenticator {

    override fun authenticate(route: Route?, response: Response): Request? {
        val isHttpProxyChallenge =
            route?.proxy?.type() == java.net.Proxy.Type.HTTP &&
                response.code == HttpURLConnection.HTTP_PROXY_AUTH
        val isForbiddenHttpsOriginChallenge =
            response.request.isHttps && !response.request.method.equals("CONNECT", ignoreCase = true)
        if (!isHttpProxyChallenge || isForbiddenHttpsOriginChallenge || response.request.header(PROXY_AUTH_HEADER) != null) {
            return null
        }
        return response.request.newBuilder()
            .header(PROXY_AUTH_HEADER, headerValue)
            .build()
    }

    override fun equals(other: Any?): Boolean =
        this === other || (other is BasicProxyAuthenticator && headerValue == other.headerValue)

    override fun hashCode(): Int = headerValue.hashCode()

    override fun toString(): String = "BasicProxyAuthenticator([REDACTED])"

}

/**
 * Lazy-executing [HttpURLConnection] backed by [ProxiedHttpBridge].
 *
 * Buffers request headers and optional POST/PUT output body until [connect], [getResponseCode],
 * [getInputStream], or header inspection triggers a single OkHttp call.
 */
@Suppress("TooManyFunctions")
private class OkHttpUrlConnectionAdapter(
    targetUrl: URL,
    private val proxyConfig: Proxy,
) : HttpURLConnection(targetUrl) {

    private val requestHeaders = mutableListOf<Pair<String, String>>()
    private var requestBodyBuffer: ByteArrayOutputStream? = null
    private var activeCall: Call? = null
    private var executedResponse: Response? = null
    private var responseInputStream: InputStream? = null

    @Throws(IOException::class)
    override fun connect() {
        executeIfNeeded()
    }

    override fun disconnect() {
        synchronized(this) {
            runCatching { activeCall?.cancel() }
            runCatching { executedResponse?.close() }
            activeCall = null
            executedResponse = null
            responseInputStream = null
        }
    }

    override fun usingProxy(): Boolean = true

    override fun setRequestProperty(key: String, value: String?) {
        if (key.equals(PROXY_AUTH_HEADER, ignoreCase = true)) {
            return
        }
        synchronized(this) {
            requestHeaders.removeAll { it.first.equals(key, ignoreCase = true) }
            if (value != null) {
                requestHeaders.add(key to value)
            }
        }
    }

    override fun addRequestProperty(key: String, value: String?) {
        if (value == null || key.equals(PROXY_AUTH_HEADER, ignoreCase = true)) {
            return
        }
        synchronized(this) {
            requestHeaders.add(key to value)
        }
    }

    override fun getRequestProperty(key: String?): String? {
        if (key == null) {
            return null
        }
        synchronized(this) {
            return requestHeaders.lastOrNull { it.first.equals(key, ignoreCase = true) }?.second
        }
    }

    override fun getRequestProperties(): Map<String, List<String>> {
        synchronized(this) {
            val grouped = LinkedHashMap<String, MutableList<String>>()
            for ((k, v) in requestHeaders) {
                grouped.computeIfAbsent(k) { mutableListOf() }.add(v)
            }
            val unmodifiable = LinkedHashMap<String, List<String>>(grouped.size)
            for ((k, v) in grouped) {
                unmodifiable[k] = Collections.unmodifiableList(ArrayList(v))
            }
            return Collections.unmodifiableMap(unmodifiable)
        }
    }

    @Throws(IOException::class)
    override fun getOutputStream(): OutputStream {
        synchronized(this) {
            if (!doOutput) {
                throw ProtocolException("cannot write to a URLConnection if doOutput=false - call setDoOutput(true)")
            }
            if (executedResponse != null) {
                throw ProtocolException("cannot write output after reading input")
            }
            if (method == "GET") {
                method = "POST"
            }
            return requestBodyBuffer ?: ByteArrayOutputStream().also { requestBodyBuffer = it }
        }
    }

    @Throws(IOException::class)
    override fun getResponseCode(): Int = executeIfNeeded().code

    @Throws(IOException::class)
    override fun getResponseMessage(): String = executeIfNeeded().message

    @Throws(IOException::class)
    override fun getInputStream(): InputStream {
        val resp = executeIfNeeded()
        if (resp.code == HTTP_NOT_FOUND || resp.code == HTTP_GONE) {
            throw FileNotFoundException(url.toString())
        }
        if (resp.code >= HTTP_BAD_REQUEST) {
            throw IOException("Server returned HTTP response code: ${resp.code} for URL: $url")
        }
        return synchronized(this) {
            responseInputStream ?: ClosingResponseInputStream(resp).also { responseInputStream = it }
        }
    }

    override fun getErrorStream(): InputStream? {
        val resp = synchronized(this) { executedResponse } ?: return null
        if (resp.code < HTTP_BAD_REQUEST) {
            return null
        }
        return synchronized(this) {
            responseInputStream ?: ClosingResponseInputStream(resp).also { responseInputStream = it }
        }
    }

    override fun getContentLength(): Int {
        val length = contentLengthLong
        return if (length in 0L..Int.MAX_VALUE.toLong()) length.toInt() else -1
    }

    override fun getContentLengthLong(): Long = runCatching {
        executeIfNeeded().body.contentLength()
    }.getOrDefault(-1L)

    override fun getContentType(): String? = getHeaderField("Content-Type")

    override fun getHeaderField(name: String?): String? = runCatching {
        val resp = executeIfNeeded()
        if (name == null) statusLine(resp) else resp.header(name)
    }.getOrNull()

    override fun getHeaderField(n: Int): String? = runCatching {
        val resp = executeIfNeeded()
        when {
            n == 0 -> statusLine(resp)
            n in 1..resp.headers.size -> resp.headers.value(n - 1)
            else -> null
        }
    }.getOrNull()

    override fun getHeaderFieldKey(n: Int): String? = runCatching {
        val resp = executeIfNeeded()
        if (n in 1..resp.headers.size) resp.headers.name(n - 1) else null
    }.getOrNull()

    override fun getHeaderFields(): Map<String, List<String>> = runCatching {
        executeIfNeeded().headers.toMultimap()
    }.getOrDefault(Collections.emptyMap())

    @Throws(IOException::class)
    private fun executeIfNeeded(): Response {
        synchronized(this) {
            executedResponse?.let { return it }

            val connectMs = if (connectTimeout > 0) connectTimeout.toLong() else DEFAULT_CONNECT_TIMEOUT_MS
            val readMs = if (readTimeout > 0) readTimeout.toLong() else DEFAULT_READ_TIMEOUT_MS
            val client = ProxiedHttpBridge.buildClientMillis(
                proxy = proxyConfig,
                connectTimeoutMs = connectMs,
                readTimeoutMs = readMs,
                followRedirects = instanceFollowRedirects,
            )

            val requestBody = buildRequestBody()
            val requestBuilder = Request.Builder().url(url)
            for ((key, value) in requestHeaders) {
                if (key.equals(PROXY_AUTH_HEADER, ignoreCase = true)) {
                    continue
                }
                if (requestBody != null && key.equals("Content-Length", ignoreCase = true)) {
                    continue
                }
                requestBuilder.addHeader(key, value)
            }
            requestBuilder.method(method, requestBody)

            val call = client.newCall(requestBuilder.build())
            activeCall = call
            val response = call.execute()
            executedResponse = response
            connected = true
            responseCode = response.code
            responseMessage = response.message
            return response
        }
    }

    private fun buildRequestBody(): RequestBody? {
        val contentType = requestHeaders
            .lastOrNull { it.first.equals("Content-Type", ignoreCase = true) }
            ?.second
            ?.toMediaTypeOrNull()

        val buffered = requestBodyBuffer
        return when {
            buffered != null -> buffered.toByteArray().toRequestBody(contentType)
            methodRequiresBody(method) || (doOutput && methodPermitsBody(method)) ->
                ByteArray(0).toRequestBody(contentType)
            else -> null
        }
    }

    private fun methodRequiresBody(httpMethod: String): Boolean =
        httpMethod == "POST" || httpMethod == "PUT" || httpMethod == "PATCH" ||
            httpMethod == "PROPPATCH" || httpMethod == "REPORT"

    private fun methodPermitsBody(httpMethod: String): Boolean =
        httpMethod != "GET" && httpMethod != "HEAD"

    private fun statusLine(response: Response): String = "HTTP/1.1 ${response.code} ${response.message}"

}

private class ClosingResponseInputStream(
    private val response: Response,
) : FilterInputStream(response.body.byteStream()) {

    override fun close() {
        try {
            super.close()
        } finally {
            response.close()
        }
    }

}
