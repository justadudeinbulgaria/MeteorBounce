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
import kotlinx.coroutines.runBlocking
import net.ccbluex.liquidbounce.frankenstein.goals.GoalTaskManager
import net.ccbluex.liquidbounce.frankenstein.goals.model.ChestKey
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalRequest
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSessionState
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSource
import net.ccbluex.liquidbounce.frankenstein.goals.model.ItemRequirement
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerWorldSnapshot
import net.ccbluex.liquidbounce.frankenstein.goals.model.RememberedChest
import net.ccbluex.liquidbounce.frankenstein.goals.model.WorkstationType
import net.ccbluex.liquidbounce.frankenstein.goals.planner.ChestMemoryStore
import net.ccbluex.liquidbounce.frankenstein.goals.planner.GoalPlanner
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class McpGoalToolsTest {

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
        GoalTaskManager.cancel("test_reset")
        ChestMemoryStore.clear()
        McpBlueprintBuilder.emergencyStop()
        McpBlueprintBuilder.ensureGoalMutualExclusionWired()
        McpGoalTools.wirePolicyHooks()
        McpAccessPolicy.onStateChanged = null
        McpAccessPolicy.configureFromLaunchFlag(null)
    }

    @Test
    fun `all 10 goal tools are registered in McpInteropServer with expected names and scopes`() = runBlocking {
        val expectedScopes: Map<String, Set<McpScope>> = mapOf(
            "planGoal" to setOf(McpScope.OBSERVE),
            "startGoal" to setOf(McpScope.NAVIGATION, McpScope.INVENTORY, McpScope.WORLD_BUILD),
            "goalStatus" to setOf(McpScope.OBSERVE),
            "pauseGoal" to setOf(McpScope.NAVIGATION),
            "resumeGoal" to setOf(McpScope.NAVIGATION),
            "cancelGoal" to setOf(McpScope.NAVIGATION),
            "getChestMemory" to setOf(McpScope.OBSERVE),
            "withdrawFromChest" to setOf(McpScope.NAVIGATION, McpScope.INVENTORY),
            "smeltItem" to setOf(McpScope.INVENTORY, McpScope.WORLD_BUILD, McpScope.NAVIGATION),
            "huntMob" to setOf(McpScope.COMBAT_ENTITY, McpScope.NAVIGATION),
        )

        val registered = McpToolCatalog.buildTools().associateBy { it.name }
        for ((toolName, scopes) in expectedScopes) {
            val tool = assertNotNull(registered[toolName], "Expected tool '$toolName' to be registered")
                .let { registered.getValue(toolName) }
            assertEquals(scopes, tool.requiredScopes, "Unexpected scopes for '$toolName'")
        }

        McpAccessPolicy.configureFromLaunchFlag("observe")
        val observeTools = McpGoalTestRpc.listToolDescriptions(id = 1)
        for (readOnly in listOf("planGoal", "goalStatus", "getChestMemory")) {
            assertFalse(observeTools.getValue(readOnly).contains("[LOCKED"), "'$readOnly' must be unlocked in OBSERVE")
        }
        for (mutating in expectedScopes.keys - setOf("planGoal", "goalStatus", "getChestMemory")) {
            assertTrue(observeTools.getValue(mutating).contains("[LOCKED"), "'$mutating' must be locked in OBSERVE")
        }

        McpAccessPolicy.configureFromLaunchFlag("survival")
        val survivalTools = McpGoalTestRpc.listToolDescriptions(id = 2)
        for (toolName in expectedScopes.keys) {
            assertFalse(survivalTools.getValue(toolName).contains("[LOCKED"), "'$toolName' must unlock in SURVIVAL")
        }
    }

    @Test
    fun `parseGoalRequest parses item items kit blueprintVoxels and rejects invalid inputs`() {
        assertEquals(
            GoalRequest.AcquireItem("minecraft:iron_pickaxe", 2),
            McpGoalTools.parseGoalRequest(McpGoalTestRpc.json("""{"item":"iron_pick","count":2}""")),
        )
        assertEquals(
            GoalRequest.CompoundGoal(
                name = "Raid",
                targets = listOf(ItemRequirement("minecraft:torch", 16), ItemRequirement("minecraft:shield", 1)),
            ),
            McpGoalTools.parseGoalRequest(
                McpGoalTestRpc.json("""{"name":"Raid","items":[{"item":"torch","count":16},{"item":"shield"}]}"""),
            ),
        )
        assertEquals(
            GoalRequest.PresetKitGoal("nether_kit"),
            McpGoalTools.parseGoalRequest(McpGoalTestRpc.json("""{"kit":"nether_kit"}""")),
        )
        val bpJson = """{"name":"Hut","blueprintVoxels":[
            {"dx":0,"dy":0,"dz":0,"block":"oak_planks"},
            {"dx":1,"dy":0,"dz":0,"block":"minecraft:oak_planks"},
            {"dx":0,"dy":1,"dz":0,"block":"cobble"},
            {"dx":1,"dy":1,"dz":0,"block":"minecraft:air"}
        ]}"""
        assertEquals(
            GoalRequest.BlueprintPrepGoal(
                name = "Hut",
                targets = listOf(ItemRequirement("minecraft:oak_planks", 2), ItemRequirement("minecraft:cobblestone", 1)),
            ),
            McpGoalTools.parseGoalRequest(McpGoalTestRpc.json(bpJson)),
        )
        val invalid = listOf(
            """{}""",
            """{"item":"torch","kit":"nether_kit"}""",
            """{"item":"   "}""",
            """{"item":"torch","count":0}""",
            """{"items":[]}""",
            """{"blueprintVoxels":[{"dx":0,"dy":0,"dz":0,"block":"minecraft:air"}]}""",
        )
        for (raw in invalid) {
            assertThrows(IllegalArgumentException::class.java, {
                McpGoalTools.parseGoalRequest(McpGoalTestRpc.json(raw))
            }, "Expected invalid payload to fail: $raw")
        }
    }

    @Test
    fun `planGoal returns structured dry-run json for items kits compounds and blueprints`() = runBlocking {
        McpAccessPolicy.configureFromLaunchFlag("observe")

        val pickCall = McpGoalTestRpc.callTool("planGoal", """{"item":"iron_pickaxe","count":1}""", id = 10)
        assertFalse(pickCall.isError)
        val pickJson = pickCall.payloadObject()
        assertTrue(pickJson.get("feasible").asBoolean)
        assertFalse(pickJson.get("alreadySatisfied").asBoolean)
        assertFalse(pickJson.get("requiresHunting").asBoolean)
        assertTrue(pickJson.get("summary").asString.isNotBlank())
        assertTrue(pickJson.getAsJsonArray("blockers").isEmpty)
        assertTrue(pickJson.getAsJsonArray("orderedSteps").size() > 0)
        assertEquals("COMPOSITE", pickJson.getAsJsonObject("tree").get("type").asString)

        val woolCall = McpGoalTestRpc.callTool("planGoal", """{"item":"white_wool","count":3}""", id = 11)
        assertFalse(woolCall.isError)
        val woolJson = woolCall.payloadObject()
        assertTrue(woolJson.get("feasible").asBoolean)
        assertTrue(woolJson.get("requiresHunting").asBoolean)

        val kitCall = McpGoalTestRpc.callTool("planGoal", """{"kit":"nether_kit"}""", id = 12)
        assertFalse(kitCall.isError)
        assertTrue(kitCall.payloadObject().get("feasible").asBoolean)

        val bpCall = McpGoalTestRpc.callTool(
            "planGoal",
            """{"blueprintVoxels":[{"dx":0,"dy":0,"dz":0,"block":"oak_planks"},{"dx":1,"dy":0,"dz":0,"block":"cobblestone"}]}""",
            id = 13,
        )
        assertFalse(bpCall.isError)
        assertTrue(bpCall.payloadObject().get("feasible").asBoolean)
    }

    @Test
    fun `startGoal enforces dynamic COMBAT_ENTITY scope only when plan requires hunting`() = runBlocking {
        McpAccessPolicy.configureFromLaunchFlag("survival")
        McpAccessPolicy.setScope(McpScope.COMBAT_ENTITY, false)

        // Hunting plan (white_wool -> sheep) MUST be denied when COMBAT_ENTITY is off
        val deniedWool = McpGoalTestRpc.callTool("startGoal", """{"item":"white_wool","count":1}""", id = 20)
        assertTrue(deniedWool.isError, "startGoal for white_wool must be denied when COMBAT_ENTITY is off")
        assertTrue(deniedWool.text.contains("COMBAT_ENTITY"), "Denial should mention COMBAT_ENTITY: ${deniedWool.text}")
        assertFalse(GoalTaskManager.isRunning(), "Denied startGoal must not start a goal session")
        assertFalse(McpAccessPolicy.snapshot().recentCalls.last().allowed)

        // Non-hunting plan (iron_pickaxe) MUST succeed cleanly even with COMBAT_ENTITY off
        val allowedPick = McpGoalTestRpc.callTool("startGoal", """{"item":"iron_pickaxe","count":1}""", id = 21)
        assertFalse(allowedPick.isError, "startGoal for iron_pickaxe should succeed without COMBAT_ENTITY: ${allowedPick.text}")
        val pickBody = allowedPick.payloadObject()
        assertTrue(pickBody.get("started").asBoolean)
        assertNotNull(pickBody.get("sessionId"))
        assertTrue(GoalTaskManager.isRunning())

        // Re-enabling COMBAT_ENTITY allows white_wool to start cleanly
        GoalTaskManager.cancel("test_next")
        McpAccessPolicy.setScope(McpScope.COMBAT_ENTITY, true)
        val allowedWool = McpGoalTestRpc.callTool("startGoal", """{"item":"white_wool","count":1}""", id = 22)
        assertFalse(allowedWool.isError, "startGoal for white_wool should succeed with COMBAT_ENTITY on")
        assertTrue(allowedWool.payloadObject().get("started").asBoolean)
    }

    @Test
    fun `withdrawFromChest refuses unremembered SMP coordinates and getChestMemory filters remembered chests`() =
        runBlocking {
            McpAccessPolicy.configureFromLaunchFlag("survival")
            val refused = McpGoalTestRpc.callTool(
                "withdrawFromChest",
                """{"x":100,"y":64,"z":100,"item":"diamond","count":2}""",
                id = 30,
            )
            assertFalse(refused.isError)
            assertFalse(refused.payloadObject().get("started").asBoolean)
            assertEquals(
                "Container at (100, 64, 100) has not been opened/remembered; refusing to open unknown SMP container",
                refused.payloadObject().get("error").asString,
            )
            assertFalse(GoalTaskManager.isRunning())

            val nowMs = System.currentTimeMillis()
            McpGoalTestRpc.rememberChest(
                dimension = "minecraft:overworld",
                pos = BlockPos(4, 0, 4),
                blockId = "minecraft:chest",
                items = mapOf("minecraft:iron_ingot" to 12, "minecraft:oak_planks" to 32),
                seenMs = nowMs - 2_000L,
            )
            McpGoalTestRpc.rememberChest(
                dimension = "minecraft:the_nether",
                pos = BlockPos(50, 64, 50),
                blockId = "minecraft:barrel",
                items = mapOf("minecraft:blaze_rod" to 4),
                seenMs = nowMs - 5_000L,
            )

            val memJson = McpGoalTestRpc.callTool(
                "getChestMemory",
                """{"item":"iron_ingot","radius":16,"dimension":"overworld"}""",
                id = 31,
            ).payloadObject()
            assertEquals(2, memJson.get("totalChests").asInt)
            assertEquals(1, memJson.get("matchedCount").asInt)
            val firstChest = memJson.getAsJsonArray("chests")[0].asJsonObject
            assertEquals("minecraft:overworld", firstChest.get("dimension").asString)
            assertEquals("minecraft:chest", firstChest.get("blockId").asString)
            assertEquals(12, firstChest.getAsJsonObject("itemCounts").get("minecraft:iron_ingot").asInt)
            assertTrue(firstChest.get("ageMs").asLong >= 0L)

            val allowed = McpGoalTestRpc.callTool(
                "withdrawFromChest",
                """{"x":4,"y":0,"z":4,"item":"iron_ingot","count":4}""",
                id = 32,
            )
            assertFalse(allowed.isError)
            assertTrue(allowed.payloadObject().get("started").asBoolean)
        }

    @Test
    fun `smeltItem resolves stone output-first and input stone to smooth_stone and huntMob validates args`() =
        runBlocking {
            val localSnap = PlannerWorldSnapshot(
                inventoryCounts = mapOf(
                    "minecraft:cobblestone" to 16,
                    "minecraft:stone" to 16,
                    "minecraft:raw_iron" to 8,
                    "minecraft:coal" to 8,
                ),
                nearbyWorkstations = mapOf(WorkstationType.FURNACE to BlockPos(1, 0, 1)),
            )
            val stoneNode = GoalPlanner.plan(
                McpGoalTools.parseDirectSmeltRequest(McpGoalTestRpc.json("""{"item":"stone","count":4}""")),
                localSnap,
            ).orderedLeafSteps.filterIsInstance<GoalNode.SmeltNode>().single()
            assertEquals("minecraft:cobblestone", stoneNode.inputItemId)
            assertEquals("minecraft:stone", stoneNode.outputItemId)

            val smoothNode = GoalPlanner.plan(
                McpGoalTools.parseDirectSmeltRequest(McpGoalTestRpc.json("""{"input":"stone","count":2}""")),
                localSnap,
            ).orderedLeafSteps.filterIsInstance<GoalNode.SmeltNode>().single()
            assertEquals("minecraft:stone", smoothNode.inputItemId)
            assertEquals("minecraft:smooth_stone", smoothNode.outputItemId)

            val ironNode = GoalPlanner.plan(
                McpGoalTools.parseDirectSmeltRequest(McpGoalTestRpc.json("""{"item":"raw_iron","count":3}""")),
                localSnap,
            ).orderedLeafSteps.filterIsInstance<GoalNode.SmeltNode>().single()
            assertEquals("minecraft:raw_iron", ironNode.inputItemId)
            assertEquals("minecraft:iron_ingot", ironNode.outputItemId)

            assertThrows(IllegalArgumentException::class.java) {
                McpGoalTools.parseDirectSmeltRequest(McpGoalTestRpc.json("""{}"""))
            }
            assertThrows(IllegalArgumentException::class.java) {
                McpGoalTools.parseDirectHuntRequest(McpGoalTestRpc.json("""{}"""))
            }

            McpAccessPolicy.configureFromLaunchFlag("survival")
            McpGoalTestRpc.rememberChest(
                dimension = "minecraft:overworld",
                pos = BlockPos(2, 0, 2),
                blockId = "minecraft:chest",
                items = mapOf("minecraft:cobblestone" to 16, "minecraft:furnace" to 1, "minecraft:coal" to 8),
                seenMs = System.currentTimeMillis(),
            )
            val rpcSmelt = McpGoalTestRpc.callTool("smeltItem", """{"item":"stone","count":4}""", id = 40)
            assertFalse(rpcSmelt.isError)
            assertTrue(rpcSmelt.payloadObject().get("started").asBoolean)

            GoalTaskManager.cancel("test_hunt")
            val rpcHunt = McpGoalTestRpc.callTool("huntMob", """{"dropItem":"white_wool","count":2}""", id = 41)
            assertFalse(rpcHunt.isError)
            assertTrue(rpcHunt.payloadObject().get("started").asBoolean)
        }

    @Test
    fun `policy pause and scope revocation cancel MCP goals while sparing USER goals`() {
        McpAccessPolicy.configureFromLaunchFlag("survival")
        val req = GoalRequest.AcquireItem("minecraft:iron_pickaxe", 1)

        // 1. setPaused(true) cancels MCP-owned goal
        assertTrue(GoalTaskManager.start(req, GoalSource.MCP).started)
        assertTrue(GoalTaskManager.isRunning())
        McpAccessPolicy.setPaused(true)
        assertFalse(GoalTaskManager.isRunning())
        assertEquals(GoalSessionState.CANCELLED, GoalTaskManager.statusSnapshot().state)

        // 2. Revoking INVENTORY cancels MCP-owned goal
        McpAccessPolicy.setPaused(false)
        assertTrue(GoalTaskManager.start(req, GoalSource.MCP).started)
        McpAccessPolicy.setScope(McpScope.INVENTORY, false)
        assertFalse(GoalTaskManager.isRunning())

        // 3. Downgrading tier to OBSERVE cancels MCP-owned goal
        McpAccessPolicy.setTier(McpTier.SURVIVAL)
        assertTrue(GoalTaskManager.start(req, GoalSource.MCP).started)
        McpAccessPolicy.setTier(McpTier.OBSERVE)
        assertFalse(GoalTaskManager.isRunning())

        // 4. USER-owned goal MUST NEVER be cancelled by MCP pause, scope revocation, or tier downgrade
        McpAccessPolicy.setTier(McpTier.SURVIVAL)
        assertTrue(GoalTaskManager.start(req, GoalSource.USER).started)
        assertEquals(GoalSource.USER, GoalTaskManager.statusSnapshot().source)
        McpAccessPolicy.setPaused(true)
        McpAccessPolicy.setScope(McpScope.NAVIGATION, false)
        McpAccessPolicy.setTier(McpTier.OBSERVE)
        assertTrue(GoalTaskManager.isRunning(), "MCP kill-switches must never cancel a USER-owned goal")
        assertEquals(GoalSource.USER, GoalTaskManager.statusSnapshot().source)
    }

    @Test
    fun `goalStatus lifecycle controls getSmartStatus and blueprint mutual exclusion work end to end`() =
        runBlocking {
            McpAccessPolicy.configureFromLaunchFlag("survival")
            ChestMemoryStore.remember(
                RememberedChest(
                    key = ChestKey("minecraft:overworld", 6, 0, 6),
                    blockId = "minecraft:chest",
                    itemCounts = mapOf("minecraft:coal" to 16),
                    lastSeenMs = System.currentTimeMillis(),
                ),
            )

            val started = McpGoalTestRpc.callTool("startGoal", """{"item":"iron_pickaxe"}""", id = 50)
            assertFalse(started.isError)
            assertTrue(started.payloadObject().get("started").asBoolean)

            val status = McpGoalTestRpc.callTool("goalStatus", """{}""", id = 51).payloadObject()
            assertEquals("RUNNING", status.get("state").asString)
            assertEquals("MCP", status.get("source").asString)
            assertTrue(status.getAsJsonArray("orderedSteps").size() > 0)

            val smart = McpPerceptionTools.readSmartStatus()
            assertEquals(1, smart["chestMemoryCount"])
            @Suppress("UNCHECKED_CAST")
            val goalSummary = smart["goalPlanner"] as Map<String, Any?>
            assertEquals("RUNNING", goalSummary["state"])

            val bpErr = assertThrows(IllegalStateException::class.java) {
                McpBlueprintBuilder.startBlueprint(0, 64, 0, listOf(BlueprintVoxel(0, 0, 0, "minecraft:stone")))
            }
            assertTrue(bpErr.message?.contains("GoalPlanner is active") == true)
            val mineErr = assertThrows(IllegalStateException::class.java) {
                McpBlueprintBuilder.startMineBlock(x = 0, y = 64, z = 0, autoTool = true, maxTicks = 20)
            }
            assertTrue(mineErr.message?.contains("GoalPlanner is active") == true)

            val paused = McpGoalTestRpc.callTool("pauseGoal", """{}""", id = 52).payloadObject()
            assertEquals("PAUSED_USER", paused.get("state").asString)

            val resumed = McpGoalTestRpc.callTool("resumeGoal", """{}""", id = 53).payloadObject()
            assertTrue(resumed.get("started").asBoolean)

            val cancelled = McpGoalTestRpc.callTool("cancelGoal", """{}""", id = 54).payloadObject()
            assertEquals("CANCELLED", cancelled.get("state").asString)
            assertFalse(GoalTaskManager.isRunning())

            McpBlueprintBuilder.startBlueprint(0, 64, 0, listOf(BlueprintVoxel(0, 0, 0, "minecraft:stone")))
            assertTrue(GoalTaskManager.isExternalBuildActive())
            GoalTaskManager.cancelExternalBuild("user_goal_override")
            assertFalse(McpBlueprintBuilder.isActive())
        }

    @Test
    fun `MCP controls protect USER goals, canMcpHunt blocks hunting escalation, and disallowed chests are hidden`() =
        runBlocking {
            McpAccessPolicy.configureFromLaunchFlag("survival")
            assertTrue(GoalTaskManager.canMcpHunt())

            // 1. pauseGoal, resumeGoal, and cancelGoal cannot hijack a USER-owned goal
            assertTrue(GoalTaskManager.start(GoalRequest.AcquireItem("minecraft:iron_pickaxe", 1), GoalSource.USER).started)
            assertTrue(McpGoalTestRpc.callTool("pauseGoal", """{}""", id = 60).isError)
            assertEquals(GoalSessionState.RUNNING, GoalTaskManager.statusSnapshot().state)
            assertTrue(McpGoalTestRpc.callTool("cancelGoal", """{}""", id = 61).isError)
            assertEquals(GoalSessionState.RUNNING, GoalTaskManager.statusSnapshot().state)
            GoalTaskManager.pause("user_pause")
            assertTrue(McpGoalTestRpc.callTool("resumeGoal", """{}""", id = 62).isError)
            assertEquals(GoalSessionState.PAUSED_USER, GoalTaskManager.statusSnapshot().state)
            GoalTaskManager.cancel("user_cleanup")

            // 2. getChestMemory without radius excludes chests with explicitlyAllowed = false
            val nowMs = System.currentTimeMillis()
            McpGoalTestRpc.rememberChest(
                dimension = "minecraft:overworld",
                pos = BlockPos(4, 0, 4),
                blockId = "minecraft:chest",
                items = mapOf("minecraft:white_wool" to 2),
                seenMs = nowMs,
            )
            ChestMemoryStore.remember(
                RememberedChest(
                    key = ChestKey("minecraft:overworld", 8, 0, 8),
                    blockId = "minecraft:chest",
                    itemCounts = mapOf("minecraft:diamond" to 5),
                    lastSeenMs = nowMs,
                    explicitlyAllowed = false,
                ),
            )
            val memNoRadius = McpGoalTestRpc.callTool("getChestMemory", """{}""", id = 63).payloadObject()
            assertEquals(1, memNoRadius.get("matchedCount").asInt)
            assertEquals(4, memNoRadius.getAsJsonArray("chests")[0].asJsonObject.get("x").asInt)

            // 3. canMcpHunt blocks runtime escalation into HuntNode when COMBAT_ENTITY is off
            McpAccessPolicy.setScope(McpScope.COMBAT_ENTITY, false)
            assertFalse(GoalTaskManager.canMcpHunt())
            val chestWoolStart = McpGoalTestRpc.callTool("startGoal", """{"item":"white_wool","count":1}""", id = 64)
            assertFalse(chestWoolStart.isError, "Chest-backed wool goal should start without COMBAT_ENTITY")
            assertTrue(chestWoolStart.payloadObject().get("started").asBoolean)

            assertFalse(McpGoalTestRpc.callTool("pauseGoal", """{}""", id = 65).isError)
            ChestMemoryStore.clear()
            val deniedResume = McpGoalTestRpc.callTool("resumeGoal", """{}""", id = 66)
            assertTrue(deniedResume.isError, "Resuming wool goal after chest disappears must be denied without COMBAT_ENTITY")
            assertTrue(deniedResume.text.contains("COMBAT_ENTITY"))
            assertEquals(GoalSessionState.PAUSED_USER, GoalTaskManager.statusSnapshot().state)
            val directResume = GoalTaskManager.resumeForCaller(caller = GoalSource.MCP)
            assertFalse(directResume.started, "Wired canMcpHunt must prevent runtime re-plan from escalating to hunting")
            assertFalse(directResume.plan?.requiresHunting == true)
            assertFalse(GoalTaskManager.isRunning())
        }
}

