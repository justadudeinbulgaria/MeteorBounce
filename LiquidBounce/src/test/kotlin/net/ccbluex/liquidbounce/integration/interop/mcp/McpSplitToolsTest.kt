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
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerPosture
import net.ccbluex.liquidbounce.frankenstein.split.SplitCommandResult
import net.ccbluex.liquidbounce.frankenstein.split.SplitCommandType
import net.ccbluex.liquidbounce.frankenstein.split.SplitCompanionMode
import net.ccbluex.liquidbounce.frankenstein.split.SplitLayout
import net.ccbluex.liquidbounce.frankenstein.split.SplitLifecycleState
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerCommand
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerTelemetry
import net.ccbluex.liquidbounce.frankenstein.split.SplitRole
import net.ccbluex.liquidbounce.frankenstein.split.SplitStatusSnapshot
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class McpSplitToolsTest {

    @BeforeEach
    @AfterEach
    fun resetState() {
        McpSplitTools.resetProvidersForTest()
        OpSecHardenedLock.resetSession()
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
    }

    @Test
    fun `getSplitStatus registers under OBSERVE and redacts pairing code, pid, proxy endpoint, and logs`() =
        runBlocking {
            val allTools = McpToolCatalog.buildTools()
            val statusTool = allTools.firstOrNull { it.name == "getSplitStatus" }
            val dispatchTool = allTools.firstOrNull { it.name == "dispatchSplitCommand" }
            assertNotNull(statusTool)
            assertNotNull(dispatchTool)
            assertEquals(setOf(McpScope.OBSERVE), statusTool!!.requiredScopes)
            assertEquals(setOf(McpScope.NAVIGATION), dispatchTool!!.requiredScopes)

            McpSplitTools.statusProvider = ::sampleLinkedSnapshot

            McpAccessPolicy.configureFromLaunchFlag("observe")
            val resp = callMcpTool("getSplitStatus", "{}")
            assertFalse(resp.isError, "getSplitStatus must succeed in OBSERVE tier: ${resp.text}")
            assertFalse(resp.text.contains("SECRET-PAIR-9999"), "pairingCode must never leak to MCP")
            assertFalse(resp.text.contains("98765"), "childPid must never leak to MCP")
            assertFalse(resp.text.contains("198.51.100.7"), "proxy host:port must never leak to MCP")
            assertFalse(resp.text.contains("sensitive jvm line"), "recentLogs must never leak to MCP")

            val json = JsonParser.parseString(resp.text).asJsonObject
            assertEquals("PRIMARY", json.get("role").asString)
            assertEquals("LINKED", json.get("state").asString)
            assertEquals("key.keyboard.f8", json.get("focusSwapKey").asString)
            val peer = json.getAsJsonObject("peer")
            assertEquals("SplitCompanion", peer.get("username").asString)
            assertTrue(peer.get("proxyActive").asBoolean)
        }

    @Test
    fun `dispatchSplitCommand enforces OBSERVE denial, OpSecHardenedLock, and safe command allowlist`() =
        runBlocking {
            val dispatched = ArrayList<SplitPeerCommand>()
            var swapCalls = 0
            McpSplitTools.commandDispatcher = { cmd ->
                dispatched.add(cmd)
                SplitCommandResult(true, "OK", "Dispatched ${cmd.type.name}")
            }
            McpSplitTools.focusSwapper = {
                swapCalls++
                SplitCommandResult(true, "OK", "Swapped focus")
            }

            // Denied under OBSERVE tier
            McpAccessPolicy.configureFromLaunchFlag("observe")
            val deniedObserve = callMcpTool("dispatchSplitCommand", """{"command":"FOLLOW_MAIN"}""")
            assertTrue(deniedObserve.isError)
            assertTrue(dispatched.isEmpty())

            // Allowed under SURVIVAL tier for all 5 safe allowlisted commands
            McpAccessPolicy.configureFromLaunchFlag("survival")
            val followRes = callMcpTool("dispatchSplitCommand", """{"command":"FOLLOW_PRIMARY","followRadius":50}""")
            assertFalse(followRes.isError, followRes.text)
            assertEquals(SplitCommandType.FOLLOW_MAIN, dispatched.last().type)
            assertEquals(12.0, dispatched.last().followRadius)

            val comeRes = callMcpTool("dispatchSplitCommand", """{"command":"COME_HERE"}""")
            assertFalse(comeRes.isError, comeRes.text)
            assertEquals(SplitCommandType.COME_HERE, dispatched.last().type)

            val holdRes = callMcpTool("dispatchSplitCommand", """{"command":"HOLD_POSITION"}""")
            assertFalse(holdRes.isError, holdRes.text)
            assertEquals(SplitCommandType.HOLD_POSITION, dispatched.last().type)

            val stopRes = callMcpTool("dispatchSplitCommand", """{"command":"STOP_ALL"}""")
            assertFalse(stopRes.isError, stopRes.text)
            assertEquals(SplitCommandType.STOP_ALL, dispatched.last().type)

            val swapRes = callMcpTool("dispatchSplitCommand", """{"command":"FOCUS_SWAP"}""")
            assertFalse(swapRes.isError, swapRes.text)
            assertEquals(1, swapCalls)

            // Rejects unsafe / non-allowlisted commands even under FULL tier
            McpAccessPolicy.configureFromLaunchFlag("full")
            for (unsafe in listOf("SHUTDOWN", "VAULT_LOGIN", "JOIN_SERVER", "SEND_CHAT", "BARITONE_CMD", "PEER_SELF_DESTRUCT")) {
                val rejected = callMcpTool("dispatchSplitCommand", """{"command":"$unsafe"}""")
                assertTrue(rejected.isError, "Unsafe command '$unsafe' must be rejected")
            }

            // Blocked when OpSecHardenedLock is active
            OpSecHardenedLock.onContextUpdated(
                ServerContextSnapshot(endpointKey = "hardened.test", posture = ServerPosture.HARDENED_ANTICHEAT),
            )
            assertTrue(OpSecHardenedLock.isLocked)
            val lockedResp = callMcpTool("dispatchSplitCommand", """{"command":"COME_HERE"}""")
            assertTrue(lockedResp.isError, "dispatchSplitCommand must be blocked under OpSecHardenedLock")
            // Read-only getSplitStatus remains allowed under OpSecHardenedLock
            val statusUnderLock = callMcpTool("getSplitStatus", "{}")
            assertFalse(statusUnderLock.isError, "getSplitStatus must remain readable under OpSecHardenedLock")
        }

    private data class RpcToolOutcome(val isError: Boolean, val text: String)

    private fun sampleLinkedSnapshot() = SplitStatusSnapshot(
        role = SplitRole.PRIMARY,
        state = SplitLifecycleState.LINKED,
        slotId = "alt-1",
        layout = SplitLayout.SIDE_BY_SIDE_50_50,
        swapSides = false,
        borderless = true,
        focusFollowsAudio = true,
        focusSwapKey = "key.keyboard.f8",
        secondaryHeapMb = 4096,
        childPid = 98765L,
        pairingCode = "SECRET-PAIR-9999",
        pairingExpiresAtMs = 1_800_000_000_000L,
        lastError = null,
        recentLogs = listOf("sensitive jvm line"),
        peer = SplitPeerTelemetry(
            pid = 98765L,
            username = "SplitCompanion",
            onlineAccount = false,
            connectedServer = "127.0.0.1:25565",
            isLanWorld = true,
            dimension = "minecraft:overworld",
            x = 12.5,
            y = 64.0,
            z = -4.25,
            health = 20f,
            maxHealth = 20f,
            absorption = 0f,
            hunger = 20,
            companionMode = SplitCompanionMode.FOLLOW_MAIN,
            activeTaskLabel = "Follow Main (3m)",
            proxySummary = "SOCKS5 198.51.100.7:1080",
            protocolSummary = "26.2",
            opSecLocked = false,
            windowFocused = false,
            updatedAtMs = 1_700_000_000_000L,
        ),
    )

    private suspend fun callMcpTool(name: String, argsJson: String): RpcToolOutcome {
        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"$name","arguments":$argsJson}}"""
        val http = McpInteropServer.dispatchJsonRpcPayload(body)
        assertEquals(200, http.statusCode)
        val root = JsonParser.parseString(http.jsonBody!!).asJsonObject
        if (root.has("error")) {
            return RpcToolOutcome(true, root.getAsJsonObject("error").get("message").asString)
        }
        val result = root.getAsJsonObject("result")
        val isErr = result.get("isError")?.asBoolean ?: false
        val text = result.getAsJsonArray("content")[0].asJsonObject.get("text").asString
        return RpcToolOutcome(isErr, text)
    }
}
