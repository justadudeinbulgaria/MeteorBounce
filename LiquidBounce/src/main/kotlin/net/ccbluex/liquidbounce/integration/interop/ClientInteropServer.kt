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
package net.ccbluex.liquidbounce.integration.interop

import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.http.content.singlePageApplication
import io.ktor.server.http.content.staticFiles
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.pingPeriod
import io.ktor.server.websocket.webSocket
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.features.marketplace.MarketplaceManager
import net.ccbluex.liquidbounce.frankenstein.split.SplitClientManager
import net.ccbluex.liquidbounce.integration.interop.mcp.McpAccessPolicy
import net.ccbluex.liquidbounce.integration.interop.mcp.McpBlueprintBuilder
import net.ccbluex.liquidbounce.integration.interop.mcp.McpChatHistory
import net.ccbluex.liquidbounce.integration.interop.mcp.McpNativeIndicator
import net.ccbluex.liquidbounce.integration.interop.mcp.mcpRoutes
import net.ccbluex.liquidbounce.integration.interop.middleware.AuthPlugin
import net.ccbluex.liquidbounce.integration.interop.middleware.isWebSocketAuthenticated
import net.ccbluex.liquidbounce.integration.interop.protocol.event.SocketEventListener
import net.ccbluex.liquidbounce.integration.interop.protocol.event.WebSocketSessionManager
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.installMcpPolicyChangeListener
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.splitPeerRoutes
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.registerInteropFunctions
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.respondJsonWriter
import net.ccbluex.liquidbounce.integration.theme.Theme
import net.ccbluex.liquidbounce.integration.theme.ThemeManager
import net.ccbluex.liquidbounce.utils.client.env
import net.ccbluex.liquidbounce.utils.client.error.ErrorHandler
import net.ccbluex.liquidbounce.utils.client.logger
import org.apache.commons.lang3.RandomStringUtils
import java.net.BindException
import java.net.ServerSocket
import kotlin.time.Duration.Companion.seconds

/**
 * A client server implementation.
 *
 * Allows the browser to communicate with the client. (e.g. for UIs)
 */
object ClientInteropServer {

    private var server: EmbeddedServer<*, *>? = null

    val isSkipping = env("LB_INTEROP_SKIP", "net.ccbluex.liquidbounce.interop.skip")?.toBoolean()
        ?: false

    val HOST: String = env("LB_INTEROP_HOST", "net.ccbluex.liquidbounce.interop.host")
        ?.takeIf(String::isNotBlank)
        ?: "127.0.0.1"
    var PORT = env("LB_INTEROP_PORT", "net.ccbluex.liquidbounce.interop.port")?.toIntOrNull()
        ?: ServerSocket(0).use { socket -> socket.localPort }
    val AUTH_CODE: String = env("LB_INTEROP_AUTH_CODE", "net.ccbluex.liquidbounce.interop.authCode")
        ?: RandomStringUtils.secure().nextAlphanumeric(16)

    @Volatile
    var MCP_AUTH_TOKEN: String? = generateMcpTokenIfEnabled()
        private set

    val url get() = "http://127.0.0.1:$PORT"

    private fun generateMcpTokenIfEnabled(): String? {
        if (!McpAccessPolicy.enabledByLaunchFlag) return null
        return env("METEORBOUNCE_MCP_TOKEN", "meteorbounce.mcp.token")
            ?: RandomStringUtils.secure().nextAlphanumeric(24)
    }

