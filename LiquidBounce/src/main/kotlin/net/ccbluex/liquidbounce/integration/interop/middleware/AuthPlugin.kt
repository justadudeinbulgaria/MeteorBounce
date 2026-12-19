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
package net.ccbluex.liquidbounce.integration.interop.middleware

import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.response.respondText
import io.ktor.server.websocket.WebSocketServerSession
import net.ccbluex.liquidbounce.integration.interop.mcp.McpInteropServer
import net.ccbluex.liquidbounce.integration.interop.mcp.redactAuthCodeInUrl
import net.ccbluex.liquidbounce.integration.interop.unauthorized
import net.ccbluex.liquidbounce.integration.theme.ThemeManager
import net.ccbluex.liquidbounce.utils.client.logger

object AuthConfig {
    const val AUTH_COOKIE_NAME = "lb_auth"
    const val AUTH_CODE_PARAM = "lb_code"
}

class AuthPluginConfig {
    var authCode: String? = null
    var mcpAuthToken: String? = null
}

val AuthPlugin = createApplicationPlugin(name = "AuthPlugin", createConfiguration = ::AuthPluginConfig) {

    onCall { call ->
        val code = pluginConfig.authCode ?: return@onCall
        val mcpToken = pluginConfig.mcpAuthToken?.takeIf { it.isNotBlank() }

        if (isCallAuthorized(call, code, mcpToken)) {
            return@onCall
        }

        if (isMcpOnlyRoute(call.request.local.uri) && McpInteropServer.isEndpointDisabled()) {
            call.respondText(
                text = McpInteropServer.DISABLED_ERROR_JSON,
                contentType = ContentType.Application.Json,
                status = HttpStatusCode.Forbidden,
            )
            return@onCall
        }

        logger.warn(
            "[Interop] Unauthenticated request to ${call.request.local.method.value} " +
                redactAuthCodeInUrl(call.request.local.uri),
        )
        call.unauthorized("Authentication required")
    }

    onCallRespond { call, _ ->
        val code = pluginConfig.authCode ?: return@onCallRespond

        val codeParam = call.request.queryParameters[AuthConfig.AUTH_CODE_PARAM]
        if (codeParam != null && codeParam == code) {
            call.response.cookies.append(
                Cookie(AuthConfig.AUTH_COOKIE_NAME, code, httpOnly = true, path = "/")
            )
        }
    }
}

private fun isCallAuthorized(call: ApplicationCall, code: String, mcpToken: String?): Boolean {
    val codeParam = call.request.queryParameters[AuthConfig.AUTH_CODE_PARAM]
    return (codeParam != null && codeParam == code) ||
        isAuthenticated(call, code) ||
        isMcpTokenAuthenticated(call, mcpToken) ||
        isSplitPeerRoute(call.request.local.uri) ||
        isTrustedExternalThemeCall(call)
}

private fun isAuthenticated(call: ApplicationCall, authCode: String): Boolean {
    if (call.request.cookies[AuthConfig.AUTH_COOKIE_NAME] == authCode) {
        return true
    }

    val authHeader = call.request.headers["Authorization"]
    if (authHeader != null) {
        if (authHeader == authCode) return true
        if (authHeader.startsWith("Bearer ", ignoreCase = true) &&
            authHeader.substring(7).trim() == authCode
        ) {
            return true
        }
    }

    val customHeader = call.request.headers["X-Auth-Code"]
    if (customHeader != null && customHeader == authCode) {
        return true
    }

    return false
}

fun isWebSocketAuthenticated(session: WebSocketServerSession, authCode: String): Boolean {
    return isAuthenticated(session.call, authCode) || isTrustedExternalThemeCall(session.call)
}

internal fun isMcpOnlyRoute(uri: String): Boolean =
    uri.substringBefore('?').substringBefore('#').trimEnd('/').equals("/mcp", ignoreCase = true)

internal fun isSplitPeerRoute(uri: String): Boolean {
    val rawPath = uri.substringBefore('?').substringBefore('#')
    if (rawPath.contains('%') || rawPath.contains("..") || rawPath.contains('\\')) {
        return false
    }
    return rawPath == "/split-peer" || rawPath.startsWith("/split-peer/")
}

private fun isMcpTokenAuthenticated(call: ApplicationCall, mcpToken: String?): Boolean {
    if (mcpToken.isNullOrBlank() || !isMcpOnlyRoute(call.request.local.uri)) {
        return false
    }

    val authHeader = call.request.headers["Authorization"]
    if (authHeader != null &&
        authHeader.startsWith("Bearer ", ignoreCase = true) &&
        authHeader.substring(7).trim() == mcpToken
    ) {
        return true
    }

    val customHeader = call.request.headers["X-Auth-Code"]
    return customHeader != null && customHeader == mcpToken
}

/**
 * Route segments never served without the auth code, even to the active remote theme: they run
 * client commands (and through `.script`, arbitrary code), open files, read the clipboard, expose or
 * change the account session, send chat as the player, install/remove companion mods or client
 * updates, or quit the game.
 */
private val SENSITIVE_SEGMENTS = setOf(
    "command", "exit", "browse", "browsepath", "filedialog", "clipboard",
    "session", "login", "logout", "cracked", "chat", "mcp", "update",
    "companions", "anticheat", "autoconfig", "split"
)

internal fun isSensitiveInteropUri(uri: String): Boolean {
    val rawPath = uri.substringBefore('?').substringBefore('#')
    for (segment in rawPath.split('/')) {
        val decoded = decodePercentSegment(segment) ?: return true
        if (decoded == "." || decoded == ".." || decoded.contains('/') || decoded.contains('\\')) {
            return true
        }
        if (decoded.lowercase() in SENSITIVE_SEGMENTS) {
            return true
        }
    }
    return false
}

private fun decodePercentSegment(segment: String): String? {
    if (!segment.contains('%')) return segment
    val bytes = ByteArray(segment.length)
    var outIdx = 0
    var i = 0
    while (i < segment.length) {
        val c = segment[i]
        if (c == '%') {
            if (i + 2 >= segment.length) return null
            val hi = Character.digit(segment[i + 1], 16)
            val lo = Character.digit(segment[i + 2], 16)
            if (hi < 0 || lo < 0) return null
            bytes[outIdx++] = ((hi shl 4) or lo).toByte()
            i += 3
        } else {
            val encoded = c.toString().toByteArray(Charsets.UTF_8)
            encoded.copyInto(bytes, outIdx)
            outIdx += encoded.size
            i++
        }
    }
    return String(bytes, 0, outIdx, Charsets.UTF_8)
}

/**
 * Remote themes don't receive the auth code, so their requests are let through only when they come
 * from that theme's own web origin and don't target a sensitive route. Previously any request was let
 * through while a remote theme was active, so any web page could drive the client.
 */
private fun isTrustedExternalThemeCall(call: ApplicationCall): Boolean {
    val requestOrigin = call.request.headers["Origin"] ?: return false
    if (isSensitiveInteropUri(call.request.local.uri)) return false
    val themeOrigin = ThemeManager.externalThemeOrigin ?: return false
    return requestOrigin.equals(themeOrigin, ignoreCase = true)
}
