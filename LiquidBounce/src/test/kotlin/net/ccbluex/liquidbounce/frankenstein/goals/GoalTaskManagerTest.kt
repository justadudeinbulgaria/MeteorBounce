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
package net.ccbluex.liquidbounce.frankenstein.goals

import com.mojang.brigadier.CommandDispatcher
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.commands.client.CommandMeteorBounce
import net.ccbluex.liquidbounce.frankenstein.goals.exec.LeafTickOutcome
import net.ccbluex.liquidbounce.frankenstein.goals.model.ChestKey
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalPlanResult
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalRequest
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSessionState
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSource
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalStatusSnapshot
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerConfig
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerWorldSnapshot
import net.ccbluex.liquidbounce.frankenstein.goals.model.RememberedChest
import net.ccbluex.liquidbounce.frankenstein.goals.model.WorkstationType
import net.ccbluex.liquidbounce.frankenstein.goals.planner.GoalPlanner
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.GoalProgressCardModel
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Nested
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoalTaskManagerTest {

    private class FakeGoalRuntime : GoalSessionRuntime {
        override val temporaryWorkstations: MutableMap<WorkstationType, BlockPos> = LinkedHashMap()
        override var activeFurnacePos: BlockPos? = null

        var playerPos: BlockPos = BlockPos(0, 64, 0)
        var inventory: MutableMap<String, Int> = LinkedHashMap()
        var nearbyWorkstations: MutableMap<WorkstationType, BlockPos> = LinkedHashMap()
        var rememberedChests: MutableList<RememberedChest> = ArrayList()
        var survivalPreempting: Boolean = false
        var mcpHuntAllowed: Boolean = true

        var pauseForSurvivalCalls: Int = 0
        var abortCalls: Int = 0
        var leafTickCalls: Int = 0
        var reclaimTickCalls: Int = 0
        var lastPlannedConfig: PlannerConfig? = null
        val recordedBlacklistChests: MutableList<ChestKey> = ArrayList()
        val recordedBlacklistEntities: MutableList<Int> = ArrayList()

        var onTickLeaf: (GoalNode, Long) -> LeafTickOutcome = { _, _ -> LeafTickOutcome.InProgress("working") }
        var onTickReclaim: (BlockPos, Long) -> LeafTickOutcome = { _, _ -> LeafTickOutcome.Completed("reclaimed") }

        override fun startSession(config: PlannerConfig) = Unit

        override fun buildSnapshot(
            blacklistedChests: Set<ChestKey>,
            blacklistedItems: Set<String>,
        ): PlannerWorldSnapshot = PlannerWorldSnapshot(
            dimensionId = "minecraft:overworld",
            playerPos = playerPos,
            inventoryCounts = LinkedHashMap(inventory),
            nearbyWorkstations = LinkedHashMap(nearbyWorkstations),
            rememberedChests = rememberedChests.toList(),
            blacklistedChestKeys = blacklistedChests.toSet(),
            blacklistedItems = blacklistedItems.toSet(),
        )

        override fun plan(
            request: GoalRequest,
            snapshot: PlannerWorldSnapshot,
            config: PlannerConfig,
        ): GoalPlanResult {
            lastPlannedConfig = config
            return GoalPlanner.plan(request, snapshot, config)
        }

        override fun tickLeaf(node: GoalNode, tick: Long): LeafTickOutcome {
            leafTickCalls++
            return onTickLeaf(node, tick)
        }

        override fun tickReclaim(pos: BlockPos, tick: Long): LeafTickOutcome {
            reclaimTickCalls++
            return onTickReclaim(pos, tick)
        }

        override fun pauseForSurvival() {
            pauseForSurvivalCalls++
        }

        override fun abortActive() {
            abortCalls++
            activeFurnacePos = null
        }

        override fun isSurvivalPreempting(): Boolean = survivalPreempting

        override fun recordBlacklist(chest: ChestKey?, entityId: Int?) {
            if (chest != null) recordedBlacklistChests.add(chest)
            if (entityId != null) recordedBlacklistEntities.add(entityId)
        }

        override fun canMcpHunt(): Boolean = mcpHuntAllowed
    }

    @Nested
    inner class SurvivalPreemptionTests {

        @Test
        fun `survival preemption pauses leaf and auto resumes with replan after 5 consecutive healthy ticks`() {
            val runtime = FakeGoalRuntime()
            var clockMs = 1_000L
            val engine = GoalSessionEngine(runtime = runtime, nowMs = { clockMs })

            val started = engine.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.USER, PlannerConfig())
            assertTrue(started.started)
            assertEquals(GoalSessionState.RUNNING, engine.statusSnapshot().state)

            // Normal tick
            engine.tick(1L)
            assertEquals(1, runtime.leafTickCalls)

            // Survival preempts on tick 2
            runtime.survivalPreempting = true
            clockMs += 50L
            engine.tick(2L)
            assertEquals(GoalSessionState.PAUSED_SURVIVAL, engine.statusSnapshot().state)
            assertEquals(1, engine.statusSnapshot().survivalPauseCount)
            assertEquals(1, runtime.pauseForSurvivalCalls)
            assertEquals(1, runtime.leafTickCalls, "Leaf must not tick while survival is preempting")

            // 4 healthy ticks are not enough to resume
            runtime.survivalPreempting = false
            for (t in 3L..6L) {
                clockMs += 50L
                engine.tick(t)
                assertEquals(GoalSessionState.PAUSED_SURVIVAL, engine.statusSnapshot().state)
            }
            assertEquals(0, engine.statusSnapshot().replanCount)

            // Survival flares again -> resets healthy streak
            runtime.survivalPreempting = true
            clockMs += 50L
            engine.tick(7L)
            assertEquals(GoalSessionState.PAUSED_SURVIVAL, engine.statusSnapshot().state)
            assertEquals(1, engine.statusSnapshot().survivalPauseCount)

            // 4 more healthy ticks still paused; 5th consecutive healthy tick replans and resumes
            runtime.survivalPreempting = false
            for (t in 8L..11L) {
                clockMs += 50L
                engine.tick(t)
                assertEquals(GoalSessionState.PAUSED_SURVIVAL, engine.statusSnapshot().state)
            }
            clockMs += 50L
            engine.tick(12L)
            val resumed = engine.statusSnapshot()
            assertEquals(GoalSessionState.RUNNING, resumed.state)
            assertEquals(1, resumed.replanCount)
        }

        @Test
        fun `survival preemption during reclaiming skips reclaim immediately and completes goal`() {
            val runtime = FakeGoalRuntime()
            runtime.inventory["minecraft:oak_planks"] = 4
            runtime.temporaryWorkstations[WorkstationType.CRAFTING_TABLE] = BlockPos(2, 64, 0)
            runtime.onTickLeaf = { _, _ ->
                runtime.inventory["minecraft:crafting_table"] = 1
                LeafTickOutcome.Completed("crafted")
            }
            runtime.onTickReclaim = { _, _ -> LeafTickOutcome.InProgress("mining table") }

            val engine = GoalSessionEngine(runtime = runtime)
            val start = engine.start(GoalRequest.AcquireItem("minecraft:crafting_table", 1), GoalSource.USER, PlannerConfig())
            assertTrue(start.started)

            engine.tick(1L)
            assertEquals(GoalSessionState.RECLAIMING, engine.statusSnapshot().state)

            runtime.survivalPreempting = true
            engine.tick(2L)
            assertEquals(GoalSessionState.COMPLETED, engine.statusSnapshot().state)
            assertEquals(1, runtime.abortCalls)
            assertEquals(0, runtime.reclaimTickCalls)
        }

        @Test
        fun `loaded furnace resumes active SmeltNode directly across survival pause and user pause`() {
            val runtime = FakeGoalRuntime()
            val furnacePos = BlockPos(2, 64, 0)
            runtime.nearbyWorkstations[WorkstationType.FURNACE] = furnacePos
            runtime.inventory["minecraft:raw_iron"] = 2
            runtime.inventory["minecraft:coal"] = 1
            runtime.onTickLeaf = { node, _ ->
                assertIs<GoalNode.SmeltNode>(node)
                // Simulate furnace loaded: raw_iron and coal left player inventory and are inside the furnace
                runtime.inventory.clear()
                runtime.activeFurnacePos = furnacePos
                LeafTickOutcome.InProgress("smelting in furnace")
            }

            val engine = GoalSessionEngine(runtime = runtime)
            val req = GoalRequest.DirectSmeltGoal(itemId = "minecraft:iron_ingot", count = 2)
            assertTrue(engine.start(req, GoalSource.USER, PlannerConfig()).started)

            engine.tick(1L)
            assertEquals(furnacePos, runtime.activeFurnacePos)

            // Survival pause -> 5 healthy ticks must resume SmeltNode directly WITHOUT re-planning away the furnace
            runtime.survivalPreempting = true
            engine.tick(2L)
            assertEquals(GoalSessionState.PAUSED_SURVIVAL, engine.statusSnapshot().state)
            runtime.survivalPreempting = false
            for (t in 3L..7L) engine.tick(t)

            assertEquals(GoalSessionState.RUNNING, engine.statusSnapshot().state)
            assertEquals(0, engine.statusSnapshot().replanCount, "Must not replan away a loaded furnace")
            assertIs<GoalNode.SmeltNode>(engine.statusSnapshot().plan?.activeLeaf)

            // User pause -> resume must ALSO preserve activeFurnacePos and resume SmeltNode directly
            assertTrue(engine.pause("break", GoalSource.USER).started)
            assertEquals(furnacePos, runtime.activeFurnacePos)
            assertTrue(engine.resume(GoalSource.USER).started)
            assertEquals(GoalSessionState.RUNNING, engine.statusSnapshot().state)
            assertEquals(0, engine.statusSnapshot().replanCount)
            assertIs<GoalNode.SmeltNode>(engine.statusSnapshot().plan?.activeLeaf)
        }
    }

    @Nested
    inner class RetryAndBlacklistTests {

        @Test
        fun `pickaxe break Retry immediately replans replacement pickaxe before resuming mining`() {
            val runtime = FakeGoalRuntime()
            runtime.inventory["minecraft:stone_pickaxe"] = 1
            runtime.inventory["minecraft:cobblestone"] = 3
            runtime.inventory["minecraft:stick"] = 2
            runtime.nearbyWorkstations[WorkstationType.CRAFTING_TABLE] = BlockPos(2, 64, 0)

            runtime.onTickLeaf = { node, _ ->
                if (node is GoalNode.MineNode && node.targetItemId == "minecraft:raw_iron") {
                    runtime.inventory.remove("minecraft:stone_pickaxe")
                    LeafTickOutcome.Retry("pickaxe broke")
                } else {
                    LeafTickOutcome.InProgress("working")
                }
            }

            val engine = GoalSessionEngine(runtime = runtime)
            val start = engine.start(GoalRequest.AcquireItem("minecraft:raw_iron", 1), GoalSource.USER, PlannerConfig())
            assertTrue(start.started)
            assertIs<GoalNode.MineNode>(start.plan?.activeLeaf)

            engine.tick(1L)
            val after = engine.statusSnapshot()
            assertEquals(GoalSessionState.RUNNING, after.state)
            assertEquals(1, after.replanCount)
            val nextLeaf = assertIs<GoalNode.CraftNode>(after.plan?.activeLeaf)
            assertEquals("minecraft:stone_pickaxe", nextLeaf.outputItemId)
        }

        @Test
        fun `inaccessible chest Retry blacklists chest and falls back to next chest then mining`() {
            val runtime = FakeGoalRuntime()
            val chestA = ChestKey("minecraft:overworld", 4, 64, 0)
            val chestB = ChestKey("minecraft:overworld", 10, 64, 0)
            runtime.rememberedChests.add(
                RememberedChest(
                    key = chestA,
                    blockId = "minecraft:chest",
                    itemCounts = mapOf("minecraft:iron_ingot" to 4),
                    lastSeenMs = 100L,
                ),
            )
            runtime.rememberedChests.add(
                RememberedChest(
                    key = chestB,
                    blockId = "minecraft:chest",
                    itemCounts = mapOf("minecraft:iron_ingot" to 4),
                    lastSeenMs = 100L,
                ),
            )
            runtime.onTickLeaf = { node, _ ->
                when (node) {
                    is GoalNode.WithdrawChestNode ->
                        LeafTickOutcome.Retry("container protected", blacklistChest = node.chestKey)
                    else -> LeafTickOutcome.InProgress("fallback")
                }
            }

            val engine = GoalSessionEngine(runtime = runtime)
            val start = engine.start(GoalRequest.AcquireItem("minecraft:iron_ingot", 2), GoalSource.USER, PlannerConfig())
            assertTrue(start.started)
            val firstLeaf = assertIs<GoalNode.WithdrawChestNode>(start.plan?.activeLeaf)
            assertEquals(chestA, firstLeaf.chestKey)

            // Chest A fails -> falls back to Chest B
            engine.tick(1L)
            val secondLeaf = assertIs<GoalNode.WithdrawChestNode>(engine.statusSnapshot().plan?.activeLeaf)
            assertEquals(chestB, secondLeaf.chestKey)
            assertTrue(chestA in runtime.recordedBlacklistChests)

            // Chest B fails -> falls back to bootstrapping/mining route
            engine.tick(2L)
            val thirdLeaf = engine.statusSnapshot().plan?.activeLeaf
            assertNotNull(thirdLeaf)
            assertFalse(thirdLeaf is GoalNode.WithdrawChestNode)
            assertTrue(chestB in runtime.recordedBlacklistChests)
        }

        @Test
        fun `three retries on same leaf exhaust budget and blacklist chest or fail cleanly`() {
            val runtime = FakeGoalRuntime()
            val chestA = ChestKey("minecraft:overworld", 4, 64, 0)
            val chestB = ChestKey("minecraft:overworld", 10, 64, 0)
            runtime.rememberedChests.add(
                RememberedChest(
                    key = chestA,
                    blockId = "minecraft:chest",
                    itemCounts = mapOf("minecraft:cobblestone" to 8),
                    lastSeenMs = 100L,
                ),
            )
            runtime.rememberedChests.add(
                RememberedChest(
                    key = chestB,
                    blockId = "minecraft:chest",
                    itemCounts = mapOf("minecraft:cobblestone" to 8),
                    lastSeenMs = 100L,
                ),
            )
            runtime.onTickLeaf = { _, _ -> LeafTickOutcome.Retry("timed out waiting for container") }

            val engine = GoalSessionEngine(runtime = runtime)
            engine.start(GoalRequest.AcquireItem("minecraft:cobblestone", 4), GoalSource.USER, PlannerConfig())

            // Retries 1 & 2 stay on chest A; retry 3 blacklists chest A and switches to chest B
            engine.tick(1L)
            assertEquals(chestA, assertIs<GoalNode.WithdrawChestNode>(engine.statusSnapshot().plan?.activeLeaf).chestKey)
            engine.tick(2L)
            assertEquals(chestA, assertIs<GoalNode.WithdrawChestNode>(engine.statusSnapshot().plan?.activeLeaf).chestKey)
            engine.tick(3L)
            assertEquals(chestB, assertIs<GoalNode.WithdrawChestNode>(engine.statusSnapshot().plan?.activeLeaf).chestKey)

            // Direct top-level mining failure after 3 retries fails cleanly with lastError
            val directRuntime = FakeGoalRuntime()
            directRuntime.inventory["minecraft:wooden_pickaxe"] = 1
            directRuntime.onTickLeaf = { _, _ -> LeafTickOutcome.Retry("stalled mining") }
            val directEngine = GoalSessionEngine(runtime = directRuntime)
            directEngine.start(GoalRequest.AcquireItem("minecraft:cobblestone", 4), GoalSource.USER, PlannerConfig())
            directEngine.tick(1L)
            directEngine.tick(2L)
            assertEquals(GoalSessionState.RUNNING, directEngine.statusSnapshot().state)
            directEngine.tick(3L)
            assertEquals(GoalSessionState.FAILED, directEngine.statusSnapshot().state)
            assertTrue(directEngine.statusSnapshot().lastError.orEmpty().contains("stalled mining"))
        }

        @Test
        fun `runtime COMBAT_ENTITY gate blocks MCP chest fallback into HuntNode on replan`() {
            val runtime = FakeGoalRuntime()
            runtime.mcpHuntAllowed = false
            val woolChest = ChestKey("minecraft:overworld", 4, 64, 0)
            runtime.rememberedChests.add(
                RememberedChest(
                    key = woolChest,
                    blockId = "minecraft:chest",
                    itemCounts = mapOf("minecraft:white_wool" to 3),
                    lastSeenMs = 100L,
                ),
            )
            runtime.onTickLeaf = { node, _ ->
                assertFalse(node is GoalNode.HuntNode, "MCP must never escalate into HuntNode when COMBAT_ENTITY is off")
                LeafTickOutcome.Retry("Chest empty", blacklistChest = woolChest)
            }

            val engine = GoalSessionEngine(runtime = runtime)
            val start = engine.start(GoalRequest.AcquireItem("minecraft:white_wool", 2), GoalSource.MCP, PlannerConfig())
            assertTrue(start.started)
            assertEquals(false, runtime.lastPlannedConfig?.allowHunting)
            assertIs<GoalNode.WithdrawChestNode>(start.plan?.activeLeaf)

            // Chest turns out empty -> replan with allowHunting=false must block HuntNode and fail cleanly
            engine.tick(1L)
            val after = engine.statusSnapshot()
            assertEquals(false, runtime.lastPlannedConfig?.allowHunting)
            assertEquals(GoalSessionState.FAILED, after.state)
            assertFalse(after.plan?.orderedLeafSteps.orEmpty().any { it is GoalNode.HuntNode })
        }

        @Test
        fun `chooseFailureReason preserves root cause over blacklisted container blocker`() {
            val runtime = FakeGoalRuntime()
            val chestKey = ChestKey("minecraft:overworld", 4, 64, 0)
            runtime.rememberedChests.add(
                RememberedChest(
                    key = chestKey,
                    blockId = "minecraft:chest",
                    itemCounts = mapOf("minecraft:iron_ingot" to 4),
                    lastSeenMs = 100L,
                ),
            )
            runtime.onTickLeaf = { _, _ -> LeafTickOutcome.Retry("Chest empty", blacklistChest = chestKey) }

            val engine = GoalSessionEngine(runtime = runtime)
            val req = GoalRequest.DirectChestWithdrawGoal(
                dimensionId = "minecraft:overworld",
                x = 4,
                y = 64,
                z = 0,
                itemId = "minecraft:iron_ingot",
                count = 2,
            )
            assertTrue(engine.start(req, GoalSource.USER, PlannerConfig()).started)

            engine.tick(1L)
            val failed = engine.statusSnapshot()
            assertEquals(GoalSessionState.FAILED, failed.state)
            assertEquals("Chest empty", failed.lastError)
        }

        @Test
        fun `executor exception during tickLeaf is caught as Retry without crashing tick loop`() {
            val runtime = FakeGoalRuntime()
            runtime.inventory["minecraft:wooden_pickaxe"] = 1
            var attempts = 0
            runtime.onTickLeaf = { _, _ ->
                attempts++
                if (attempts == 1) {
                    error("synthetic executor NPE")
                }
                LeafTickOutcome.InProgress("recovered")
            }

            val engine = GoalSessionEngine(runtime = runtime)
            assertTrue(engine.start(GoalRequest.AcquireItem("minecraft:cobblestone", 2), GoalSource.USER, PlannerConfig()).started)

            engine.tick(1L)
            assertEquals(GoalSessionState.RUNNING, engine.statusSnapshot().state)
            assertEquals(1, runtime.abortCalls)
            assertEquals(1, engine.statusSnapshot().replanCount)

            engine.tick(2L)
            assertEquals(GoalSessionState.RUNNING, engine.statusSnapshot().state)
            assertEquals("recovered", engine.statusSnapshot().activeStepDetail)
        }
    }

    @Nested
    inner class ContentionAndLifecycleTests {

        @Test
        fun `USER blocks MCP while USER replaces existing USER or MCP goals`() {
            val runtime = FakeGoalRuntime()
            val engine = GoalSessionEngine(runtime = runtime)
            val cfg = PlannerConfig()

            val user1 = engine.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.USER, cfg)
            assertTrue(user1.started)
            assertEquals(GoalSource.USER, engine.statusSnapshot().source)

            // Incoming MCP rejected while USER goal active
            val mcpBlocked = engine.start(GoalRequest.AcquireItem("minecraft:stick", 4), GoalSource.MCP, cfg)
            assertFalse(mcpBlocked.started)
            assertTrue(mcpBlocked.error.orEmpty().contains("user-started", ignoreCase = true))
            assertEquals(user1.sessionId, engine.statusSnapshot().sessionId)

            // Incoming USER replaces active USER goal
            val user2 = engine.start(GoalRequest.AcquireItem("minecraft:stick", 4), GoalSource.USER, cfg)
            assertTrue(user2.started)
            assertEquals(1, runtime.abortCalls)
            assertEquals(GoalSource.USER, engine.statusSnapshot().source)

            // Cancel, start MCP -> duplicate MCP rejected, incoming USER replaces MCP
            engine.cancel("done")
            val mcp1 = engine.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.MCP, cfg)
            assertTrue(mcp1.started)
            val mcpDup = engine.start(GoalRequest.AcquireItem("minecraft:stick", 4), GoalSource.MCP, cfg)
            assertFalse(mcpDup.started)

            val userTakesOver = engine.start(GoalRequest.AcquireItem("minecraft:stick", 4), GoalSource.USER, cfg)
            assertTrue(userTakesOver.started)
            assertEquals(GoalSource.USER, engine.statusSnapshot().source)
        }

        @Test
        fun `infeasible USER start leaves active goal and external build completely untouched`() {
            val runtime = FakeGoalRuntime()
            var externalBuildActive = true
            var externalCancelCalls = 0
            val engine = GoalSessionEngine(
                runtime = runtime,
                isExternalBuildActive = { externalBuildActive },
                cancelExternalBuild = {
                    externalCancelCalls++
                    externalBuildActive = false
                },
            )

            // Active external build stays intact when infeasible USER goal is requested
            val infeasibleOnBuild = engine.start(GoalRequest.AcquireItem("minecraft:blaze_rod", 1), GoalSource.USER, PlannerConfig())
            assertFalse(infeasibleOnBuild.started)
            assertTrue(externalBuildActive, "Infeasible USER goal must not cancel external build")
            assertEquals(0, externalCancelCalls)

            // Start a valid USER goal (cancels external build once), then try an infeasible USER goal
            val validStart = engine.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.USER, PlannerConfig())
            assertTrue(validStart.started)
            assertEquals(1, externalCancelCalls)
            externalBuildActive = true

            val infeasibleWhileRunning =
                engine.start(GoalRequest.AcquireItem("minecraft:blaze_rod", 1), GoalSource.USER, PlannerConfig())
            assertFalse(infeasibleWhileRunning.started)
            assertEquals(validStart.sessionId, engine.statusSnapshot().sessionId)
            assertEquals(GoalSessionState.RUNNING, engine.statusSnapshot().state)
            assertEquals(0, runtime.abortCalls, "Infeasible USER goal must not abort running session")
            assertEquals(1, externalCancelCalls, "Infeasible USER goal must not cancel external build")
        }

        @Test
        fun `MCP pause resume and cancel callers cannot modify a USER started goal`() {
            val runtime = FakeGoalRuntime()
            val engine = GoalSessionEngine(runtime = runtime)

            val userStart = engine.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.USER, PlannerConfig())
            assertTrue(userStart.started)

            val mcpPause = engine.pause("mcp pause", GoalSource.MCP)
            assertFalse(mcpPause.started)
            assertTrue(mcpPause.error.orEmpty().contains("user-started", ignoreCase = true))
            assertEquals(GoalSessionState.RUNNING, engine.statusSnapshot().state)

            val mcpCancel = engine.cancel("mcp cancel", GoalSource.MCP)
            assertFalse(mcpCancel.started)
            assertTrue(mcpCancel.error.orEmpty().contains("user-started", ignoreCase = true))
            assertEquals(GoalSessionState.RUNNING, engine.statusSnapshot().state)

            // User pauses their own goal -> MCP still cannot resume or cancel it
            assertTrue(engine.pause("user pause", GoalSource.USER).started)
            assertEquals(GoalSessionState.PAUSED_USER, engine.statusSnapshot().state)

            val mcpResume = engine.resume(GoalSource.MCP)
            assertFalse(mcpResume.started)
            assertTrue(mcpResume.error.orEmpty().contains("user-started", ignoreCase = true))
            assertEquals(GoalSessionState.PAUSED_USER, engine.statusSnapshot().state)

            val mcpCancelPaused = engine.cancel("mcp cancel paused", GoalSource.MCP)
            assertFalse(mcpCancelPaused.started)
            assertEquals(GoalSessionState.PAUSED_USER, engine.statusSnapshot().state)

            // Verify GoalTaskManager caller-aware facade enforces the same USER protection
            try {
                assertTrue(GoalTaskManager.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.USER).started)
                assertFalse(GoalTaskManager.pauseForCaller("mcp", GoalSource.MCP).started)
                assertFalse(GoalTaskManager.cancelForCaller("mcp", GoalSource.MCP).started)
                assertTrue(GoalTaskManager.pauseForCaller("user", GoalSource.USER).started)
                assertFalse(GoalTaskManager.resumeForCaller(GoalSource.MCP).started)
                assertTrue(GoalTaskManager.resumeForCaller(GoalSource.USER).started)
            } finally {
                GoalTaskManager.cancel("test_cleanup")
            }
        }

        @Test
        fun `cancelIfMcpOwned cancels MCP goal and spares USER goal`() {
            val runtime = FakeGoalRuntime()
            val engine = GoalSessionEngine(runtime = runtime)
            val cfg = PlannerConfig()

            engine.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.USER, cfg)
            assertFalse(engine.cancelIfMcpOwned("MCP paused"))
            assertEquals(GoalSessionState.RUNNING, engine.statusSnapshot().state)

            engine.cancel("user stop")
            engine.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.MCP, cfg)
            assertTrue(engine.cancelIfMcpOwned("MCP paused"))
            assertEquals(GoalSessionState.CANCELLED, engine.statusSnapshot().state)
            assertFalse(engine.isRunning())
        }

        @Test
        fun `synchronous cancel stops immediately with zero post cancel leaf or reclaim ticks`() {
            val runtime = FakeGoalRuntime()
            runtime.temporaryWorkstations[WorkstationType.CRAFTING_TABLE] = BlockPos(2, 64, 0)
            val engine = GoalSessionEngine(runtime = runtime)

            engine.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.USER, PlannerConfig())
            engine.tick(1L)
            assertEquals(1, runtime.leafTickCalls)

            val cancelled = engine.cancel("emergency stop")
            assertTrue(cancelled.started)
            assertEquals(GoalSessionState.CANCELLED, cancelled.status?.state)
            assertEquals(1, runtime.abortCalls)
            assertFalse(engine.isRunning())

            engine.tick(2L)
            engine.tick(3L)
            assertEquals(1, runtime.leafTickCalls, "No leaf ticks allowed after cancel()")
            assertEquals(0, runtime.reclaimTickCalls, "No workstation reclaim allowed after cancel()")
        }

        @Test
        fun `external build mutual exclusion rejects MCP start and cancels build on USER start`() {
            val runtime = FakeGoalRuntime()
            var externalActive = true
            var externalCancelledReason: String? = null
            val engine = GoalSessionEngine(
                runtime = runtime,
                isExternalBuildActive = { externalActive },
                cancelExternalBuild = { reason ->
                    externalCancelledReason = reason
                    externalActive = false
                },
            )

            val mcpStart = engine.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.MCP, PlannerConfig())
            assertFalse(mcpStart.started)
            assertTrue(externalActive)

            val userStart = engine.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.USER, PlannerConfig())
            assertTrue(userStart.started)
            assertFalse(externalActive)
            assertNotNull(externalCancelledReason)
        }

        @Test
        fun `pause stops active leaf and resume replans from live inventory`() {
            val runtime = FakeGoalRuntime()
            val engine = GoalSessionEngine(runtime = runtime)

            engine.start(GoalRequest.AcquireItem("minecraft:torch", 4), GoalSource.USER, PlannerConfig())
            val paused = engine.pause("break")
            assertTrue(paused.started)
            assertEquals(GoalSessionState.PAUSED_USER, paused.status?.state)
            assertFalse(engine.isRunning())
            assertEquals(1, runtime.pauseForSurvivalCalls)

            // Satisfy goal while paused -> resume completes cleanly
            runtime.inventory["minecraft:torch"] = 4
            val resumed = engine.resume()
            assertTrue(resumed.started)
            assertNull(resumed.error)
            assertEquals(GoalSessionState.COMPLETED, resumed.status?.state)
        }
    }

    @Nested
    inner class ReclaimHudAndCliTests {

        @Test
        fun `normal completion reclaims reachable temporary stations within 4_5m and skips distant ones`() {
            val runtime = FakeGoalRuntime()
            runtime.playerPos = BlockPos(0, 64, 0)
            runtime.inventory["minecraft:oak_planks"] = 4
            runtime.temporaryWorkstations[WorkstationType.CRAFTING_TABLE] = BlockPos(3, 64, 0)
            runtime.temporaryWorkstations[WorkstationType.FURNACE] = BlockPos(25, 64, 0)

            runtime.onTickLeaf = { _, _ ->
                runtime.inventory["minecraft:crafting_table"] = 1
                LeafTickOutcome.Completed("crafted")
            }
            var reclaimCalls = 0
            runtime.onTickReclaim = { pos, _ ->
                reclaimCalls++
                assertEquals(BlockPos(3, 64, 0), pos)
                if (reclaimCalls == 1) LeafTickOutcome.InProgress("breaking table") else LeafTickOutcome.Completed("done")
            }

            val engine = GoalSessionEngine(runtime = runtime)
            engine.start(GoalRequest.AcquireItem("minecraft:crafting_table", 1), GoalSource.USER, PlannerConfig())

            engine.tick(1L)
            assertEquals(GoalSessionState.RECLAIMING, engine.statusSnapshot().state)
            engine.tick(2L)
            assertEquals(GoalSessionState.RECLAIMING, engine.statusSnapshot().state)
            engine.tick(3L)
            assertEquals(GoalSessionState.COMPLETED, engine.statusSnapshot().state)
            assertFalse(WorkstationType.CRAFTING_TABLE in runtime.temporaryWorkstations)
            assertTrue(WorkstationType.FURNACE in runtime.temporaryWorkstations)
        }

        @Test
        fun `reclaim bounds each station to 100 ticks and completes cleanly on timeout`() {
            val runtime = FakeGoalRuntime()
            runtime.inventory["minecraft:oak_planks"] = 4
            runtime.temporaryWorkstations[WorkstationType.CRAFTING_TABLE] = BlockPos(1, 64, 0)
            runtime.onTickLeaf = { _, _ ->
                runtime.inventory["minecraft:crafting_table"] = 1
                LeafTickOutcome.Completed("crafted")
            }
            runtime.onTickReclaim = { _, _ -> LeafTickOutcome.InProgress("still breaking") }

            val engine = GoalSessionEngine(runtime = runtime)
            engine.start(GoalRequest.AcquireItem("minecraft:crafting_table", 1), GoalSource.USER, PlannerConfig())
            engine.tick(1L)
            assertEquals(GoalSessionState.RECLAIMING, engine.statusSnapshot().state)

            for (t in 2L..101L) {
                engine.tick(t)
                assertEquals(GoalSessionState.RECLAIMING, engine.statusSnapshot().state)
            }
            engine.tick(102L)
            assertEquals(GoalSessionState.COMPLETED, engine.statusSnapshot().state)
            assertEquals(1, runtime.abortCalls)
        }

        @Test
        fun `GoalProgressCardModel displays active and recently finished goals for 15 seconds`() {
            val now = 100_000L
            assertFalse(GoalProgressCardModel.shouldDisplay(GoalStatusSnapshot(state = GoalSessionState.IDLE), now))
            assertTrue(GoalProgressCardModel.shouldDisplay(GoalStatusSnapshot(state = GoalSessionState.RUNNING), now))
            assertTrue(
                GoalProgressCardModel.shouldDisplay(
                    GoalStatusSnapshot(state = GoalSessionState.COMPLETED, updatedAtMs = now - 10_000L),
                    now,
                ),
            )
            assertFalse(
                GoalProgressCardModel.shouldDisplay(
                    GoalStatusSnapshot(state = GoalSessionState.COMPLETED, updatedAtMs = now - 16_000L),
                    now,
                ),
            )
            assertEquals("Running" to HudCard.GOOD, GoalProgressCardModel.badgeFor(GoalSessionState.RUNNING))
            assertEquals(
                "Survival Pause" to HudCard.WARN,
                GoalProgressCardModel.badgeFor(GoalSessionState.PAUSED_SURVIVAL),
            )
            assertEquals("Reclaiming" to HudCard.INFO, GoalProgressCardModel.badgeFor(GoalSessionState.RECLAIMING))
            assertEquals("Paused" to HudCard.WARN, GoalProgressCardModel.badgeFor(GoalSessionState.PAUSED_USER))
            assertEquals("Done" to HudCard.GOOD, GoalProgressCardModel.badgeFor(GoalSessionState.COMPLETED))
            assertEquals("Failed" to HudCard.BAD, GoalProgressCardModel.badgeFor(GoalSessionState.FAILED))
            assertEquals(0.5f, GoalProgressCardModel.progressFraction(GoalStatusSnapshot(completedSteps = 2, totalSteps = 4)))
            assertEquals(1.0f, GoalProgressCardModel.progressFraction(GoalStatusSnapshot(state = GoalSessionState.COMPLETED)))
            assertEquals(HudDefaults.GOALS, HudDefaults.all[HudDefaults.GOALS.name])
        }

        @Test
        fun `CommandMeteorBounce registers and parses all mb goal subcommands`() {
            MinecraftBootstrap.ensureInitialized()
            val dispatcher = CommandDispatcher<ClientCommandSource>()
            CommandMeteorBounce.register(dispatcher)
            val commands = listOf(
                "mb goal",
                "mb goal get iron_pickaxe",
                "mb goal get minecraft:torch 64",
                "mb goal kit nether_kit",
                "mb goal plan diamond_pickaxe",
                "mb goal plan cobblestone 32",
                "mb goal status",
                "mb goal pause",
                "mb goal resume",
                "mb goal cancel",
                "mb goal chests",
                "mb goal chests clear",
            )
            for (cmd in commands) {
                val parsed = dispatcher.parse(cmd, ClientCommandSource)
                assertTrue(
                    !parsed.reader.canRead() && parsed.exceptions.isEmpty(),
                    "'$cmd' failed to parse: ${parsed.exceptions}",
                )
            }
        }
    }
}
