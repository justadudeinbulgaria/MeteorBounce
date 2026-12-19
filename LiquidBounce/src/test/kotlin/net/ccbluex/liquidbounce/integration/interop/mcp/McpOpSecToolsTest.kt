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

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecCountersSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PingStreamAnalysis
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerPosture
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerSoftware
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.buildServerContextJson
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.ccbluex.liquidbounce.utils.client.ServerObserver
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

class McpOpSecToolsTest {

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
        OpSecHardenedLock.resetSession()
        McpBlueprintBuilder.emergencyStop()
        McpBlueprintBuilder.ensureGoalMutualExclusionWired()
        ServerObserver.serverContext = ServerContextSnapshot()
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
    }

    @Test
    fun `getServerContext is registered as OBSERVE tool and serializes complete ServerContextSnapshot`() =
        runBlocking {
            val allTools = McpToolCatalog.buildTools()
            assertEquals(61, allTools.size, "Expected 61 total MCP tools including getServerContext, auth, interaction, and split tools")
            val tool = allTools.firstOrNull { it.name == "getServerContext" }
            assertNotNull(tool, "getServerContext must be registered in McpToolCatalog")
            assertEquals(setOf(McpScope.OBSERVE), tool!!.requiredScopes)

            val sampleCtx = McpOpSecTestRpc.sampleHardenedContext()
            ServerObserver.serverContext = sampleCtx
            OpSecHardenedLock.onContextUpdated(sampleCtx)
            McpAccessPolicy.configureFromLaunchFlag("observe")

            val descriptions = McpOpSecTestRpc.listToolDescriptions(id = 1)
            assertFalse(descriptions.getValue("getServerContext").contains("[LOCKED"))

            val outcome = McpOpSecTestRpc.callTool(name = "getServerContext", argsJson = "{}", id = 2)
            assertFalse(outcome.isError, "getServerContext must succeed under OBSERVE tier: ${outcome.text}")
            val json = outcome.payloadObject()
            assertCoreContextFields(json)
            assertPingAndCounterFields(json)
        }

    @Test
    fun `hardened AC lock denies non-OBSERVE tools even in FULL and sessionUnlockAll while allowing OBSERVE`() =
        runBlocking {
            McpAccessPolicy.configureFromLaunchFlag("full")
            McpAccessPolicy.enableSessionUnlockAll()

            val hardenedCtx = McpOpSecTestRpc.sampleHardenedContext()
            ServerObserver.serverContext = hardenedCtx
            OpSecHardenedLock.onContextUpdated(hardenedCtx)
            assertTrue(OpSecHardenedLock.isLocked, "Hardened AC multiplayer context must engage lock")

            val blockedChecks = listOf(
                "startGoal" to setOf(McpScope.NAVIGATION, McpScope.INVENTORY, McpScope.WORLD_BUILD),
                "placeBlock" to setOf(McpScope.WORLD_BUILD),
                "toggleModule" to setOf(McpScope.MODULES),
                "runCommand" to setOf(McpScope.COMMANDS),
                "smeltItem" to setOf(McpScope.INVENTORY, McpScope.WORLD_BUILD, McpScope.NAVIGATION),
                "huntMob" to setOf(McpScope.COMBAT_ENTITY, McpScope.NAVIGATION),
            )
            for ((toolName, scopes) in blockedChecks) {
                val res = McpAccessPolicy.checkToolAccess(toolName = toolName, requiredScopes = scopes)
                assertFalse(res.allowed, "Tool '$toolName' must be denied while Hardened-AC locked")
                assertFalse(res.denialMessage.isNullOrBlank(), "Denial message for '$toolName' must be non-blank")

                val rpcOutcome = McpOpSecTestRpc.callToolWithGuard(toolName = toolName, id = 10)
                assertTrue(rpcOutcome.isError, "RPC call to '$toolName' must be rejected at policy gate")
            }

            val allowedObserve = listOf("getServerContext", "planGoal", "getSmartStatus", "getChestMemory")
            val descriptions = McpOpSecTestRpc.listToolDescriptions(id = 11)
            for (toolName in allowedObserve) {
                assertTrue(
                    McpAccessPolicy.checkToolAccess(toolName = toolName, requiredScopes = setOf(McpScope.OBSERVE)).allowed,
                    "OBSERVE tool '$toolName' must stay allowed while locked",
                )
                assertFalse(descriptions.getValue(toolName).contains("[LOCKED"), "'$toolName' must remain unlocked")
            }
            assertTrue(descriptions.getValue("startGoal").contains("[LOCKED"))

            val serverCtxCall = McpOpSecTestRpc.callTool(name = "getServerContext", argsJson = "{}", id = 12)
            assertFalse(serverCtxCall.isError)
            assertTrue(serverCtxCall.payloadObject().get("hardenedLockActive").asBoolean)

            val planCall = McpOpSecTestRpc.callTool(
                name = "planGoal",
                argsJson = """{"item":"iron_pickaxe","count":1}""",
                id = 13,
            )
            assertFalse(planCall.isError, "planGoal must continue working while Hardened-AC locked")
        }

    @Test
    fun `PROBING_JOIN lock blocks active tools and session override plus resetSession restore access cleanly`() =
        runBlocking {
            McpAccessPolicy.configureFromLaunchFlag("full")
            McpAccessPolicy.enableSessionUnlockAll()

            val probingCtx = ServerContextSnapshot(
                endpointKey = "play.probing.net:25565",
                isSingleplayer = false,
                posture = ServerPosture.PROBING_JOIN,
                capturedAtMs = 1_765_000_000_000L,
            )
            ServerObserver.serverContext = probingCtx
            OpSecHardenedLock.onContextUpdated(probingCtx)
            assertTrue(OpSecHardenedLock.isLocked, "PROBING_JOIN multiplayer context must engage provisional lock")
            assertFalse(McpAccessPolicy.checkToolAccess("runCommand", setOf(McpScope.COMMANDS)).allowed)
            assertTrue(McpAccessPolicy.checkToolAccess("getServerContext", setOf(McpScope.OBSERVE)).allowed)

            // Human override immediately restores all non-OBSERVE MCP tools
            OpSecHardenedLock.setSessionOverride(true)
            assertFalse(OpSecHardenedLock.isLocked)
            assertTrue(OpSecHardenedLock.isSessionOverridden)
            assertTrue(McpAccessPolicy.checkToolAccess("startGoal", setOf(McpScope.NAVIGATION, McpScope.INVENTORY, McpScope.WORLD_BUILD)).allowed)
            assertTrue(McpAccessPolicy.checkToolAccess("placeBlock", setOf(McpScope.WORLD_BUILD)).allowed)
            assertTrue(McpAccessPolicy.checkToolAccess("toggleModule", setOf(McpScope.MODULES)).allowed)
            assertTrue(McpAccessPolicy.checkToolAccess("runCommand", setOf(McpScope.COMMANDS)).allowed)

            val overriddenJson = McpOpSecTestRpc.callTool(name = "getServerContext", argsJson = "{}", id = 20)
                .payloadObject()
            assertFalse(overriddenJson.get("hardenedLockActive").asBoolean)
            assertTrue(overriddenJson.get("hardenedLockOverridden").asBoolean)
            assertTrue(!overriddenJson.has("lockReason") || overriddenJson.get("lockReason").isJsonNull)

            // resetSession cleans up both lock and session override cleanly
            OpSecHardenedLock.resetSession()
            assertFalse(OpSecHardenedLock.isLocked)
            assertFalse(OpSecHardenedLock.isSessionOverridden)
            assertNull(OpSecHardenedLock.lockReason())
            assertTrue(McpAccessPolicy.checkToolAccess("runCommand", setOf(McpScope.COMMANDS)).allowed)
        }

    @Test
    fun `getSmartStatus and REST bridge serverContext expose compact and counter telemetry`() = runBlocking {
        val sampleCtx = McpOpSecTestRpc.sampleHardenedContext()
        ServerObserver.serverContext = sampleCtx
        OpSecHardenedLock.onContextUpdated(sampleCtx)
        McpAccessPolicy.configureFromLaunchFlag("observe")

        val smart = McpPerceptionTools.readSmartStatus()
        @Suppress("UNCHECKED_CAST")
        val compact = smart["serverContext"] as? Map<String, Any?>
        assertNotNull(compact, "getSmartStatus must include serverContext summary")
        assertEquals("play.example.net:25565", compact!!["endpointKey"])
        assertEquals("PAPER", compact["inferredSoftware"])
        assertEquals("HARDENED_ANTICHEAT", compact["posture"])
        assertEquals(true, compact["hardenedLockActive"])
        assertEquals(false, compact["hardenedLockOverridden"])
        assertEquals(20.0, compact["pingsPerSecond"])
        assertEquals(true, compact["hasInterleavedDualStream"])
        assertEquals("GrimAC", compact["detectedAntiCheat"])
        assertEquals("PAPER_SHARED_RNG", compact["enchantMode"])

        val smartRpc = McpOpSecTestRpc.callTool(name = "getSmartStatus", argsJson = "{}", id = 30)
        assertFalse(smartRpc.isError)
        assertTrue(smartRpc.payloadObject().has("serverContext"))

        val restJson = buildServerContextJson(sampleCtx)
        assertEquals("play.example.net:25565", restJson.get("endpointKey").asString)
        assertEquals("PAPER", restJson.get("inferredSoftware").asString)
        assertEquals("vanilla", restJson.get("rawBrand").asString)
        assertTrue(restJson.get("brandSpoofSuspected").asBoolean)
        assertTrue(restJson.get("enforcesSecureChat").asBoolean)
        assertEquals("HARDENED_ANTICHEAT", restJson.get("posture").asString)
        assertTrue(restJson.get("hardenedLockActive").asBoolean)
        assertFalse(restJson.get("hardenedLockOverridden").asBoolean)
        assertEquals(20.0, restJson.get("pingsPerSecond").asDouble, 0.001)
        assertTrue(restJson.get("hasInterleavedDualStream").asBoolean)
        assertEquals("GrimAC", restJson.get("detectedAntiCheat").asString)
        assertEquals("PAPER_SHARED_RNG", restJson.get("enchantMode").asString)
        val counters = restJson.getAsJsonObject("opSecCounters")
        assertEquals(14L, counters.get("strippedKnownPacks").asLong)
        assertEquals(2L, counters.get("blockedSsrfUrls").asLong)
        assertEquals(7L, counters.get("sandboxedTranslations").asLong)
    }

    @Test
    fun `OpSec module is protected by default denylist for toggles and setting edits even when unlocked`() =
        runBlocking {
            assertFalse(OpSecHardenedLock.isLocked)
            McpAccessPolicy.configureFromLaunchFlag("assisted")
            assertTrue("opsec" in McpAccessPolicy.DEFAULT_DENYLIST)
            assertTrue("OpSec" in McpAccessPolicy.snapshot().defaultDenylist)

            val toggleCheck = McpAccessPolicy.checkToolAccess(
                toolName = "toggleModule",
                requiredScopes = setOf(McpScope.MODULES),
                targetModuleName = "OpSec",
            )
            assertFalse(toggleCheck.allowed, "toggleModule(OpSec) must be blocked by default denylist")
            assertTrue(requireNotNull(toggleCheck.denialMessage).contains("OpSec"))

            val settingCheck = McpAccessPolicy.checkToolAccess(
                toolName = "setModuleSetting",
                requiredScopes = setOf(McpScope.MODULES),
                targetModuleName = "oPsEc",
            )
            assertFalse(settingCheck.allowed, "setModuleSetting(oPsEc) must be blocked by default denylist")

            val rpcToggle = McpOpSecTestRpc.callToolWithGuard(
                toolName = "toggleModule",
                argsJson = """{"name":"OpSec","enabled":false}""",
                id = 40,
            )
            assertTrue(rpcToggle.isError, "RPC toggleModule(OpSec) must be rejected at policy gate")

            val rpcSetting = McpOpSecTestRpc.callToolWithGuard(
                toolName = "setModuleSetting",
                argsJson = """{"module":"OpSec","setting":"LockOnHardenedAc","value":false}""",
                id = 41,
            )
            assertTrue(rpcSetting.isError, "RPC setModuleSetting(OpSec) must be rejected at policy gate")
        }

    @Test
    fun `McpBlueprintBuilder enforces Hardened-AC lock in start guards, tick policy, and lock engagement`() =
        runBlocking {
            McpAccessPolicy.configureFromLaunchFlag("full")
            McpBlueprintBuilder.startBlueprint(0, 64, 0, listOf(BlueprintVoxel(0, 0, 0, "minecraft:stone")))
            val holdDeferred = McpBlueprintBuilder.beginUseHoldOnMinecraftThread(40)
            val waiter = async {
                runCatching { McpBlueprintBuilder.awaitClientTicks(10, timeoutMs = 5_000L) }
            }
            while (McpBlueprintBuilder.pendingTickWaiterCount() == 0) {
                yield()
            }

            // Engaging OpSecHardenedLock immediately emergency-stops build, use-hold, and tick waiters
            val hardenedCtx = McpOpSecTestRpc.sampleHardenedContext()
            OpSecHardenedLock.onContextUpdated(hardenedCtx)
            assertTrue(OpSecHardenedLock.isLocked)
            assertFalse(McpBlueprintBuilder.isActive(), "Active blueprint must be stopped on lock engage")
            assertFalse(McpBlueprintBuilder.hasActiveUseHold(), "Active use-hold must be released on lock engage")
            assertTrue(holdDeferred.isCompleted, "Use-hold deferred must complete on lock engage")
            assertTrue(waiter.await().isFailure, "Pending tick waiters must abort on lock engage")
            assertEquals(0, McpBlueprintBuilder.pendingTickWaiterCount())

            // Direct startBlueprint and startMineBlock guards refuse execution while locked
            assertThrows(IllegalStateException::class.java) {
                McpBlueprintBuilder.startBlueprint(0, 64, 0, listOf(BlueprintVoxel(0, 0, 0, "minecraft:stone")))
            }
            assertThrows(IllegalStateException::class.java) {
                McpBlueprintBuilder.startMineBlock(x = 0, y = 64, z = 0, autoTool = true, maxTicks = 20)
            }

            // enforceLivePolicyOnTick aborts any stray use-hold while locked
            val lateHold = McpBlueprintBuilder.beginUseHoldOnMinecraftThread(20)
            assertTrue(McpBlueprintBuilder.enforceLivePolicyOnTick())
            assertFalse(McpBlueprintBuilder.hasActiveUseHold())
            assertTrue(lateHold.isCompleted)
        }

    private fun assertCoreContextFields(json: JsonObject) {
        assertEquals("play.example.net:25565", json.get("endpointKey").asString)
        assertEquals(3L, json.get("sessionTransferEpoch").asLong)
        assertFalse(json.get("isSingleplayer").asBoolean)
        assertEquals("vanilla", json.get("rawBrand").asString)
        assertEquals("PAPER", json.get("inferredSoftware").asString)
        assertTrue(json.get("brandSpoofSuspected").asBoolean)
        assertEquals("26.2", json.get("serverVersion").asString)
        assertTrue(json.get("onlineMode").asBoolean)
        assertTrue(json.get("enforcesSecureChat").asBoolean)
        assertFalse(json.get("reducedDebugInfo").asBoolean)
        assertEquals(10, json.get("chunkRadius").asInt)
        assertEquals(8, json.get("simulationDistance").asInt)
        assertEquals(listOf("minecraft:core@26.2"), json.getAsJsonArray("knownPacksOffered").map { it.asString })
        assertEquals(
            listOf("bungeecord:main", "minecraft:brand"),
            json.getAsJsonArray("decodedServerChannels").map { it.asString },
        )
        assertEquals(listOf("grim", "paper"), json.getAsJsonArray("commandNamespaces").map { it.asString })
        assertEquals("GrimAC", json.get("detectedAntiCheat").asString)
        assertEquals("PAPER_SHARED_RNG", json.get("enchantMode").asString)
        assertEquals("HARDENED_ANTICHEAT", json.get("posture").asString)
        assertTrue(json.get("hardenedLockActive").asBoolean)
        assertFalse(json.get("hardenedLockOverridden").asBoolean)
        assertTrue(json.get("lockReason").asString.isNotBlank())
        assertEquals(1_765_000_000_000L, json.get("capturedAtMs").asLong)
    }

    private fun assertPingAndCounterFields(json: JsonObject) {
        val ping = json.getAsJsonObject("pingAnalysis")
        assertEquals(20.0, ping.get("pingsPerSecond").asDouble, 0.001)
        assertEquals(40, ping.get("initial40TickPings").asInt)
        assertEquals(2, ping.get("distinctNegativeStreams").asInt)
        assertTrue(ping.get("hasGrimPattern").asBoolean)
        assertTrue(ping.get("hasVulcanPattern").asBoolean)
        assertTrue(ping.get("hasInterleavedDualStream").asBoolean)
        assertTrue(ping.get("activeTransactionAcDetected").asBoolean)

        val counters = json.getAsJsonObject("opSecCounters")
        assertEquals(14L, counters.get("strippedKnownPacks").asLong)
        assertEquals(4L, counters.get("blockedChannels").asLong)
        assertEquals(1L, counters.get("rewrittenChannelPayloads").asLong)
        assertEquals(2L, counters.get("blockedSsrfUrls").asLong)
        assertEquals(3L, counters.get("isolatedCachePaths").asLong)
        assertEquals(1L, counters.get("isolatedCookies").asLong)
        assertEquals(0L, counters.get("blockedCookies").asLong)
        assertEquals(7L, counters.get("sandboxedTranslations").asLong)
        assertEquals(1L, counters.get("suppressedChatSessions").asLong)
        assertEquals(5L, counters.get("blockedTelemetryEvents").asLong)
        assertEquals(2L, counters.get("guardedDialogs").asLong)
    }
}

