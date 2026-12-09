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

package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.features.misc.proxy.Proxy
import net.ccbluex.liquidbounce.features.misc.proxy.ProxyCheckResultEvent
import net.ccbluex.liquidbounce.features.misc.proxy.ProxyManager
import net.ccbluex.liquidbounce.integration.interop.forbidden
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc

private const val MIN_PORT = 1
private const val MAX_PORT = 65535

/**
 * Serializes a [Proxy] into a credential-safe JSON representation.
 * Raw passwords are NEVER emitted over REST or WebSocket.
 */
internal fun Proxy.toRestJson(
    id: Int,
    includeUsername: Boolean = false,
    includeSessionState: Boolean = false,
): JsonObject = JsonObject().apply {
    addProperty("id", id)
    addProperty("host", host)
    addProperty("port", port)
    addProperty("type", effectiveType.name)
    addProperty("hasCredentials", credentials != null)
    if (includeUsername && credentials != null) {
        addProperty("username", credentials.username)
    }
    addProperty("forwardAuthentication", forwardAuthentication)
    addProperty("resolveDnsRemotely", effectiveResolveDnsRemotely)
    lastPingMs?.let { addProperty("lastPingMs", it) }
    addProperty("favorite", favorite)
    ipInfo?.let { add("ipInfo", interopGson.toJsonTree(it)) }

    if (includeSessionState) {
        val snapshot = ProxyManager.sessionSnapshot()
        addProperty("bypassed", snapshot.bypassed)
        snapshot.bypassReason?.let { addProperty("bypassReason", it) }
    }
}

private fun proxySettingsJson(): JsonObject = JsonObject().apply {
    addProperty("proxyServerListPings", ProxyManager.proxyServerListPings)
    addProperty("allowDirectBedrockBypass", ProxyManager.allowDirectBedrockBypass)
    addProperty("lookupIpInfo", ProxyManager.lookupIpInfo)
    addProperty("probeTarget", ProxyManager.probeTarget)
    addProperty("effectiveProbeTarget", ProxyManager.resolveProbeTarget().toString())
}

// GET /api/v1/client/proxy
private fun Route.getProxyInfo() = get {
    val active = ProxyManager.currentProxy
    if (active == null) {
        call.respond(HttpStatusCode.NoContent)
        return@get
    }
    val activeId = ProxyManager.findActiveProxyIndex()
    call.respond(active.toRestJson(id = activeId, includeUsername = false, includeSessionState = true))
}

// POST /api/v1/client/proxy
private fun Route.postProxy() = post {
    data class ProxySelectRequest(val id: Int)

    val body = call.receive<ProxySelectRequest>()
    if (!ProxyManager.selectProxyByIndex(body.id)) {
        call.forbidden("Invalid id")
    }

    call.respond(HttpStatusCode.NoContent)
}

// DELETE /api/v1/client/proxy
private fun Route.deleteProxy() = delete {
    ProxyManager.proxy = Proxy.NONE
    call.respond(HttpStatusCode.NoContent)
}

// GET /api/v1/client/proxies
private fun Route.getProxies() = get {
    val array = JsonArray()
    ProxyManager.proxiesSnapshot().forEachIndexed { index, proxy ->
        array.add(proxy.toRestJson(id = index, includeUsername = true))
    }
    call.respond(array)
}

// POST /api/v1/client/proxies/add
private fun Route.postAddProxy() = post {
    @Suppress("LongParameterList")
    data class AddProxyRequest(
        val host: String = "",
        val port: Int = 0,
        val username: String = "",
        val password: String = "",
        val type: Proxy.Type? = Proxy.Type.SOCKS5,
        val forwardAuthentication: Boolean = false,
        val resolveDnsRemotely: Boolean? = null,
        val skipCheck: Boolean = false,
        val check: Boolean? = null,
        val probeHost: String? = null,
        val probePort: Int? = null,
    )

    val req = call.receive<AddProxyRequest>()
    val cleanHost = req.host.trim()
    if (cleanHost.isBlank()) {
        call.forbidden("No host")
    }
    if (req.port !in MIN_PORT..MAX_PORT) {
        call.forbidden("Illegal port")
    }

    val proxyType = req.type ?: Proxy.Type.SOCKS5
    val remoteDns = (req.resolveDnsRemotely ?: (proxyType != Proxy.Type.SOCKS4)) && proxyType != Proxy.Type.SOCKS4
    val proxy = Proxy(
        host = cleanHost,
        port = req.port,
        credentials = Proxy.credentials(req.username, req.password, proxyType),
        type = proxyType,
        forwardAuthentication = req.forwardAuthentication,
        resolveDnsRemotely = remoteDns,
    )

    val shouldSkipCheck = req.skipCheck || req.check == false
    if (shouldSkipCheck) {
        ProxyManager.addOrUpdateWithoutCheck(proxy)
    } else {
        ProxyManager.validateProxy(
            proxy = proxy,
            probeHost = req.probeHost,
            probePort = req.probePort,
        )
    }
    call.respond(HttpStatusCode.NoContent)
}