private data class McpGoalRpcCallOutcome(
    val isError: Boolean,
    val text: String,
) {
    fun payloadObject(): JsonObject = JsonParser.parseString(text).asJsonObject
}

private object McpGoalTestRpc {

    fun json(raw: String): JsonObject = JsonParser.parseString(raw).asJsonObject

    fun rememberChest(
        dimension: String,
        pos: BlockPos,
        blockId: String,
        items: Map<String, Int>,
        seenMs: Long,
    ) {
        ChestMemoryStore.remember(
            RememberedChest(
                key = ChestKey(dimension, pos.x, pos.y, pos.z),
                blockId = blockId,
                itemCounts = items,
                lastSeenMs = seenMs,
            ),
        )
    }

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

    suspend fun callTool(name: String, argsJson: String, id: Int): McpGoalRpcCallOutcome {
        val rpc = """{"jsonrpc":"2.0","id":$id,"method":"tools/call","params":{"name":"$name","arguments":$argsJson}}"""
        val out = McpInteropServer.dispatchJsonRpcPayload(rpc)
        assertEquals(200, out.statusCode)
        val result = JsonParser.parseString(requireNotNull(out.jsonBody))
            .asJsonObject.getAsJsonObject("result")
        val text = result.getAsJsonArray("content")[0].asJsonObject.get("text").asString
        return McpGoalRpcCallOutcome(isError = result.get("isError").asBoolean, text = text)
    }
}
