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
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.integration.interop.BridgeSessionDiscovery
import net.ccbluex.liquidbounce.integration.interop.BridgeSessionRecord
import net.ccbluex.liquidbounce.integration.interop.HttpStatusException
import net.ccbluex.liquidbounce.integration.interop.McpSessionRecord
import net.ccbluex.liquidbounce.integration.interop.installGson
import net.ccbluex.liquidbounce.integration.interop.middleware.AuthPlugin
import net.ccbluex.liquidbounce.integration.interop.middleware.isMcpOnlyRoute
import net.ccbluex.liquidbounce.integration.interop.middleware.isSensitiveInteropUri
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.Vec3
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission

private const val TEST_INTERNAL_AUTH_CODE = "internal-jcef-auth-16"
private const val TEST_MCP_TOKEN = "mcp-isolated-token-24chars"

class McpAndDiscoveryTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @BeforeEach
    @AfterEach
    fun resetMcpPolicy() {
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
        McpToolCatalog.clearLastGoal()
    }

    @Test
    fun `bridge session discovery writes atomic json and only removes matching pid`(@TempDir tempDir: Path) {
        val beaconFile = tempDir.resolve("bridge.json").toFile()
        val record = BridgeSessionRecord(
            url = "http://127.0.0.1:25350",
            mcpUrl = "http://127.0.0.1:25350/mcp",
            apiPrefix = "http://127.0.0.1:25350/api/v1/client",
            host = "127.0.0.1",
            port = 25350,
            authCode = "secret-token-123",
            pid = 424242L,
            clientVersion = "0.31.0",
            startedAtEpochMs = 1_700_000_000_000L,
        )

        BridgeSessionDiscovery.writeSessionFiles(record, listOf(beaconFile))
        assertTrue(beaconFile.exists(), "bridge.json should be written")

        val loaded = BridgeSessionDiscovery.readSessionFile(beaconFile)
        assertEquals(record, loaded)

        // Another process shutting down must NOT clobber our active session beacon
        BridgeSessionDiscovery.removeSessionFiles(expectedPid = 999999L, files = listOf(beaconFile))
        assertTrue(beaconFile.exists(), "Mismatched PID must not delete active bridge.json")

        // Matching PID cleans up the beacon cleanly
        BridgeSessionDiscovery.removeSessionFiles(expectedPid = 424242L, files = listOf(beaconFile))
        assertFalse(beaconFile.exists(), "Matching PID should delete bridge.json")
    }

    @Test
    fun `mcp session discovery writes mcpToken without authCode and respects pid cleanup`(@TempDir tempDir: Path) {
        val mcpFile = tempDir.resolve("mcp.json").toFile()
        val record = McpSessionRecord(
            mcpUrl = "http://127.0.0.1:25350/mcp",
            mcpToken = TEST_MCP_TOKEN,
            host = "127.0.0.1",
            port = 25350,
            tier = "SURVIVAL",
            fullAgentic = false,
            paused = false,
            pid = 515151L,
            clientVersion = "0.40.1",
            mcVersion = "26.2",
            startedAtEpochMs = 1_764_950_000_000L,
        )

        BridgeSessionDiscovery.writeMcpSessionFiles(record, listOf(mcpFile))
        assertTrue(mcpFile.exists(), "mcp.json should be written")

        val rawJson = mcpFile.readText()
        assertTrue(rawJson.contains(TEST_MCP_TOKEN))
        assertFalse(rawJson.contains("authCode"), "mcp.json must NEVER include authCode")

        val perms = runCatching { Files.getPosixFilePermissions(mcpFile.toPath()) }.getOrNull()
        if (perms != null) {
            assertEquals(
                setOf(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE),
                perms,
                "mcp.json must be owner-private 0600",
            )
        }

        assertEquals(record, BridgeSessionDiscovery.readMcpSessionFile(mcpFile))

        BridgeSessionDiscovery.removeMcpSessionFiles(expectedPid = 999999L, files = listOf(mcpFile))
        assertTrue(mcpFile.exists(), "Mismatched PID must not delete active mcp.json")

        BridgeSessionDiscovery.removeMcpSessionFiles(expectedPid = 515151L, files = listOf(mcpFile))
        assertFalse(mcpFile.exists(), "Matching PID should delete mcp.json")

        assertTrue(BridgeSessionDiscovery.shouldPublishLegacyBridge(fullAgenticLaunch = true))
        if (System.getenv("FRANKENSTEIN_BRIDGE_PUBLISH") == null &&
            System.getenv("FRANKENSTEIN_BRIDGE_FILE") == null
        ) {
            assertFalse(BridgeSessionDiscovery.shouldPublishLegacyBridge(fullAgenticLaunch = false))
        }

        val extracted = BridgeSessionDiscovery.extractBridgeScript(
            targetDir = tempDir.toFile(),
            resourcePath = "/resources/liquidbounce/mcp/nonexistent_bridge.py",
        )
        assertNull(extracted, "Missing bundled resource should return null cleanly")
    }

    @Test
    fun `extractBridgeScript extracts executable 0700 stdio bridge matching scripts copy byte for byte`(@TempDir tempDir: Path) {
        val extracted = BridgeSessionDiscovery.extractBridgeScript(targetDir = tempDir.toFile())
        assertNotNull(extracted, "Bundled meteorbounce_mcp_bridge.py resource must exist")
        val target = extracted!!
        assertTrue(target.isFile, "Extracted bridge script must exist as a file")
        assertEquals("meteorbounce_mcp_bridge.py", target.name)

        val perms = runCatching { Files.getPosixFilePermissions(target.toPath()) }.getOrNull()
        if (perms != null) {
            assertEquals(
                setOf(
                    PosixFilePermission.OWNER_READ,
                    PosixFilePermission.OWNER_WRITE,
                    PosixFilePermission.OWNER_EXECUTE,
                ),
                perms,
                "Extracted bridge script must have owner-only 0700 permissions",
            )
        }

        val workspaceCopy = listOf(
            Path.of("..", "scripts", "meteorbounce_mcp_bridge.py"),
            Path.of("scripts", "meteorbounce_mcp_bridge.py"),
        ).firstOrNull { Files.isRegularFile(it) }
        assertNotNull(workspaceCopy, "Expected scripts/meteorbounce_mcp_bridge.py in workspace")
        assertArrayEquals(
            Files.readAllBytes(workspaceCopy!!),
            Files.readAllBytes(target.toPath()),
            "Bundled resource meteorbounce_mcp_bridge.py must match scripts/meteorbounce_mcp_bridge.py byte-for-byte",
        )
    }

    @Test
    fun `mcp initialize ping tools list and notifications follow streamable http json rpc 2_0`() = runBlocking {
        McpAccessPolicy.configureFromLaunchFlag("full")

        // 1. initialize
        val initOut = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}""",
        )
        assertEquals(200, initOut.statusCode)
        val initJson = JsonParser.parseString(requireNotNull(initOut.jsonBody)).asJsonObject
        assertEquals("2.0", initJson.get("jsonrpc").asString)
        assertEquals(1, initJson.get("id").asInt)
        val initResult = initJson.getAsJsonObject("result")
        assertEquals("2024-11-05", initResult.get("protocolVersion").asString)
        assertEquals(
            "meteorbounce",
            initResult.getAsJsonObject("serverInfo").get("name").asString,
        )
        assertTrue(initResult.getAsJsonObject("capabilities").has("tools"))
        assertTrue(initResult.get("instructions").asString.contains("SAFETY WARNING"))

        // 2. notification (no id) -> 202 Accepted with null body
        val notifOut = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","method":"notifications/initialized"}""",
        )
        assertEquals(202, notifOut.statusCode)
        assertNull(notifOut.jsonBody)

        // 3. tools/list includes core perception + tungsten + navigation tools
        val listOut = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":"list-1","method":"tools/list"}""",
        )
        assertEquals(200, listOut.statusCode)
        val toolsArr = JsonParser.parseString(requireNotNull(listOut.jsonBody))
            .asJsonObject.getAsJsonObject("result").getAsJsonArray("tools")
        val toolNames = toolsArr.map { it.asJsonObject.get("name").asString }.toSet()
        assertTrue("getGameState" in toolNames)
        assertTrue("getTungstenStatus" in toolNames)
        assertTrue("gotoXYZ" in toolNames)
        assertTrue("smartGoto" in toolNames)
        assertTrue("pathStatus" in toolNames)
        assertTrue("stopPathing" in toolNames)
        assertTrue("setRenderThrottle" in toolNames)
    }

    @Test
    fun `mcp dispatch returns 403 when disabled and blocks mutating tools when paused`() = runBlocking {
        // Default state is DISABLED
        val disabledOut = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":1,"method":"initialize"}""",
        )
        assertEquals(403, disabledOut.statusCode)
        assertTrue(requireNotNull(disabledOut.jsonBody).contains("disabled", ignoreCase = true))

        // Enabled + paused allows initialize/ping/tools/list but rejects mutating tools
        McpAccessPolicy.configureFromLaunchFlag("full")
        McpAccessPolicy.setPaused(true)

        val initOut = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":2,"method":"initialize"}""",
        )
        assertEquals(200, initOut.statusCode)

        val pingOut = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":3,"method":"ping"}""",
        )
        assertEquals(200, pingOut.statusCode)

        val listOut = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":4,"method":"tools/list"}""",
        )
        assertEquals(200, listOut.statusCode)

        val pausedMutatingOut = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":5,"method":"tools/call","params":{"name":"gotoXYZ","arguments":{"x":1,"y":64,"z":1}}}""",
        ) { _, _ -> mapOf("started" to true) }
        assertEquals(200, pausedMutatingOut.statusCode)
        val result = JsonParser.parseString(requireNotNull(pausedMutatingOut.jsonBody))
            .asJsonObject.getAsJsonObject("result")
        assertTrue(result.get("isError").asBoolean)
        val text = result.getAsJsonArray("content")[0].asJsonObject.get("text").asString
        assertTrue(text.contains("paused", ignoreCase = true))

        // SelfDestruct must immediately disable /mcp even if previously FULL
        SelfDestruct.isDestructed = true
        try {
            val destructOut = McpInteropServer.dispatchJsonRpcPayload(
                """{"jsonrpc":"2.0","id":6,"method":"ping"}""",
            )
            assertEquals(403, destructOut.statusCode)
        } finally {
            SelfDestruct.isDestructed = false
        }
    }

    @Test
    fun `mcp dispatch enforces tier scopes and protected denylist before tool handler`() = runBlocking {
        McpAccessPolicy.configureFromLaunchFlag("assisted")

        val deniedMacros = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":20,"method":"tools/call","params":{"name":"toggleModule","arguments":{"name":"mAcRoS"}}}""",
        ) { _, _ -> mapOf("toggled" to true) }
        assertEquals(200, deniedMacros.statusCode)
        val macrosResult = JsonParser.parseString(requireNotNull(deniedMacros.jsonBody))
            .asJsonObject.getAsJsonObject("result")
        assertTrue(macrosResult.get("isError").asBoolean, "mAcRoS must be blocked at policy gate")

        val allowedMod = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":21,"method":"tools/call","params":{"name":"toggleModule","arguments":{"name":"KillAura"}}}""",
        ) { name, args -> mapOf("tool" to name, "name" to args.get("name").asString) }
        assertEquals(200, allowedMod.statusCode)
        val killAuraResult = JsonParser.parseString(requireNotNull(allowedMod.jsonBody))
            .asJsonObject.getAsJsonObject("result")
        assertFalse(killAuraResult.get("isError").asBoolean)
    }

    @Test
    fun `policy pre-gate and audit respect module vs name precedence per tool`() = runBlocking {
        McpAccessPolicy.configureFromLaunchFlag("assisted")

        // setModuleSetting must prioritize "module" over "name"
        val deniedMacros = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":22,"method":"tools/call","params":{"name":"setModuleSetting","arguments":{"module":"Macros","name":"Sprint","setting":"Delay","value":1}}}""",
        ) { _, _ -> error("Handler must not execute when 'module' is denylisted") }
        assertEquals(200, deniedMacros.statusCode)
        val deniedResult = JsonParser.parseString(requireNotNull(deniedMacros.jsonBody))
            .asJsonObject.getAsJsonObject("result")
        assertTrue(deniedResult.get("isError").asBoolean, "setModuleSetting with module='Macros' must be denied at pre-gate")
        val denialText = deniedResult.getAsJsonArray("content")[0].asJsonObject.get("text").asString
        assertTrue(denialText.contains("Macros"), "Denial must reference 'Macros', got: $denialText")
        assertFalse(denialText.contains("Sprint"))
        val deniedAudit = McpAccessPolicy.snapshot().recentCalls.last()
        assertFalse(deniedAudit.allowed)
        assertTrue(deniedAudit.summary.contains("Macros"))

        // When "module" is allowed and "name" is Macros, setModuleSetting passes pre-gate & audits "Sprint"
        val allowedSet = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":23,"method":"tools/call","params":{"name":"setModuleSetting","arguments":{"module":"Sprint","name":"Macros","setting":"Range","value":1.0}}}""",
        ) { _, _ -> mapOf("ok" to true) }
        assertFalse(
            JsonParser.parseString(requireNotNull(allowedSet.jsonBody))
                .asJsonObject.getAsJsonObject("result").get("isError").asBoolean,
        )
        assertEquals("Sprint", McpAccessPolicy.snapshot().recentCalls.last().summary)

        // getModuleSettings summarizes "module" before "name"
        McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":24,"method":"tools/call","params":{"name":"getModuleSettings","arguments":{"module":"KillAura","name":"Macros"}}}""",
        ) { _, _ -> mapOf("settings" to emptyMap<String, Any?>()) }
        assertEquals("KillAura", McpAccessPolicy.snapshot().recentCalls.last().summary)

        // toggleModule still prioritizes "name" over "module"
        val allowedToggle = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":25,"method":"tools/call","params":{"name":"toggleModule","arguments":{"name":"Sprint","module":"Macros"}}}""",
        ) { _, _ -> mapOf("enabled" to true) }
        assertFalse(
            JsonParser.parseString(requireNotNull(allowedToggle.jsonBody))
                .asJsonObject.getAsJsonObject("result").get("isError").asBoolean,
        )
        assertEquals("Sprint", McpAccessPolicy.snapshot().recentCalls.last().summary)
    }

    @Test
    fun `computePathStatus reports arrived=true after goto completion via lastMcpGoal and resets on clear`() {
        val goal = BlockPos(10, 64, 20)
        McpToolCatalog.setLastGoal(goal)

        // Busy=false, live target/baritone goal cleared on arrival, player within <=0.85m horiz & <=1.25m vert
        val arrivedStatus = McpToolCatalog.computePathStatus(
            playerPos = Vec3(10.8, 65.0, 20.6),
            targetPos = null,
            baritoneGoal = null,
            busy = false,
        )
        assertEquals(true, arrivedStatus["arrived"])
        assertEquals(mapOf("x" to 10, "y" to 64, "z" to 20), arrivedStatus["goal"])
        assertEquals(0.31622776601683794, arrivedStatus["distanceHorizontal"] as Double, 0.001)
        assertEquals(1.0, arrivedStatus["distanceVertical"] as Double, 0.001)

        // Still busy -> arrived must stay false
        val stillBusy = McpToolCatalog.computePathStatus(
            playerPos = Vec3(10.5, 64.0, 20.5),
            targetPos = null,
            baritoneGoal = null,
            busy = true,
        )
        assertEquals(false, stillBusy["arrived"])

        // Stopped far away -> arrived=false while goal remains populated
        val stoppedFar = McpToolCatalog.computePathStatus(
            playerPos = Vec3(20.0, 64.0, 20.0),
            targetPos = null,
            baritoneGoal = null,
            busy = false,
        )
        assertEquals(false, stoppedFar["arrived"])
        assertNotNull(stoppedFar["goal"])

        // Clearing lastMcpGoal (stopPathing / emergencyStop / stopActiveNavigation) clears goal and resets arrived=false
        McpToolCatalog.clearLastGoal()
        val afterClear = McpToolCatalog.computePathStatus(
            playerPos = Vec3(10.5, 64.0, 20.5),
            targetPos = null,
            baritoneGoal = null,
            busy = false,
        )
        assertNull(afterClear["goal"])
        assertNull(afterClear["distanceHorizontal"])
        assertNull(afterClear["distanceVertical"])
        assertEquals(false, afterClear["arrived"])
    }

    @Test
    fun `mcp tools call and batch rpc handle structured tool output and unknown tools`() = runBlocking {
        McpAccessPolicy.configureFromLaunchFlag("full")

        val batchPayload = """
            [
              {"jsonrpc":"2.0","method":"notifications/initialized"},
              {"jsonrpc":"2.0","id":10,"method":"ping"},
              {"jsonrpc":"2.0","id":11,"method":"tools/call","params":{"name":"gotoXYZ","arguments":{"x":12,"y":64,"z":-8}}},
              {"jsonrpc":"2.0","id":12,"method":"tools/call","params":{"name":"nonExistentTool","arguments":{}}}
            ]
        """.trimIndent()

        val batchOut = McpInteropServer.dispatchJsonRpcPayload(batchPayload) { name, args ->
            mapOf(
                "invoked" to name,
                "x" to args.get("x").asInt,
                "y" to args.get("y").asInt,
                "z" to args.get("z").asInt,
            )
        }

        assertEquals(200, batchOut.statusCode)
        val arr = JsonParser.parseString(requireNotNull(batchOut.jsonBody)).asJsonArray
        assertEquals(3, arr.size(), "Notification must be omitted from batch response array")

        val callResp = arr[1].asJsonObject.getAsJsonObject("result")
        assertFalse(callResp.get("isError").asBoolean)
        val text = callResp.getAsJsonArray("content")[0].asJsonObject.get("text").asString
        val parsedToolOut = JsonParser.parseString(text).asJsonObject
        assertEquals("gotoXYZ", parsedToolOut.get("invoked").asString)
        assertEquals(12, parsedToolOut.get("x").asInt)

        val unknownResp = arr[2].asJsonObject.getAsJsonObject("result")
        assertTrue(unknownResp.get("isError").asBoolean)
    }

    @Test
    fun `mcp endpoints are marked sensitive against unauthenticated external theme calls`() {
        assertTrue(isSensitiveInteropUri("/mcp"))
        assertTrue(isSensitiveInteropUri("/mcp?foo=bar"))
        assertTrue(isSensitiveInteropUri("/api/v1/client/mcp"))
        assertFalse(isSensitiveInteropUri("/api/v1/client/tungsten/status"))
        assertNotNull(McpInteropServer.PROTOCOL_VERSION)
    }

    @Test
    fun `isMcpOnlyRoute and AuthPlugin isolate mcpAuthToken strictly to slash mcp`() = runBlocking {
        assertTrue(isMcpOnlyRoute("/mcp"))
        assertTrue(isMcpOnlyRoute("/mcp/"))
        assertTrue(isMcpOnlyRoute("/mcp?foo=bar"))
        assertFalse(isMcpOnlyRoute("/api/v1/client/mcp/config"))
        assertFalse(isMcpOnlyRoute("/api/v1/client/mcp"))
        assertFalse(isMcpOnlyRoute("/api/v1/client/command"))
        assertFalse(isMcpOnlyRoute("/api/v1/client/exit"))

        McpAccessPolicy.configureFromLaunchFlag("survival")
        val server = startMcpAuthTestServer()
        try {
            val port = server.engine.resolvedConnectors().first().port
            val base = "http://127.0.0.1:$port"
            val http = OkHttpClient()
            val rpcPing = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""

            http.postMcp("$base/mcp", rpcPing, bearer = TEST_MCP_TOKEN).use { resp ->
                assertEquals(200, resp.code)
            }
            http.postMcp("$base/mcp/", rpcPing, xAuthCode = TEST_MCP_TOKEN).use { resp ->
                assertEquals(200, resp.code)
            }
            http.postMcp("$base/mcp?lb_code=$TEST_MCP_TOKEN", rpcPing).use { resp ->
                assertEquals(401, resp.code, "Query param lb_code must reject mcpToken")
            }

            val forbiddenApiRoutes = listOf(
                "$base/api/v1/client/mcp/config",
                "$base/api/v1/client/mcp",
                "$base/api/v1/client/command",
                "$base/api/v1/client/exit",
            )
            for (routeUrl in forbiddenApiRoutes) {
                http.getWithToken(routeUrl, bearer = TEST_MCP_TOKEN).use { resp ->
                    assertEquals(401, resp.code, "mcpToken via Bearer must get 401 on $routeUrl")
                }
                http.getWithToken(routeUrl, xAuthCode = TEST_MCP_TOKEN).use { resp ->
                    assertEquals(401, resp.code, "mcpToken via X-Auth-Code must get 401 on $routeUrl")
                }
            }

            http.getWithToken("$base/api/v1/client/mcp/config", bearer = TEST_INTERNAL_AUTH_CODE).use { resp ->
                assertEquals(200, resp.code, "Internal AUTH_CODE must still access /api/v1/client/mcp/*")
            }

            McpAccessPolicy.configureFromLaunchFlag(null)
            http.postMcp("$base/mcp", rpcPing, bearer = TEST_MCP_TOKEN).use { resp ->
                assertEquals(403, resp.code, "Disabled MCP must return 403 over HTTP")
            }
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `default-off unauthenticated slash mcp returns 403 while api routes return 401`() = runBlocking {
        val server = startMcpAuthTestServer(mcpToken = null)
        try {
            val port = server.engine.resolvedConnectors().first().port
            val base = "http://127.0.0.1:$port"
            val http = OkHttpClient()
            val rpcInit = """{"jsonrpc":"2.0","id":1,"method":"initialize"}"""

            http.postMcp("$base/mcp", rpcInit).use { resp ->
                assertEquals(403, resp.code, "Unauthenticated POST /mcp must return 403 when disabled")
                assertEquals(McpInteropServer.DISABLED_ERROR_JSON, resp.body.string())
            }
            http.postMcp("$base/mcp/", rpcInit).use { resp ->
                assertEquals(403, resp.code, "Unauthenticated POST /mcp/ must return 403 when disabled")
                assertEquals(McpInteropServer.DISABLED_ERROR_JSON, resp.body.string())
            }
            http.getWithToken("$base/mcp").use { resp ->
                assertEquals(403, resp.code, "Unauthenticated GET /mcp must return 403 when disabled")
            }

            val protectedApiRoutes = listOf(
                "$base/api/v1/client/mcp/config",
                "$base/api/v1/client/mcp",
                "$base/api/v1/client/command",
                "$base/api/v1/client/exit",
            )
            for (routeUrl in protectedApiRoutes) {
                http.getWithToken(routeUrl).use { resp ->
                    assertEquals(401, resp.code, "Unauthenticated $routeUrl must still return 401")
                }
            }
        } finally {
            server.stop(100, 500)
        }
    }

    @Test
    fun `mcp tools call serializes NaN and Infinity floating point fields as null without throwing`() = runBlocking {
        McpAccessPolicy.configureFromLaunchFlag("full")

        val out = McpInteropServer.dispatchJsonRpcPayload(
            """{"jsonrpc":"2.0","id":77,"method":"tools/call","params":{"name":"getGameState","arguments":{}}}""",
        ) { _, _ ->
            mapOf(
                "inGame" to false,
                "tps" to Double.NaN,
                "nested" to mapOf("drift" to Float.POSITIVE_INFINITY, "ok" to 20.0),
            )
        }
        assertEquals(200, out.statusCode)
        val result = JsonParser.parseString(requireNotNull(out.jsonBody)).asJsonObject.getAsJsonObject("result")
        assertFalse(result.get("isError").asBoolean, "NaN TPS must not fail MCP serialization")
        val payload = JsonParser.parseString(result.getAsJsonArray("content")[0].asJsonObject.get("text").asString)
            .asJsonObject
        assertFalse(payload.get("inGame").asBoolean)
        assertTrue(!payload.has("tps") || payload.get("tps").isJsonNull)
        assertEquals(20.0, payload.getAsJsonObject("nested").get("ok").asDouble)
    }

    private fun startMcpAuthTestServer(mcpToken: String? = TEST_MCP_TOKEN): EmbeddedServer<*, *> =
        embeddedServer(CIO, host = "127.0.0.1", port = 0) {
            install(StatusPages) {
                exception<HttpStatusException> { call, cause ->
                    call.respond(cause.status, cause.body)
                }
            }
            installGson(interopGson)
            install(AuthPlugin) {
                authCode = TEST_INTERNAL_AUTH_CODE
                mcpAuthToken = mcpToken
            }
            routing {
                mcpRoutes()
                route("/api/v1/client") {
                    get("/mcp/config") { call.respondText("ok") }
                    get("/mcp") { call.respondText("ok") }
                    get("/command") { call.respondText("ok") }
                    get("/exit") { call.respondText("ok") }
                    post("/mcp/config") { call.respondText("ok") }
                }
            }
        }.apply { start(wait = false) }

    private fun OkHttpClient.postMcp(
        url: String,
        body: String,
        bearer: String? = null,
        xAuthCode: String? = null,
    ) = newCall(
        Request.Builder()
            .url(url)
            .apply {
                if (bearer != null) header("Authorization", "Bearer $bearer")
                if (xAuthCode != null) header("X-Auth-Code", xAuthCode)
            }
            .post(body.toRequestBody("application/json".toMediaType()))
            .build(),
    ).execute()

    private fun OkHttpClient.getWithToken(
        url: String,
        bearer: String? = null,
        xAuthCode: String? = null,
    ) = newCall(
        Request.Builder()
            .url(url)
            .apply {
                if (bearer != null) header("Authorization", "Bearer $bearer")
                if (xAuthCode != null) header("X-Auth-Code", xAuthCode)
            }
            .get()
            .build(),
    ).execute()
}