// POST /api/v1/client/proxies/add/clipboard
private fun Route.postClipboardProxy() = post("/clipboard") {
    mc.execute {
        try {
            val clipboardText = mc.keyboardHandler.clipboard
            if (clipboardText.isBlank()) {
                EventManager.callEvent(ProxyCheckResultEvent(null, error = "Clipboard is empty"))
                return@execute
            }

            val proxy = try {
                Proxy.parse(clipboardText.trim())
            } catch (_: IllegalArgumentException) {
                logger.warn("Failed to parse proxy from clipboard: invalid format")
                EventManager.callEvent(
                    ProxyCheckResultEvent(
                        proxy = null,
                        error = "Invalid proxy format. Expected socks5://, socks4://, http://, host:port, or user:pass@host:port",
                    )
                )
                return@execute
            }

            ProxyManager.validateProxy(proxy)
        } catch (_: Exception) {
            logger.error("Failed to add proxy from clipboard due to an unexpected error.")
            EventManager.callEvent(ProxyCheckResultEvent(null, error = "Failed to add proxy from clipboard"))
        }
    }

    call.respond(HttpStatusCode.NoContent)
}

// POST /api/v1/client/proxies/edit
@Suppress("LongMethod")
private fun Route.postEditProxy() = post("/edit") {
    @Suppress("LongParameterList")
    data class EditProxyRequest(
        val id: Int = -1,
        val host: String = "",
        val port: Int = 0,
        val type: Proxy.Type? = Proxy.Type.SOCKS5,
        val username: String = "",
        val password: String = "",
        val requiresAuthentication: Boolean? = null,
        val forwardAuthentication: Boolean = false,
        val resolveDnsRemotely: Boolean? = null,
        val skipCheck: Boolean = false,
        val check: Boolean? = null,
        val probeHost: String? = null,
        val probePort: Int? = null,
    )

    val req = call.receive<EditProxyRequest>()
    val existing = ProxyManager.getProxyAt(req.id) ?: call.forbidden("Invalid id")
    val cleanHost = req.host.trim()
    if (cleanHost.isBlank()) {
        call.forbidden("No host")
    }
    if (req.port !in MIN_PORT..MAX_PORT) {
        call.forbidden("Illegal port")
    }

    val proxyType = req.type ?: existing.effectiveType
    if (isMissingPasswordForSocks4Upgrade(existing, proxyType, req.requiresAuthentication, req.password)) {
        call.forbidden("Password is required when switching from SOCKS4 to ${proxyType.name} with authentication")
    }

    val resolvedCredentials = resolveEditedCredentials(
        existing = existing,
        proxyType = proxyType,
        requiresAuthentication = req.requiresAuthentication,
        username = req.username,
        password = req.password,
    )
    val remoteDns = (req.resolveDnsRemotely ?: existing.effectiveResolveDnsRemotely) && proxyType != Proxy.Type.SOCKS4

    val updated = Proxy(
        host = cleanHost,
        port = req.port,
        credentials = resolvedCredentials,
        type = proxyType,
        forwardAuthentication = req.forwardAuthentication,
        resolveDnsRemotely = remoteDns,
        ipInfo = existing.ipInfo,
        lastPingMs = existing.lastPingMs,
        favorite = existing.favorite,
        uid = existing.uid ?: existing.ensureUid(),
    )

    val shouldSkipCheck = req.skipCheck || req.check == false
    if (shouldSkipCheck) {
        ProxyManager.addOrUpdateWithoutCheck(updated, index = req.id, targetProxy = existing)
    } else {
        ProxyManager.validateProxy(
            proxy = updated,
            index = req.id,
            probeHost = req.probeHost,
            probePort = req.probePort,
            targetProxy = existing,
        )
    }
    call.respond(HttpStatusCode.NoContent)
}

