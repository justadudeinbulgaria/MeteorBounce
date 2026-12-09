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

import io.netty.handler.proxy.HttpProxyHandler
import io.netty.handler.proxy.ProxyHandler
import io.netty.handler.proxy.Socks4ProxyHandler
import io.netty.handler.proxy.Socks5ProxyHandler
import net.ccbluex.liquidbounce.api.thirdparty.IpInfoApi
import net.ccbluex.liquidbounce.config.gson.stategies.ProtocolExclude
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ProxySessionSnapshot
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import java.util.UUID

private const val MIN_PROXY_PORT = 1
private const val MAX_PROXY_PORT = 65535
private const val HANDLER_CONNECT_TIMEOUT_MS = 10_000L

/**
 * Serializable proxy configuration supporting HTTP, SOCKS4, and SOCKS5 tunnels.
 *
 * Credentials are redacted from [toString] and excluded from interop/WebSocket
 * serialization via [ProtocolExclude].
 */
@Suppress("LongParameterList")
data class Proxy(
    val host: String,
    val port: Int,
    @field:ProtocolExclude
    val credentials: Credentials? = null,
    val type: Type = Type.SOCKS5,
    var forwardAuthentication: Boolean = false,
    var resolveDnsRemotely: Boolean? = type != Type.SOCKS4,
    var ipInfo: IpInfoApi.IpData? = null,
    var lastPingMs: Long? = null,
    var favorite: Boolean = false,
    var uid: String? = null,
) {

    enum class Type {
        HTTP,
        SOCKS4,
        SOCKS5,
    }

    /**
     * Guards against legacy Gson configs where `type` may deserialize as null.
     */
    @Suppress("USELESS_ELVIS")
    val effectiveType: Type
        get() = type ?: Type.SOCKS5

    val isConfigured: Boolean
        get() = host.isNotBlank() && port in MIN_PROXY_PORT..MAX_PROXY_PORT

    /**
     * SOCKS4 requires IPv4 addresses and does not support remote domain resolution.
     * Legacy Gson configs without `resolveDnsRemotely` deserialize as `null` and default
     * to `true` for non-SOCKS4 proxies.
     */
    val effectiveResolveDnsRemotely: Boolean
        get() = (resolveDnsRemotely ?: true) && effectiveType != Type.SOCKS4

    val address: InetSocketAddress
        get() = InetSocketAddress(host, port)

    /**
     * Creates a Netty [ProxyHandler] with an explicit connect timeout so dead proxies
     * fail cleanly rather than hanging indefinitely.
     */
    fun handler(): ProxyHandler {
        val creds = credentials
        val handler: ProxyHandler = when (effectiveType) {
            Type.HTTP -> if (creds == null) {
                HttpProxyHandler(address)
            } else {
                HttpProxyHandler(address, creds.username, creds.password)
            }
            Type.SOCKS4 -> if (creds == null) {
                Socks4ProxyHandler(address)
            } else {
                Socks4ProxyHandler(address, creds.username)
            }
            Type.SOCKS5 -> if (creds == null) {
                Socks5ProxyHandler(address)
            } else {
                Socks5ProxyHandler(address, creds.username, creds.password)
            }
        }
        handler.setConnectTimeoutMillis(HANDLER_CONNECT_TIMEOUT_MS)
        return handler
    }

    /**
     * Converts this proxy into a [java.net.Proxy] for HTTP/HTTPS and opt-in auth requests.
     */
    fun toJavaProxy(): java.net.Proxy {
        if (!isConfigured) {
            return java.net.Proxy.NO_PROXY
        }
        val javaType = when (effectiveType) {
            Type.HTTP -> java.net.Proxy.Type.HTTP
            Type.SOCKS4, Type.SOCKS5 -> java.net.Proxy.Type.SOCKS
        }
        return java.net.Proxy(javaType, address)
    }

    /**
     * Converts this proxy into a [java.net.Proxy] safe for Java's HTTP/OkHttp stack.
     *
     * Returns `null` for unconfigured proxies, `SOCKS4`, and authenticated `SOCKS5`,
     * because `java.net.SocksSocketImpl` cannot tunnel `SOCKS4` or scoped `SOCKS5`
     * credentials without mutating global [java.net.Authenticator].
     */
    fun toJavaProxyForHttp(): java.net.Proxy? {
        if (!isConfigured) {
            return null
        }
        return when (effectiveType) {
            Type.HTTP -> java.net.Proxy(java.net.Proxy.Type.HTTP, address)
            Type.SOCKS4 -> null
            Type.SOCKS5 -> if (credentials != null) {
                null
            } else {
                java.net.Proxy(java.net.Proxy.Type.SOCKS, address)
            }
        }
    }

    /**
     * Stable endpoint identity check ignoring mutable metadata (`lastPingMs`, `ipInfo`, `favorite`).
     */
    fun matchesEndpoint(other: Proxy): Boolean =
        effectiveType == other.effectiveType &&
            host.trim().equals(other.host.trim(), ignoreCase = true) &&
            port == other.port &&
            credentials?.username == other.credentials?.username

    /**
     * Stable identity comparison matching [uid] when both entries carry one, otherwise
     * falling back to [matchesEndpoint].
     */
    fun sameIdentityAs(other: Proxy): Boolean {
        if (this === other) {
            return true
        }
        if (!isConfigured || !other.isConfigured) {
            return false
        }
        val thisUid = uid
        val otherUid = other.uid
        if (!thisUid.isNullOrBlank() && !otherUid.isNullOrBlank()) {
            return thisUid == otherUid
        }
        return matchesEndpoint(other)
    }

    /**
     * Ensures this entry has a stable opaque [uid] and returns it.
     */
    fun ensureUid(): String {
        val existing = uid
        if (!existing.isNullOrBlank()) {
            return existing
        }
        return UUID.randomUUID().toString().also { uid = it }
    }

    /**
     * Builds a scoped `Proxy-Authorization: Basic ...` header value for authenticated HTTP proxies.
     * Returns `null` for unauthenticated or SOCKS proxies.
     */
    fun httpProxyAuthorizationHeader(): String? {
        if (effectiveType != Type.HTTP) {
            return null
        }
        val creds = credentials ?: return null
        val raw = "${creds.username}:${creds.password}".toByteArray(StandardCharsets.UTF_8)
        return "Basic ${Base64.getEncoder().encodeToString(raw)}"
    }

    /**
     * Produces a credential-free [ProxySessionSnapshot] for HUD, OpSec, and MCP telemetry.
     */
    @JvmOverloads
    fun toSessionSnapshot(
        bypassed: Boolean = false,
        bypassReason: String? = null,
    ): ProxySessionSnapshot {
        if (!isConfigured) {
            return ProxySessionSnapshot(
                active = false,
                bypassed = bypassed,
                bypassReason = bypassReason,
            )
        }
        return ProxySessionSnapshot(
            active = !bypassed,
            bypassed = bypassed,
            bypassReason = if (bypassed) bypassReason else null,
            type = effectiveType.name,
            host = host,
            port = port,
            remoteDns = !bypassed && effectiveResolveDnsRemotely,
            forwardAuthentication = !bypassed && forwardAuthentication,
            country = ipInfo?.country,
            pingMs = lastPingMs,
        )
    }

    override fun toString(): String =
        "Proxy(type=$effectiveType, host=$host, port=$port, hasCredentials=${credentials != null}, " +
            "resolveDnsRemotely=$effectiveResolveDnsRemotely, forwardAuthentication=$forwardAuthentication, " +
            "favorite=$favorite)"

    data class Credentials(
        val username: String,
        @field:ProtocolExclude
        val password: String,
    ) {
        override fun toString(): String = "Credentials([REDACTED])"
    }

    @Suppress("TooManyFunctions")
    companion object {

        @JvmField
        val NONE = Proxy(
            host = "",
            port = 0,
            credentials = null,
            type = Type.SOCKS5,
            resolveDnsRemotely = false,
        )

        /**
         * Parses a proxy string into a [Proxy].
         *
         * Supported schemes: `socks4://`, `socks5://`, `socks5h://`, `http://`, `https://`
         * (defaulting to `SOCKS5` when omitted).
         *
         * Supported endpoint/credential formats:
         * - `host:port`
         * - `[ipv6]:port`
         * - `user:pass@host:port` / `user:pass@[ipv6]:port` / `user@host:port` (SOCKS4)
         * - `host:port:user:pass` / `[ipv6]:port:user:pass`
         * - `user:pass:host:port` / `user:pass:[ipv6]:port`
         */
        @JvmStatic
        fun parse(text: String): Proxy {
            val trimmed = text.trim()
            require(trimmed.isNotEmpty()) { "Proxy string cannot be empty" }

            val (proxyType, body) = splitScheme(trimmed)
            val cleanedBody = body.trimEnd('/')
            require(cleanedBody.isNotEmpty()) { "Proxy host and port are missing" }

            val parsed = parseEndpointAndCredentials(cleanedBody, proxyType)
            validateHostAndPort(parsed.host, parsed.port)

            return Proxy(
                host = parsed.host,
                port = parsed.port,
                credentials = parsed.credentials,
                type = proxyType,
                resolveDnsRemotely = proxyType != Type.SOCKS4,
            )
        }

        private fun splitScheme(input: String): Pair<Type, String> {
            val schemeSeparator = input.indexOf("://")
            if (schemeSeparator < 0) {
                return Type.SOCKS5 to input
            }

            val scheme = input.substring(0, schemeSeparator).lowercase(Locale.ROOT)
            val rest = input.substring(schemeSeparator + 3)
            val type = when (scheme) {
                "socks4" -> Type.SOCKS4
                "socks5", "socks5h" -> Type.SOCKS5
                "http", "https" -> Type.HTTP
                else -> throw IllegalArgumentException("Unsupported proxy scheme")
            }
            return type to rest
        }

        private data class ParsedEndpoint(
            val host: String,
            val port: Int,
            val credentials: Credentials?,
        )

        private fun parseEndpointAndCredentials(body: String, proxyType: Type): ParsedEndpoint {
            val atIndex = body.lastIndexOf('@')
            if (atIndex >= 0) {
                return parseAtSeparated(body.substring(0, atIndex), body.substring(atIndex + 1), proxyType)
            }

            if (body.startsWith("[")) {
                return parseBracketedHostFirst(body, proxyType)
            }

            val bracketIndex = body.indexOf('[')
            if (bracketIndex > 0) {
                return parseUserPassBeforeBracketedHost(body, bracketIndex, proxyType)
            }

            if (body.count { it == ':' } == 3) {
                return parseFourPartColon(body, proxyType)
            }

            val (host, port) = splitHostPort(body)
            return ParsedEndpoint(host, port, null)
        }

        private fun parseAtSeparated(
            userInfo: String,
            authority: String,
            proxyType: Type,
        ): ParsedEndpoint {
            val (host, port) = splitHostPort(authority)
            val colonIdx = userInfo.indexOf(':')
            val creds = if (colonIdx >= 0) {
                credentials(userInfo.substring(0, colonIdx), userInfo.substring(colonIdx + 1), proxyType)
            } else {
                credentials(userInfo, "", proxyType)
            }
            return ParsedEndpoint(host, port, creds)
        }

        private fun parseBracketedHostFirst(body: String, proxyType: Type): ParsedEndpoint {
            val closeBracket = body.indexOf(']')
            require(closeBracket > 1) { "Invalid IPv6 proxy address: missing closing ']'" }

            val host = body.substring(1, closeBracket)
            val afterBracket = body.substring(closeBracket + 1)
            require(afterBracket.startsWith(":")) { "Invalid IPv6 proxy address: missing ':port'" }

            val remainder = afterBracket.substring(1)
            val parts = remainder.split(":", limit = 3)
            val port = parsePort(parts[0])
            val creds = when (parts.size) {
                1 -> null
                3 -> credentials(parts[1], parts[2], proxyType)
                else -> throw IllegalArgumentException("Invalid proxy credentials after IPv6 endpoint")
            }
            return ParsedEndpoint(host, port, creds)
        }

        private fun parseUserPassBeforeBracketedHost(
            body: String,
            bracketIndex: Int,
            proxyType: Type,
        ): ParsedEndpoint {
            require(body[bracketIndex - 1] == ':') { "Invalid proxy format before IPv6 host" }
            val userPass = body.substring(0, bracketIndex - 1)
            val colonIdx = userPass.indexOf(':')
            require(colonIdx > 0) { "Invalid credentials format before IPv6 host" }

            val (host, port) = splitHostPort(body.substring(bracketIndex))
            val creds = credentials(userPass.substring(0, colonIdx), userPass.substring(colonIdx + 1), proxyType)
            return ParsedEndpoint(host, port, creds)
        }

        private fun parseFourPartColon(body: String, proxyType: Type): ParsedEndpoint {
            val parts = body.split(":", limit = 4)
            return when {
                parts[0].isNotBlank() && parts[1].isValidPort() -> ParsedEndpoint(
                    host = parts[0],
                    port = parts[1].toInt(),
                    credentials = credentials(parts[2], parts[3], proxyType),
                )
                parts[0].isNotBlank() && parts[1].isNotBlank() && parts[2].isNotBlank() && parts[3].isValidPort() -> ParsedEndpoint(
                    host = parts[2],
                    port = parts[3].toInt(),
                    credentials = credentials(parts[0], parts[1], proxyType),
                )
                else -> throw IllegalArgumentException("Invalid proxy format: expected host:port:user:pass or [ipv6]:port")
            }
        }

        private fun splitHostPort(authority: String): Pair<String, Int> {
            val trimmed = authority.trim()
            if (trimmed.startsWith("[")) {
                val closeBracket = trimmed.indexOf(']')
                require(closeBracket > 1) { "Invalid IPv6 proxy address: missing closing ']'" }
                val host = trimmed.substring(1, closeBracket)
                val portPart = trimmed.substring(closeBracket + 1)
                require(portPart.startsWith(":")) { "Invalid IPv6 proxy address: missing ':port'" }
                return host to parsePort(portPart.substring(1))
            }

            val colonIndex = trimmed.indexOf(':')
            require(colonIndex > 0 && trimmed.indexOf(':', colonIndex + 1) < 0) {
                "Invalid proxy format: expected host:port (wrap IPv6 addresses in brackets)"
            }
            val host = trimmed.substring(0, colonIndex).trim()
            val port = parsePort(trimmed.substring(colonIndex + 1))
            return host to port
        }

        private fun parsePort(rawPort: String): Int {
            val port = rawPort.trim().toIntOrNull()
                ?: throw IllegalArgumentException("Invalid proxy port")
            require(port in MIN_PROXY_PORT..MAX_PROXY_PORT) {
                "Proxy port out of range (1..65535)"
            }
            return port
        }

        private fun validateHostAndPort(host: String, port: Int) {
            require(host.isNotBlank()) { "Proxy host cannot be blank" }
            require(!host.any(Char::isWhitespace)) { "Proxy host cannot contain whitespace" }
            require(port in MIN_PROXY_PORT..MAX_PROXY_PORT) {
                "Proxy port out of range (1..65535)"
            }
        }

        private fun String.isValidPort(): Boolean {
            val port = trim().toIntOrNull() ?: return false
            return port in MIN_PROXY_PORT..MAX_PROXY_PORT
        }

        @JvmStatic
        @JvmOverloads
        fun credentials(username: String, password: String, type: Type = Type.SOCKS5): Credentials? {
            if (type == Type.SOCKS4) {
                return if (username.isBlank()) null else Credentials(username, password)
            }
            return if (username.isBlank() || password.isBlank()) {
                null
            } else {
                Credentials(username, password)
            }
        }
    }

}
