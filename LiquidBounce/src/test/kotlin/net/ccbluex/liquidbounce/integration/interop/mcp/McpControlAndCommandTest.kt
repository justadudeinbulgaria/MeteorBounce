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
package net.ccbluex.liquidbounce.integration.interop.mcp

import com.google.gson.JsonParser
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.StringReader
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.event.ALL_EVENT_CLASSES
import net.ccbluex.liquidbounce.event.EventHook
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.eventName
import net.ccbluex.liquidbounce.event.events.McpStateChangeEvent
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.commands.client.CommandMeteorBounce
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.integration.interop.BridgeSessionDiscovery
import net.ccbluex.liquidbounce.integration.interop.ClientInteropServer
import net.ccbluex.liquidbounce.integration.interop.HttpStatusException
import net.ccbluex.liquidbounce.integration.interop.installGson
import net.ccbluex.liquidbounce.integration.interop.middleware.AuthPlugin
import net.ccbluex.liquidbounce.integration.interop.protocol.event.WebSocketEvent
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.McpConfigUpdateRequest
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.applyMcpConfigUpdate
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.buildMcpStatusView
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.installMcpPolicyChangeListener
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.killMcpSession
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.mcpControlRoutes
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.resumeMcpSession
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.unlockAllMcpSession
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

private const val TEST_AUTH_CODE = "internal-jcef-auth-16"
private const val TEST_MCP_TOKEN = "mcp-isolated-token-24chars"

class McpControlAndCommandTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @BeforeEach
    @AfterEach
    fun resetState() {
        SelfDestruct.isDestructed = false
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
        McpBlueprintBuilder.emergencyStop()
    }

    @Test
    fun `buildMcpStatusView returns safe snippet with bridge script and zero secrets`() {
        val disabled = buildMcpStatusView()
        assertFalse(disabled.enabledByLaunchFlag)
        assertEquals("DISABLED", disabled.tier)
        assertNull(disabled.mcpUrl)
        assertNull(disabled.mcpConfigPath)
        assertNull(disabled.bridgeScriptPath)
        assertEquals(7, disabled.scopes.size)
        assertTrue(disabled.scopes.values.none { it })
        assertTrue(disabled.clientSnippet.contains("meteorbounce_mcp_bridge.py"))

        McpAccessPolicy.configureFromLaunchFlag("survival")
        val enabled = buildMcpStatusView()
        assertTrue(enabled.enabledByLaunchFlag)
        assertFalse(enabled.fullAgenticLaunch)
        assertEquals("SURVIVAL", enabled.tier)
        assertTrue(enabled.mcpUrl?.endsWith("/mcp") == true)
        assertTrue(enabled.mcpConfigPath?.endsWith("mcp.json") == true)
        assertTrue(enabled.bridgeScriptPath?.endsWith("meteorbounce_mcp_bridge.py") == true)

        val snippetJson = JsonParser.parseString(enabled.clientSnippet).asJsonObject
        val serverConfig = snippetJson.getAsJsonObject("mcpServers").getAsJsonObject("meteorbounce")
        assertEquals("python3", serverConfig.get("command").asString)
        val args = serverConfig.getAsJsonArray("args")
        assertEquals(1, args.size())
        assertTrue(args[0].asString.endsWith("meteorbounce_mcp_bridge.py"))

        assertFalse(enabled.clientSnippet.contains(ClientInteropServer.AUTH_CODE))
        ClientInteropServer.MCP_AUTH_TOKEN?.let { token ->
            assertFalse(enabled.clientSnippet.contains(token))
        }
        assertFalse(enabled.clientSnippet.contains("mcpToken"))
        assertFalse(enabled.clientSnippet.contains("authCode"))
    }

    @Test
    fun `applyMcpConfigUpdate refuses disabled launch and invalid inputs atomically`() {
        assertThrows(IllegalStateException::class.java) {
            applyMcpConfigUpdate(McpConfigUpdateRequest(tier = "FULL"))
        }
        assertThrows(IllegalStateException::class.java) { unlockAllMcpSession() }
        assertThrows(IllegalStateException::class.java) { killMcpSession() }
        assertThrows(IllegalStateException::class.java) { resumeMcpSession() }
        assertEquals(McpTier.DISABLED, McpAccessPolicy.tier)

        McpAccessPolicy.configureFromLaunchFlag("survival")
        assertThrows(IllegalArgumentException::class.java) {
            applyMcpConfigUpdate(McpConfigUpdateRequest(tier = "DISABLED"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            applyMcpConfigUpdate(
                McpConfigUpdateRequest(
                    tier = "ASSISTED",
                    scopes = mapOf("NOT_A_SCOPE" to true),
                ),
            )
        }
        assertEquals(McpTier.SURVIVAL, McpAccessPolicy.tier)
    }

    @Test
    fun `applyMcpConfigUpdate switches tier scopes denylist overrides and kill resets unlockAll`() {
        McpAccessPolicy.configureFromLaunchFlag("survival")

        val updated = applyMcpConfigUpdate(
            McpConfigUpdateRequest(
                tier = "assisted",
                scopes = mapOf("COMMANDS" to false, "MODULES" to true),
                allowedDenylistModules = listOf("HUD", "Spam - Meteor"),
                extraBlockedModules = listOf("KillAura"),
            ),
        )
        assertEquals("ASSISTED", updated.tier)
        assertEquals(true, updated.scopes["MODULES"])
        assertEquals(false, updated.scopes["COMMANDS"])
        assertEquals(listOf("HUD", "Spam - Meteor"), updated.allowedDenylistModules)
        assertEquals(listOf("KillAura"), updated.extraBlockedModules)
        assertTrue(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "HUD").allowed)
        assertFalse(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "KillAura").allowed)

        val replaced = applyMcpConfigUpdate(
            McpConfigUpdateRequest(allowedDenylistModules = listOf("Macros"), extraBlockedModules = emptyList()),
        )
        assertEquals(listOf("Macros"), replaced.allowedDenylistModules)
        assertTrue(replaced.extraBlockedModules.isEmpty())
        assertFalse(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "HUD").allowed)
        assertTrue(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES), "KillAura").allowed)

        McpBlueprintBuilder.startBlueprint(0, 64, 0, listOf(BlueprintVoxel(0, 0, 0, "minecraft:cobblestone")))
        val unlocked = unlockAllMcpSession()
        assertTrue(unlocked.sessionUnlockAll)
        assertTrue(unlocked.scopes.values.all { it })

        val killed = killMcpSession()
        assertFalse(killed.sessionUnlockAll)
        assertTrue(killed.paused)
        assertEquals("SURVIVAL", killed.tier)
        assertTrue(killed.allowedDenylistModules.isEmpty())
        assertTrue(killed.extraBlockedModules.isEmpty())
        assertFalse(killed.activeBuildJob.active)
        assertEquals("CANCELLED", killed.activeBuildJob.state)

        assertFalse(resumeMcpSession().paused)
    }

    @Test
    fun `mcpControlRoutes enforce auth isolation and reject mutations when disabled`() = runBlocking {
        val server = startMcpControlTestServer()
        try {
            val base = "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}/api/v1/client/mcp"
            val http = OkHttpClient()

            http.get("$base/status", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code)
                assertFalse(JsonParser.parseString(resp.body.string()).asJsonObject.get("enabledByLaunchFlag").asBoolean)
            }
            http.put("$base/config", """{"tier":"FULL"}""", auth = TEST_AUTH_CODE).use { assertEquals(403, it.code) }
            http.post("$base/unlock-all", "{}", auth = TEST_AUTH_CODE).use { assertEquals(403, it.code) }
            http.post("$base/kill", "{}", auth = TEST_AUTH_CODE).use { assertEquals(403, it.code) }
            http.post("$base/resume", "{}", auth = TEST_AUTH_CODE).use { assertEquals(403, it.code) }

            McpAccessPolicy.configureFromLaunchFlag("survival")
            http.get("$base/status", auth = TEST_MCP_TOKEN).use { assertEquals(401, it.code) }
            http.put("$base/config", """{"tier":"FULL"}""", auth = TEST_MCP_TOKEN).use { assertEquals(401, it.code) }
            http.post("$base/unlock-all", "{}", auth = TEST_MCP_TOKEN).use { assertEquals(401, it.code) }
            http.post("$base/kill", "{}", auth = TEST_MCP_TOKEN).use { assertEquals(401, it.code) }
            http.post("$base/resume", "{}", auth = TEST_MCP_TOKEN).use { assertEquals(401, it.code) }
            http.getWithOrigin("$base/status", origin = "http://127.0.0.1:4173").use { assertEquals(401, it.code) }
            http.putWithOrigin("$base/config", """{"tier":"FULL"}""", origin = "http://127.0.0.1:4173").use {
                assertEquals(401, it.code)
            }
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `mcpControlRoutes apply REST config unlock kill and resume transitions`() = runBlocking {
        McpAccessPolicy.configureFromLaunchFlag("survival")
        val server = startMcpControlTestServer()
        try {
            val base = "http://127.0.0.1:${server.engine.resolvedConnectors().first().port}/api/v1/client/mcp"
            val http = OkHttpClient()

            http.put(
                "$base/config",
                """{"tier":"ASSISTED","scopes":{"COMMANDS":true},"allowedDenylistModules":["HUD"]}""",
                auth = TEST_AUTH_CODE,
            ).use { resp ->
                assertEquals(200, resp.code)
                val json = JsonParser.parseString(resp.body.string()).asJsonObject
                assertEquals("ASSISTED", json.get("tier").asString)
                assertTrue(json.getAsJsonObject("scopes").get("COMMANDS").asBoolean)
            }
            http.post("$base/unlock-all", "{}", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code)
                assertTrue(JsonParser.parseString(resp.body.string()).asJsonObject.get("sessionUnlockAll").asBoolean)
            }
            http.post("$base/kill", "{}", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code)
                val json = JsonParser.parseString(resp.body.string()).asJsonObject
                assertFalse(json.get("sessionUnlockAll").asBoolean)
                assertTrue(json.get("paused").asBoolean)
                assertEquals("SURVIVAL", json.get("tier").asString)
            }
            http.post("$base/resume", "{}", auth = TEST_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code)
                assertFalse(JsonParser.parseString(resp.body.string()).asJsonObject.get("paused").asBoolean)
            }
            http.put("$base/config", """{"tier":"INVALID"}""", auth = TEST_AUTH_CODE).use { assertEquals(400, it.code) }
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `McpStateChangeEvent is registered as WebSocketEvent and policy listener syncs events and mcp json`(@TempDir tempDir: Path) {
        assertTrue(McpStateChangeEvent::class.java in ALL_EVENT_CLASSES)
        assertTrue(WebSocketEvent::class.java.isAssignableFrom(McpStateChangeEvent::class.java))
        assertEquals("mcpStateChange", McpStateChangeEvent::class.java.eventName)

        val mcpFile = tempDir.resolve("mcp.json").toFile()
        val prevProp = System.getProperty("meteorbounce.mcp.file")
        System.setProperty("meteorbounce.mcp.file", mcpFile.absolutePath)

        val receivedEvents = mutableListOf<McpStateChangeEvent>()
        val listener = object : EventListener {}
        EventManager.registerEventHook(
            McpStateChangeEvent::class.java,
            EventHook<McpStateChangeEvent>(listener) { receivedEvents.add(it) },
        )

        try {
            McpAccessPolicy.configureFromLaunchFlag("survival")
            BridgeSessionDiscovery.publishMcpSession("127.0.0.1", 53834, TEST_MCP_TOKEN)
            installMcpPolicyChangeListener()

            McpAccessPolicy.setTier(McpTier.ASSISTED)
            McpAccessPolicy.setPaused(true)

            assertEquals(2, receivedEvents.size)
            assertEquals("ASSISTED", receivedEvents[0].status.tier)
            assertEquals("ASSISTED", receivedEvents[1].status.tier)
            assertTrue(receivedEvents[1].status.paused)

            val serialized = interopGson.toJson(receivedEvents.last())
            assertFalse(serialized.contains(TEST_MCP_TOKEN))
            assertFalse(serialized.contains(ClientInteropServer.AUTH_CODE))

            val persisted = BridgeSessionDiscovery.readMcpSessionFile(mcpFile)
            assertNotNull(persisted)
            assertEquals("ASSISTED", persisted?.tier)
            assertEquals(true, persisted?.paused)
        } finally {
            EventManager.unregisterEventHandler(listener)
            BridgeSessionDiscovery.clearLiveSession()
            if (prevProp == null) System.clearProperty("meteorbounce.mcp.file") else System.setProperty("meteorbounce.mcp.file", prevProp)
        }
    }

    @Test
    fun `audit calls skip redundant mcp json writes and killMcpSession emits one post-stop event`(@TempDir tempDir: Path) {
        val mcpFile = tempDir.resolve("mcp.json").toFile()
        val prevProp = System.getProperty("meteorbounce.mcp.file")
        System.setProperty("meteorbounce.mcp.file", mcpFile.absolutePath)

        val receivedEvents = mutableListOf<McpStateChangeEvent>()
        val listener = object : EventListener {}
        EventManager.registerEventHook(
            McpStateChangeEvent::class.java,
            EventHook<McpStateChangeEvent>(listener) { receivedEvents.add(it) },
        )

        try {
            McpAccessPolicy.configureFromLaunchFlag("survival")
            BridgeSessionDiscovery.publishMcpSession("127.0.0.1", 53834, TEST_MCP_TOKEN)
            installMcpPolicyChangeListener()

            // Replace file contents with sentinel to verify refreshMcpSessionMetadata skips redundant disk writes
            mcpFile.writeText("UNCHANGED_MARKER")

            McpAccessPolicy.recordAudit("getGameState", allowed = true, summary = "getGameState", durationMs = 4L)
            assertEquals(1, receivedEvents.size, "Audit must still emit WS state change for UI feed")
            assertEquals("UNCHANGED_MARKER", mcpFile.readText(), "Audit must not rewrite mcp.json when metadata is unchanged")

            McpAccessPolicy.setScope(McpScope.MODULES, true)
            assertEquals(2, receivedEvents.size)
            assertEquals("UNCHANGED_MARKER", mcpFile.readText(), "Scope change with same (tier,paused,fullAgentic) skips disk write")

            McpAccessPolicy.setTier(McpTier.ASSISTED)
            assertEquals("ASSISTED", BridgeSessionDiscovery.readMcpSessionFile(mcpFile)?.tier)

            // Coalesced killMcpSession must stop active blueprint BEFORE emitting a single McpStateChangeEvent
            McpBlueprintBuilder.startBlueprint(0, 64, 0, listOf(BlueprintVoxel(0, 0, 0, "minecraft:stone")))
            unlockAllMcpSession()
            receivedEvents.clear()

            killMcpSession()
            assertEquals(1, receivedEvents.size, "killMcpSession must emit exactly one coalesced event")
            val postStop = receivedEvents.single().status
            assertTrue(postStop.paused)
            assertFalse(postStop.sessionUnlockAll)
            assertEquals("SURVIVAL", postStop.tier)
            assertFalse(postStop.activeBuildJob.active)
            assertEquals("CANCELLED", postStop.activeBuildJob.state)

            val persistedAfterKill = BridgeSessionDiscovery.readMcpSessionFile(mcpFile)
            assertEquals("SURVIVAL", persistedAfterKill?.tier)
            assertEquals(true, persistedAfterKill?.paused)
        } finally {
            EventManager.unregisterEventHandler(listener)
            BridgeSessionDiscovery.clearLiveSession()
            if (prevProp == null) System.clearProperty("meteorbounce.mcp.file") else System.setProperty("meteorbounce.mcp.file", prevProp)
        }
    }

    @Test
    fun `CommandMeteorBounce parses and executes mb mcp subcommands`() {
        val dispatcher = CommandDispatcher<ClientCommandSource>()
        CommandMeteorBounce.register(dispatcher)

        val validCommands = listOf(
            "mb mcp", "mb mcp status", "mb mcp tier observe", "mb mcp tier survival",
            "mb mcp tier assisted", "mb mcp tier full", "mb mcp scope world_build true",
            "mb mcp scope commands false", "mb mcp allow Macros", "mb mcp allow Spam - Meteor",
            "mb mcp block KillAura", "mb mcp unlock-all", "mb mcp pause", "mb mcp resume",
            "mb mcp stop", "meteorbounce mcp status",
        )
        for (cmd in validCommands) {
            val parse = dispatcher.parse(StringReader(cmd), ClientCommandSource)
            assertFalse(parse.reader.canRead(), "Expected '$cmd' to parse completely")
            assertTrue(parse.exceptions.isEmpty(), "Expected no parse errors for '$cmd': ${parse.exceptions}")
        }

        dispatcher.execute("mb mcp tier full", ClientCommandSource)
        dispatcher.execute("mb mcp unlock-all", ClientCommandSource)
        assertEquals(McpTier.DISABLED, McpAccessPolicy.tier)

        McpAccessPolicy.configureFromLaunchFlag("survival")
        dispatcher.execute("mb mcp tier assisted", ClientCommandSource)
        assertEquals(McpTier.ASSISTED, McpAccessPolicy.tier)
        dispatcher.execute("mb mcp scope commands true", ClientCommandSource)
        assertEquals(true, McpAccessPolicy.snapshot().scopes[McpScope.COMMANDS])
        dispatcher.execute("mb mcp allow Spam - Meteor", ClientCommandSource)
        assertTrue("Spam - Meteor" in McpAccessPolicy.snapshot().allowedDenylistModules)
        dispatcher.execute("mb mcp block KillAura", ClientCommandSource)
        assertTrue("KillAura" in McpAccessPolicy.snapshot().extraBlockedModules)
        dispatcher.execute("mb mcp unlock-all", ClientCommandSource)
        assertTrue(McpAccessPolicy.sessionUnlockAll)
        dispatcher.execute("mb mcp pause", ClientCommandSource)
        assertTrue(McpAccessPolicy.paused)
        dispatcher.execute("mb mcp resume", ClientCommandSource)
        assertFalse(McpAccessPolicy.paused)
        dispatcher.execute("mb mcp stop", ClientCommandSource)
        assertFalse(McpAccessPolicy.sessionUnlockAll)
        assertTrue(McpAccessPolicy.paused)
        assertEquals(McpTier.SURVIVAL, McpAccessPolicy.tier)
    }

    @Test
    fun `CommandMeteorBounce buildMcpStatusLines formats disabled guarded and full agentic modes`() {
        val disabledText = CommandMeteorBounce.buildMcpStatusLines(buildMcpStatusView()).joinToString("\n")
        assertTrue(disabledText.contains("DISABLED", ignoreCase = true))
        assertTrue(disabledText.contains("meteorbounce.mcp", ignoreCase = true))

        McpAccessPolicy.configureFromLaunchFlag("survival")
        McpAccessPolicy.allowDenylistModule("HUD", true)
        McpAccessPolicy.setExtraBlockedModule("KillAura", true)
        McpAccessPolicy.recordAudit("placeBlock", allowed = true, summary = "placed oak_planks", durationMs = 18L)
        val guardedText = CommandMeteorBounce.buildMcpStatusLines(buildMcpStatusView()).joinToString("\n")
        assertTrue(guardedText.contains("GUARDED", ignoreCase = true))
        assertTrue(guardedText.contains("SURVIVAL"))
        assertTrue(guardedText.contains("HUD"))
        assertTrue(guardedText.contains("KillAura"))
        assertTrue(guardedText.contains("placeBlock"))
        assertFalse(guardedText.contains(ClientInteropServer.AUTH_CODE))

        McpAccessPolicy.configureFromLaunchFlag("full")
        assertTrue(CommandMeteorBounce.buildMcpStatusLines(buildMcpStatusView()).joinToString("\n").contains("FULL AGENTIC"))

        McpAccessPolicy.configureFromLaunchFlag("survival")
        McpAccessPolicy.enableSessionUnlockAll()
        val unlockAllText = CommandMeteorBounce.buildMcpStatusLines(buildMcpStatusView()).joinToString("\n")
        assertTrue(unlockAllText.contains("FULL AGENTIC"))
        assertTrue(unlockAllText.contains("NO DENYLIST"))
    }

    @Test
    fun `McpNativeIndicator shouldRenderFallback enforces disabled SelfDestruct and JCEF fallback gates`() {
        data class FallbackCase(
            val label: String,
            val enabled: Boolean,
            val destructed: Boolean,
            val browserDisabled: Boolean,
            val basicMode: Boolean,
            val hudEnabled: Boolean,
            val jcefActive: Boolean,
            val surface: McpFallbackSurface,
            val want: Boolean,
        )

        val cases = listOf(
            FallbackCase("disabled", false, false, true, true, false, false, McpFallbackSurface.HUD, false),
            FallbackCase("selfDestruct", true, true, true, true, false, false, McpFallbackSurface.HUD, false),
            FallbackCase("jcefHudCovered", true, false, false, false, true, true, McpFallbackSurface.HUD, false),
            FallbackCase("jcefTitleCovered", true, false, false, false, true, true, McpFallbackSurface.TITLE, false),
            FallbackCase("browserDisabled", true, false, true, false, true, true, McpFallbackSurface.HUD, true),
            FallbackCase("basicMode", true, false, false, true, true, true, McpFallbackSurface.HUD, true),
            FallbackCase("hudDisabled", true, false, false, false, false, true, McpFallbackSurface.HUD, true),
            FallbackCase("titleNotCovered", true, false, false, false, true, false, McpFallbackSurface.TITLE, true),
        )
        for (c in cases) {
            val actual = McpNativeIndicator.shouldRenderFallback(
                enabledByLaunchFlag = c.enabled,
                selfDestructed = c.destructed,
                browserDisabled = c.browserDisabled,
                basicMode = c.basicMode,
                hudModuleEnabled = c.hudEnabled,
                jcefActive = c.jcefActive,
                surface = c.surface,
            )
            assertEquals(c.want, actual, "Case '${c.label}'")
        }
    }

    @Test
    fun `McpNativeIndicator resolveBadgeState maps guarded full agentic and paused tones`() {
        McpAccessPolicy.configureFromLaunchFlag("survival")
        assertEquals("MCP ACTIVE · SURVIVAL", McpNativeIndicator.resolveBadgeState().label)
        assertEquals(McpIndicatorTone.AMBER, McpNativeIndicator.resolveBadgeState().tone)

        McpAccessPolicy.enableSessionUnlockAll()
        assertEquals("MCP FULL AGENTIC · NO DENYLIST", McpNativeIndicator.resolveBadgeState().label)
        assertEquals(McpIndicatorTone.RED, McpNativeIndicator.resolveBadgeState().tone)

        McpAccessPolicy.setPaused(true)
        assertEquals("MCP PAUSED", McpNativeIndicator.resolveBadgeState().label)
        assertEquals(McpIndicatorTone.MUTED, McpNativeIndicator.resolveBadgeState().tone)

        McpAccessPolicy.configureFromLaunchFlag("full")
        assertEquals("MCP FULL AGENTIC", McpNativeIndicator.resolveBadgeState().label)
        assertEquals(McpIndicatorTone.RED, McpNativeIndicator.resolveBadgeState().tone)
    }

    private fun startMcpControlTestServer(): EmbeddedServer<*, *> =
        embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(StatusPages) {
                exception<HttpStatusException> { call, cause -> call.respond(cause.status, cause.body) }
            }
            installGson(interopGson)
            install(AuthPlugin) {
                authCode = TEST_AUTH_CODE
                mcpAuthToken = TEST_MCP_TOKEN
            }
            routing {
                route("/api/v1/client") {
                    mcpControlRoutes()
                }
            }
        }.apply { start(wait = false) }

    private fun OkHttpClient.get(url: String, auth: String) = newCall(
        Request.Builder().url(url).header("Authorization", "Bearer $auth").get().build(),
    ).execute()

    private fun OkHttpClient.post(url: String, body: String, auth: String) = newCall(
        Request.Builder().url(url).header("Authorization", "Bearer $auth")
            .post(body.toRequestBody("application/json".toMediaType())).build(),
    ).execute()

    private fun OkHttpClient.put(url: String, body: String, auth: String) = newCall(
        Request.Builder().url(url).header("Authorization", "Bearer $auth")
            .put(body.toRequestBody("application/json".toMediaType())).build(),
    ).execute()

    private fun OkHttpClient.getWithOrigin(url: String, origin: String) = newCall(
        Request.Builder().url(url).header("Origin", origin).get().build(),
    ).execute()

    private fun OkHttpClient.putWithOrigin(url: String, body: String, origin: String) = newCall(
        Request.Builder().url(url).header("Origin", origin)
            .put(body.toRequestBody("application/json".toMediaType())).build(),
    ).execute()
}
