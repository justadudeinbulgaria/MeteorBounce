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
import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.integration.interop.BridgeSessionDiscovery
import net.ccbluex.liquidbounce.integration.interop.BridgeSessionRecord
import net.ccbluex.liquidbounce.integration.interop.middleware.isSensitiveInteropUri
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class McpAndDiscoveryTest {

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
    fun `mcp initialize ping tools list and notifications follow streamable http json rpc 2_0`() = runBlocking {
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
            "frankenstein-tungsten",
            initResult.getAsJsonObject("serverInfo").get("name").asString,
        )
        assertTrue(initResult.getAsJsonObject("capabilities").has("tools"))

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
    fun `mcp tools call and batch rpc handle structured tool output and unknown tools`() = runBlocking {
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
}