private data class McpOpSecRpcOutcome(
    val isError: Boolean,
    val text: String,
) {
    fun payloadObject(): JsonObject = JsonParser.parseString(text).asJsonObject
}

private object McpOpSecTestRpc {

    fun sampleHardenedContext(): ServerContextSnapshot = ServerContextSnapshot(
        endpointKey = "play.example.net:25565",
        sessionTransferEpoch = 3L,
        isSingleplayer = false,
        rawBrand = "vanilla",
        inferredSoftware = ServerSoftware.PAPER,
        brandSpoofSuspected = true,
        serverVersion = "26.2",
        onlineMode = true,
        enforcesSecureChat = true,
        reducedDebugInfo = false,
        chunkRadius = 10,
        simulationDistance = 8,
        knownPacksOffered = listOf("minecraft:core@26.2"),
        decodedServerChannels = setOf("minecraft:brand", "bungeecord:main"),
        commandNamespaces = setOf("paper", "grim"),
        pingAnalysis = PingStreamAnalysis(
            pingsPerSecond = 20.0,
            initial40TickPings = 40,
            distinctNegativeStreams = 2,
            hasGrimPattern = true,
            hasVulcanPattern = true,
            hasInterleavedDualStream = true,
            activeTransactionAcDetected = true,
        ),
        detectedAntiCheat = "GrimAC",
        enchantMode = "PAPER_SHARED_RNG",
        posture = ServerPosture.HARDENED_ANTICHEAT,
        hardenedLockActive = true,
        hardenedLockOverridden = false,
        blockedProbes = OpSecCountersSnapshot(
            strippedKnownPacks = 14L,
            blockedChannels = 4L,
            rewrittenChannelPayloads = 1L,
            blockedSsrfUrls = 2L,
            isolatedCachePaths = 3L,
            isolatedCookies = 1L,
            blockedCookies = 0L,
            sandboxedTranslations = 7L,
            suppressedChatSessions = 1L,
            blockedTelemetryEvents = 5L,
            guardedDialogs = 2L,
        ),
        capturedAtMs = 1_765_000_000_000L,
    )