    suspend fun start() {
        if (isSkipping) {
            logger.warn("Environment variable 'LB_INTEROP_SKIP' is set to 'true'.")
            return
        }

        val authCode = AUTH_CODE
        val mcpToken = if (McpAccessPolicy.enabledByLaunchFlag) {
            MCP_AUTH_TOKEN ?: generateMcpTokenIfEnabled().also { MCP_AUTH_TOKEN = it }
        } else {
            MCP_AUTH_TOKEN = null
            null
        }

        this.PORT = startServer(this.PORT, authCode, mcpToken)
        BridgeSessionDiscovery.cleanupStaleBeacons()
        if (mcpToken != null) {
            BridgeSessionDiscovery.publishMcpSession(this.HOST, this.PORT, mcpToken)
            logger.warn(
                "[Interop] AI Agent MCP Bridge ACTIVE (tier=${McpAccessPolicy.tier}, " +
                    "fullAgentic=${McpAccessPolicy.fullAgenticLaunch})",
            )
        }
        if (BridgeSessionDiscovery.shouldPublishLegacyBridge(McpAccessPolicy.fullAgenticLaunch)) {
            BridgeSessionDiscovery.publishLiveSession(this.HOST, this.PORT, authCode)
        }

        // Register events with @WebSocketEvent annotation and MCP perception/action listeners
        McpChatHistory
        McpBlueprintBuilder
        McpNativeIndicator
        installMcpPolicyChangeListener()
        SocketEventListener.registerAll()
        SplitClientManager.onInteropServerReady(this.PORT)
    }

    suspend fun stop() {
        BridgeSessionDiscovery.clearLiveSession()
        server?.stopSuspend(gracePeriodMillis = 1000, timeoutMillis = 2000)
        server = null
    }

    private var attempt = 0

    private suspend fun startServer(port: Int, authCode: String, mcpToken: String?): Int {
        return try {
            val engine = embeddedServer(CIO, host = HOST, port = port) {
                install(StatusPages) {
                    exception<HttpStatusException> { call, cause ->
                        call.respond(cause.status, cause.body)
                    }
                }

                installGson(interopGson)

                installCors()

                install(Compression) {
                    default()
                }

                install(AuthPlugin) {
                    this.authCode = authCode
                    this.mcpAuthToken = mcpToken
                }

                install(WebSockets) {
                    this.pingPeriod = 15.seconds
                }

                routing {
                    configureRouting(authCode)
                }
            }

            engine.start(wait = false)
            this.server = engine

            engine.engine.resolvedConnectors().first().port
        } catch (bindException: BindException) {
            if (attempt >= 5) {
                ErrorHandler.fatal(bindException, additionalMessage = "Bind interop server")
            }

            attempt++
            logger.error("Failed to bind to port $port. Falling back to random port.")
            startServer((15001..17000).random(), authCode, mcpToken)
        } catch (exception: Exception) {
            ErrorHandler.fatal(exception, additionalMessage = "Start interop server")
        }
    }

    private fun Route.configureRouting(authCode: String) {
        // WebSocket endpoint
        webSocket("/") {
            val authenticated = isWebSocketAuthenticated(this, authCode)
            if (!authenticated) {
                logger.warn("[Interop] Unauthenticated web socket upgrade request")
                return@webSocket
            }

            WebSocketSessionManager.add(this)

            try {
                this.closeReason.await()
            } finally {
                WebSocketSessionManager.remove(this)
            }
        }

        rootResponse()

        mcpRoutes()

        splitPeerRoutes()

        registerInteropFunctions()

        // Static file serving
        staticFiles("/local", ThemeManager.themesFolder)
        staticFiles("/marketplace", MarketplaceManager.marketplaceRoot)

        singlePageApplication {
            // Use a fixed route/path for the bundled theme; the display client name may contain
            // spaces or other characters that are invalid in URLs/resource paths.
            applicationRoute = "/${Theme.Origin.RESOURCE.tag}/liquidbounce"
            filesPath = "resources/liquidbounce/themes/liquidbounce"
            useResources = true
        }
    }

    private fun Route.rootResponse() = get("/") {
        call.respondJsonWriter {
            beginObject()
            name("name").value(LiquidBounce.CLIENT_NAME)
            name("version").value(LiquidBounce.clientVersion)
            name("author").value(LiquidBounce.CLIENT_AUTHOR)
            endObject()
        }
    }

}