private fun isMissingPasswordForSocks4Upgrade(
    existing: Proxy,
    proxyType: Proxy.Type,
    requiresAuthentication: Boolean?,
    password: String,
): Boolean {
    if (requiresAuthentication != true || existing.effectiveType != Proxy.Type.SOCKS4) {
        return false
    }
    return proxyType != Proxy.Type.SOCKS4 && password.isBlank() && existing.credentials?.password.isNullOrBlank()
}

private fun resolveEditedCredentials(
    existing: Proxy,
    proxyType: Proxy.Type,
    requiresAuthentication: Boolean?,
    username: String,
    password: String,
): Proxy.Credentials? {
    if (requiresAuthentication == false) {
        return null
    }
    if (username.isNotBlank() && password.isBlank() && existing.credentials != null) {
        return Proxy.credentials(username, existing.credentials.password, proxyType)
    }
    return Proxy.credentials(username, password, proxyType)
}

// POST /api/v1/client/proxies/check
private fun Route.postCheckProxy() = post("/check") {
    data class CheckProxyRequest(
        val id: Int,
        val probeHost: String? = null,
        val probePort: Int? = null,
    )

    val body = call.receive<CheckProxyRequest>()
    val target = ProxyManager.getProxyAt(body.id) ?: call.forbidden("Invalid id")

    ProxyManager.validateProxy(
        proxy = target,
        index = body.id,
        checkOnly = true,
        probeHost = body.probeHost,
        probePort = body.probePort,
        targetProxy = target,
    )
    call.respond(HttpStatusCode.NoContent)
}

// DELETE /api/v1/client/proxies/remove
private fun Route.deleteRemoveProxy() = delete("/remove") {
    data class ProxyIdRequest(val id: Int)

    val body = call.receive<ProxyIdRequest>()
    if (!ProxyManager.removeProxyAt(body.id)) {
        call.forbidden("Invalid id")
    }

    call.respond(HttpStatusCode.NoContent)
}

// PUT /api/v1/client/proxies/favorite
private fun Route.putFavoriteProxy() = put {
    data class ProxyIdRequest(val id: Int)

    val body = call.receive<ProxyIdRequest>()
    if (!ProxyManager.setProxyFavoriteAt(body.id, true)) {
        call.forbidden("Invalid id")
    }

    call.respond(HttpStatusCode.NoContent)
}

// DELETE /api/v1/client/proxies/favorite
private fun Route.deleteFavoriteProxy() = delete {
    data class ProxyIdRequest(val id: Int)

    val body = call.receive<ProxyIdRequest>()
    if (!ProxyManager.setProxyFavoriteAt(body.id, false)) {
        call.forbidden("Invalid id")
    }

    call.respond(HttpStatusCode.NoContent)
}

// GET /api/v1/client/proxies/settings
private fun Route.getProxySettings() = get {
    call.respond(proxySettingsJson())
}

// PUT /api/v1/client/proxies/settings
private fun Route.putProxySettings() = put {
    data class ProxySettingsUpdateRequest(
        val proxyServerListPings: Boolean? = null,
        val allowDirectBedrockBypass: Boolean? = null,
        val lookupIpInfo: Boolean? = null,
        val probeTarget: String? = null,
    )

    val req = call.receive<ProxySettingsUpdateRequest>()
    req.proxyServerListPings?.let { ProxyManager.proxyServerListPings = it }
    req.allowDirectBedrockBypass?.let { ProxyManager.allowDirectBedrockBypass = it }
    req.lookupIpInfo?.let { ProxyManager.lookupIpInfo = it }
    req.probeTarget?.let { ProxyManager.probeTarget = it.trim() }
    ProxyManager.persistConfig()

    call.respond(proxySettingsJson())
}

internal fun Route.proxyRoutes() {
    route("/proxy") {
        getProxyInfo()
        postProxy()
        deleteProxy()
    }
    route("/proxies") {
        getProxies()
        route("/add") {
            postAddProxy()
            postClipboardProxy()
        }
        postEditProxy()
        postCheckProxy()
        deleteRemoveProxy()
        route("/favorite") {
            putFavoriteProxy()
            deleteFavoriteProxy()
        }
        route("/settings") {
            getProxySettings()
            putProxySettings()
        }
    }
}