    suspend fun listToolDescriptions(id: Int): Map<String, String> {
        val out = McpInteropServer.dispatchJsonRpcPayload("""{"jsonrpc":"2.0","id":$id,"method":"tools/list"}""")
        assertEquals(200, out.statusCode)
        val arr = JsonParser.parseString(requireNotNull(out.jsonBody))
            .asJsonObject.getAsJsonObject("result").getAsJsonArray("tools")
        return arr.associate { elem ->
            val obj = elem.asJsonObject
            obj.get("name").asString to obj.get("description").asString
        }
    }

    suspend fun callTool(name: String, argsJson: String, id: Int): McpOpSecRpcOutcome {
        val rpc = """{"jsonrpc":"2.0","id":$id,"method":"tools/call","params":{"name":"$name","arguments":$argsJson}}"""
        val out = McpInteropServer.dispatchJsonRpcPayload(rpc)
        assertEquals(200, out.statusCode)
        val result = JsonParser.parseString(requireNotNull(out.jsonBody))
            .asJsonObject.getAsJsonObject("result")
        val text = result.getAsJsonArray("content")[0].asJsonObject.get("text").asString
        return McpOpSecRpcOutcome(isError = result.get("isError").asBoolean, text = text)
    }

    suspend fun callToolWithGuard(toolName: String, id: Int, argsJson: String = "{}"): McpOpSecRpcOutcome {
        val rpc = """{"jsonrpc":"2.0","id":$id,"method":"tools/call","params":{"name":"$toolName","arguments":$argsJson}}"""
        val out = McpInteropServer.dispatchJsonRpcPayload(rpc) { calledName, _ ->
            error("Tool handler for '$calledName' must not execute while blocked by policy")
        }
        assertEquals(200, out.statusCode)
        val result = JsonParser.parseString(requireNotNull(out.jsonBody))
            .asJsonObject.getAsJsonObject("result")
        val text = result.getAsJsonArray("content")[0].asJsonObject.get("text").asString
        return McpOpSecRpcOutcome(isError = result.get("isError").asBoolean, text = text)
    }
}
