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

import net.ccbluex.liquidbounce.frankenstein.goals.model.CatalogCraftRecipe
import net.ccbluex.liquidbounce.frankenstein.goals.model.CatalogIngredientSpec
import net.ccbluex.liquidbounce.frankenstein.goals.model.ChestKey
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalRequest
import net.ccbluex.liquidbounce.frankenstein.goals.model.HuntMode
import net.ccbluex.liquidbounce.frankenstein.goals.model.ItemRequirement
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerConfig
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerWorldSnapshot
import net.ccbluex.liquidbounce.frankenstein.goals.model.RememberedChest
import net.ccbluex.liquidbounce.frankenstein.goals.model.ToolTier
import net.ccbluex.liquidbounce.frankenstein.goals.model.WorkstationType
import net.ccbluex.liquidbounce.frankenstein.goals.planner.GoalPlanner
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Nested
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoalPlannerTest {

    @Nested
    inner class BootstrappingAndLedgerTests {

        @Test
        fun `empty handed to iron pickaxe bootstraps wood stone furnace and smelt in order`() {
            val result = GoalPlanner.plan(
                GoalRequest.AcquireItem("minecraft:iron_pickaxe", 1),
                PlannerWorldSnapshot(),
            )

            assertTrue(result.feasible, "Expected feasible plan, blockers=${result.blockers}")
            assertFalse(result.alreadySatisfied)
            assertFalse(result.requiresHunting)

            val leaves = result.orderedLeafSteps
            val woodPickIdx = leaves.indexOfFirst { it is GoalNode.CraftNode && it.outputItemId == "minecraft:wooden_pickaxe" }
            val cobbleMineIdx = leaves.indexOfFirst { it is GoalNode.MineNode && it.targetItemId == "minecraft:cobblestone" }
            val stonePickIdx = leaves.indexOfFirst { it is GoalNode.CraftNode && it.outputItemId == "minecraft:stone_pickaxe" }
            val rawIronMineIdx = leaves.indexOfFirst { it is GoalNode.MineNode && it.targetItemId == "minecraft:raw_iron" }
            val furnaceStationIdx = leaves.indexOfFirst {
                it is GoalNode.EnsureWorkstationNode && it.stationType == WorkstationType.FURNACE
            }
            val smeltIronIdx = leaves.indexOfFirst { it is GoalNode.SmeltNode && it.outputItemId == "minecraft:iron_ingot" }
            val ironPickIdx = leaves.indexOfFirst { it is GoalNode.CraftNode && it.outputItemId == "minecraft:iron_pickaxe" }

            assertTrue(woodPickIdx in 0 until cobbleMineIdx, "wooden_pickaxe must precede cobblestone mining")
            assertTrue(stonePickIdx in (cobbleMineIdx + 1) until rawIronMineIdx, "stone_pickaxe must precede raw_iron mining")
            assertTrue(furnaceStationIdx in 0 until smeltIronIdx, "furnace workstation must precede smelting")
            assertTrue(rawIronMineIdx < smeltIronIdx, "raw_iron mining must precede smelting")
            assertEquals(leaves.lastIndex, ironPickIdx, "iron_pickaxe craft must be the final leaf step")
        }

        @Test
        fun `empty handed to diamond pickaxe chains wood stone iron and diamond pickaxes`() {
            val result = GoalPlanner.plan(
                GoalRequest.AcquireItem("diamond_pick", 1),
                PlannerWorldSnapshot(),
            )

            assertTrue(result.feasible, "Expected feasible plan, blockers=${result.blockers}")
            assertFalse(result.requiresHunting)
            val crafted = result.orderedLeafSteps.filterIsInstance<GoalNode.CraftNode>().map { it.outputItemId }
            val woodIdx = crafted.indexOf("minecraft:wooden_pickaxe")
            val stoneIdx = crafted.indexOf("minecraft:stone_pickaxe")
            val ironIdx = crafted.indexOf("minecraft:iron_pickaxe")
            val diamondIdx = crafted.indexOf("minecraft:diamond_pickaxe")

            assertTrue(woodIdx >= 0 && stoneIdx > woodIdx && ironIdx > stoneIdx && diamondIdx > ironIdx)
            val diamondMine = result.orderedLeafSteps.filterIsInstance<GoalNode.MineNode>()
                .first { it.targetItemId == "minecraft:diamond" }
            assertEquals(ToolTier.IRON, diamondMine.requiredPickaxeTier)
        }

        @Test
        fun `already owned item returns alreadySatisfied with empty leaf steps`() {
            val snapshot = PlannerWorldSnapshot(
                inventoryCounts = mapOf("minecraft:iron_pickaxe" to 1),
            )
            val result = GoalPlanner.plan(GoalRequest.AcquireItem("iron_pick", 1), snapshot)

            assertTrue(result.feasible)
            assertTrue(result.alreadySatisfied)
            assertTrue(result.orderedLeafSteps.isEmpty())
            assertNull(result.activeLeaf)
            assertFalse(result.requiresHunting)
        }

        @Test
        fun `iron kit deducts shared iron ingots and sticks once without double counting`() {
            val snapshot = PlannerWorldSnapshot(
                inventoryCounts = mapOf(
                    "minecraft:iron_ingot" to 3,
                    "minecraft:stick" to 2,
                ),
            )
            val result = GoalPlanner.plan(GoalRequest.PresetKitGoal("iron_kit"), snapshot)

            assertTrue(result.feasible, "Expected iron_kit feasible, blockers=${result.blockers}")
            val smeltedIron = result.orderedLeafSteps
                .filterIsInstance<GoalNode.SmeltNode>()
                .filter { it.outputItemId == "minecraft:iron_ingot" }
                .sumOf { it.outputCount }
            // Full iron_kit needs 5+8+7+4+3+2+1+3 = 33 iron ingots; 3 already in inventory -> exactly 30 smelted.
            assertEquals(30, smeltedIron)
        }

        @Test
        fun `nether kit deducts shared iron and sticks once and reuses crafted iron pickaxe`() {
            val snapshot = PlannerWorldSnapshot(
                inventoryCounts = mapOf(
                    "minecraft:iron_ingot" to 3,
                    "minecraft:stick" to 2,
                ),
            )
            val result = GoalPlanner.plan(GoalRequest.PresetKitGoal("nether_kit"), snapshot)

            assertTrue(result.feasible, "Expected nether_kit feasible, blockers=${result.blockers}")
            val ironPickCrafts = result.orderedLeafSteps
                .filterIsInstance<GoalNode.CraftNode>()
                .count { it.outputItemId == "minecraft:iron_pickaxe" }
            assertEquals(1, ironPickCrafts, "Iron pickaxe crafted for gold mining should satisfy nether_kit target too")

            val smeltedIron = result.orderedLeafSteps
                .filterIsInstance<GoalNode.SmeltNode>()
                .filter { it.outputItemId == "minecraft:iron_ingot" }
                .sumOf { it.outputCount }
            // nether_kit needs 3 (iron_pickaxe) + 1 (flint_and_steel) + 1 (shield) = 5; 3 owned -> 2 smelted.
            assertEquals(2, smeltedIron)

            val craftedSticks = result.orderedLeafSteps
                .filterIsInstance<GoalNode.CraftNode>()
                .filter { it.outputItemId == "minecraft:stick" }
                .sumOf { it.outputCount }
            // 2 sticks owned are consumed by iron_pickaxe; torch x16 needs 4 more sticks -> must craft >= 4 sticks.
            assertTrue(craftedSticks >= 4, "Torch sticks must not double-count sticks consumed by iron_pickaxe")
        }

        @Test
        fun `blueprint prep aggregates duplicate requirements cleanly`() {
            val snapshot = PlannerWorldSnapshot(
                inventoryCounts = mapOf("minecraft:oak_planks" to 6),
                nearbyWorkstations = mapOf(WorkstationType.CRAFTING_TABLE to BlockPos(1, 64, 1)),
            )
            val request = GoalRequest.BlueprintPrepGoal(
                name = "Watchtower",
                targets = listOf(
                    ItemRequirement("oak_planks", 4),
                    ItemRequirement("minecraft:oak_planks", 6),
                ),
            )
            val result = GoalPlanner.plan(request, snapshot)

            assertTrue(result.feasible)
            val plankCrafts = result.orderedLeafSteps
                .filterIsInstance<GoalNode.CraftNode>()
                .filter { it.outputItemId == "minecraft:oak_planks" }
                .sumOf { it.outputCount }
            // Total 10 needed, 6 owned -> need 4 -> 1 batch of 4 planks from 1 log.
            assertEquals(4, plankCrafts)
        }

        @Test
        fun `reserved mining pickaxe is never consumed as a craft ingredient`() {
            val superPickRecipe = CatalogCraftRecipe(
                outputItemId = "minecraft:super_pick",
                outputPerCraft = 1,
                width = 2,
                height = 1,
                cells = listOf(
                    CatalogIngredientSpec("minecraft:iron_pickaxe", setOf("minecraft:iron_pickaxe")),
                    CatalogIngredientSpec("minecraft:diamond", setOf("minecraft:diamond")),
                ),
            )
            val snapshot = PlannerWorldSnapshot(
                inventoryCounts = mapOf("minecraft:iron_pickaxe" to 1),
                nearbyWorkstations = mapOf(
                    WorkstationType.CRAFTING_TABLE to BlockPos(0, 64, 1),
                    WorkstationType.FURNACE to BlockPos(1, 64, 1),
                ),
                unlockedDynamicRecipes = listOf(superPickRecipe),
            )

            val result = GoalPlanner.plan(GoalRequest.AcquireItem("minecraft:super_pick", 1), snapshot)
            assertTrue(result.feasible, "Expected feasible plan, blockers=${result.blockers}")
            val craftedIronPicks = result.orderedLeafSteps
                .filterIsInstance<GoalNode.CraftNode>()
                .count { it.outputItemId == "minecraft:iron_pickaxe" }
            assertEquals(1, craftedIronPicks, "Must craft a separate iron_pickaxe rather than consuming reserved tool")
        }
    }

    @Nested
    inner class ChestSmeltAndFuelTests {

        @Test
        fun `withdraws from nearest remembered chest before mining and falls back when blacklisted`() {
            val chest1 = RememberedChest(
                key = ChestKey("minecraft:overworld", 4, 64, 0),
                blockId = "minecraft:chest",
                itemCounts = mapOf("minecraft:iron_ingot" to 3, "minecraft:stick" to 2),
                lastSeenMs = 1_000L,
            )
            val chest2 = RememberedChest(
                key = ChestKey("minecraft:overworld", 12, 64, 0),
                blockId = "minecraft:chest",
                itemCounts = mapOf("minecraft:iron_ingot" to 3, "minecraft:stick" to 2),
                lastSeenMs = 2_000L,
            )
            val baseSnapshot = PlannerWorldSnapshot(
                playerPos = BlockPos(0, 64, 0),
                nearbyWorkstations = mapOf(WorkstationType.CRAFTING_TABLE to BlockPos(1, 64, 0)),
                rememberedChests = listOf(chest2, chest1),
            )

            val primary = GoalPlanner.plan(GoalRequest.AcquireItem("minecraft:iron_pickaxe", 1), baseSnapshot)
            assertTrue(primary.feasible)
            val withdrawals = primary.orderedLeafSteps.filterIsInstance<GoalNode.WithdrawChestNode>()
            assertEquals(2, withdrawals.size)
            assertTrue(withdrawals.all { it.chestKey == chest1.key }, "Should withdraw from nearest chest1")
            assertTrue(primary.orderedLeafSteps.none { it is GoalNode.MineNode || it is GoalNode.SmeltNode })

            val withBlacklist = baseSnapshot.copy(blacklistedChestKeys = setOf(chest1.key))
            val fallback = GoalPlanner.plan(GoalRequest.AcquireItem("minecraft:iron_pickaxe", 1), withBlacklist)
            assertTrue(fallback.feasible)
            val fallbackWithdrawals = fallback.orderedLeafSteps.filterIsInstance<GoalNode.WithdrawChestNode>()
            assertTrue(fallbackWithdrawals.all { it.chestKey == chest2.key }, "Should fall back to chest2")

            val allBlacklisted = baseSnapshot.copy(blacklistedChestKeys = setOf(chest1.key, chest2.key))
            val mined = GoalPlanner.plan(GoalRequest.AcquireItem("minecraft:iron_pickaxe", 1), allBlacklisted)
            assertTrue(mined.feasible)
            assertTrue(mined.orderedLeafSteps.any { it is GoalNode.MineNode && it.targetItemId == "minecraft:raw_iron" })
        }

        @Test
        fun `smelt fuel prefers owned coal then owned planks then mines coal`() {
            val withCoal = PlannerWorldSnapshot(
                inventoryCounts = mapOf(
                    "minecraft:raw_iron" to 3,
                    "minecraft:coal" to 2,
                    "minecraft:oak_planks" to 8,
                ),
                nearbyWorkstations = mapOf(WorkstationType.FURNACE to BlockPos(2, 64, 0)),
            )
            val coalSmelt = GoalPlanner.plan(GoalRequest.AcquireItem("minecraft:iron_ingot", 3), withCoal)
                .orderedLeafSteps.filterIsInstance<GoalNode.SmeltNode>().single()
            assertEquals("minecraft:coal", coalSmelt.fuelItemId)
            assertEquals(1, coalSmelt.fuelCount)

            val withPlanksOnly = PlannerWorldSnapshot(
                inventoryCounts = mapOf("minecraft:raw_iron" to 3, "minecraft:oak_planks" to 4),
                nearbyWorkstations = mapOf(WorkstationType.FURNACE to BlockPos(2, 64, 0)),
            )
            val plankSmelt = GoalPlanner.plan(GoalRequest.AcquireItem("minecraft:iron_ingot", 3), withPlanksOnly)
                .orderedLeafSteps.filterIsInstance<GoalNode.SmeltNode>().single()
            assertEquals("minecraft:oak_planks", plankSmelt.fuelItemId)
            assertEquals(2, plankSmelt.fuelCount)

            val withNoFuel = PlannerWorldSnapshot(
                inventoryCounts = mapOf("minecraft:raw_iron" to 3, "minecraft:wooden_pickaxe" to 1),
                nearbyWorkstations = mapOf(WorkstationType.FURNACE to BlockPos(2, 64, 0)),
            )
            val mineFuelPlan = GoalPlanner.plan(GoalRequest.AcquireItem("minecraft:iron_ingot", 3), withNoFuel)
            assertTrue(mineFuelPlan.feasible)
            assertTrue(mineFuelPlan.orderedLeafSteps.any { it is GoalNode.MineNode && it.targetItemId == "minecraft:coal" })
        }

        @Test
        fun `direct smelt resolves output first for stone smooth stone and raw iron`() {
            val base = PlannerWorldSnapshot(
                inventoryCounts = mapOf(
                    "minecraft:cobblestone" to 4,
                    "minecraft:stone" to 2,
                    "minecraft:raw_iron" to 3,
                    "minecraft:coal" to 4,
                ),
                nearbyWorkstations = mapOf(WorkstationType.FURNACE to BlockPos(1, 64, 0)),
            )

            val stoneSmelt = GoalPlanner.plan(GoalRequest.DirectSmeltGoal("stone", count = 4), base)
            assertTrue(stoneSmelt.feasible)
            val stoneNode = assertIs<GoalNode.SmeltNode>(stoneSmelt.orderedLeafSteps.single())
            assertEquals("minecraft:cobblestone", stoneNode.inputItemId)
            assertEquals("minecraft:stone", stoneNode.outputItemId)

            val smoothSmelt = GoalPlanner.plan(GoalRequest.DirectSmeltGoal("smooth_stone", count = 2), base)
            assertTrue(smoothSmelt.feasible)
            val smoothNode = assertIs<GoalNode.SmeltNode>(smoothSmelt.orderedLeafSteps.single())
            assertEquals("minecraft:stone", smoothNode.inputItemId)
            assertEquals("minecraft:smooth_stone", smoothNode.outputItemId)

            val ironSmelt = GoalPlanner.plan(GoalRequest.DirectSmeltGoal("raw_iron", count = 3), base)
            assertTrue(ironSmelt.feasible)
            val ironNode = assertIs<GoalNode.SmeltNode>(ironSmelt.orderedLeafSteps.single())
            assertEquals("minecraft:raw_iron", ironNode.inputItemId)
            assertEquals("minecraft:iron_ingot", ironNode.outputItemId)
        }

        @Test
        fun `direct smelt stays local only and blocks with startGoal guidance when input fuel or furnace missing`() {
            val noInput = PlannerWorldSnapshot(
                inventoryCounts = mapOf("minecraft:coal" to 4),
                nearbyWorkstations = mapOf(WorkstationType.FURNACE to BlockPos(1, 64, 0)),
            )
            val missingInput = GoalPlanner.plan(GoalRequest.DirectSmeltGoal("raw_iron", count = 3), noInput)
            assertFalse(missingInput.feasible)
            assertTrue(missingInput.orderedLeafSteps.none { it is GoalNode.MineNode })
            assertTrue(missingInput.blockers.any { it.contains("startGoal") })

            val exactEightCobble = PlannerWorldSnapshot(
                inventoryCounts = mapOf("minecraft:cobblestone" to 8, "minecraft:coal" to 1),
                nearbyWorkstations = mapOf(WorkstationType.CRAFTING_TABLE to BlockPos(1, 64, 0)),
            )
            val cobbleShortage = GoalPlanner.plan(GoalRequest.DirectSmeltGoal("stone", count = 4), exactEightCobble)
            assertFalse(cobbleShortage.feasible, "8 cobble used for furnace cannot also be smelted into 4 stone")
            assertTrue(cobbleShortage.blockers.any { it.contains("startGoal") })

            val twelveCobble = exactEightCobble.copy(
                inventoryCounts = mapOf("minecraft:cobblestone" to 12, "minecraft:coal" to 1),
            )
            val localCraftAndSmelt = GoalPlanner.plan(GoalRequest.DirectSmeltGoal("stone", count = 4), twelveCobble)
            assertTrue(localCraftAndSmelt.feasible)
            assertTrue(localCraftAndSmelt.orderedLeafSteps.any { it is GoalNode.CraftNode && it.outputItemId == "minecraft:furnace" })
            assertTrue(localCraftAndSmelt.orderedLeafSteps.any { it is GoalNode.SmeltNode && it.outputItemId == "minecraft:stone" })
        }

        @Test
        fun `direct chest withdraw refuses unknown chests and accepts double chest halves`() {
            val remembered = RememberedChest(
                key = ChestKey("minecraft:overworld", 10, 64, 5),
                secondaryPos = Triple(11, 64, 5),
                blockId = "minecraft:chest",
                itemCounts = mapOf("minecraft:diamond" to 4),
                lastSeenMs = 5_000L,
            )
            val snapshot = PlannerWorldSnapshot(rememberedChests = listOf(remembered))

            val unknown = GoalPlanner.plan(
                GoalRequest.DirectChestWithdrawGoal("minecraft:overworld", 99, 64, 99, "minecraft:diamond", 1),
                snapshot,
            )
            assertFalse(unknown.feasible)
            assertTrue(unknown.blockers.first().contains("not in remembered chest memory"))

            val fromSecondaryHalf = GoalPlanner.plan(
                GoalRequest.DirectChestWithdrawGoal("minecraft:overworld", 11, 64, 5, "minecraft:diamond", 2),
                snapshot,
            )
            assertTrue(fromSecondaryHalf.feasible)
            val withdrawNode = assertIs<GoalNode.WithdrawChestNode>(fromSecondaryHalf.orderedLeafSteps.single())
            assertEquals(remembered.key, withdrawNode.chestKey)
            assertEquals(2, withdrawNode.count)
        }
    }

    @Nested
    inner class HuntDimensionCycleAndCatalogTests {

        @Test
        fun `white wool prefers sheep with shears when empty handed and crafts from owned string`() {
            val emptyPlan = GoalPlanner.plan(
                GoalRequest.AcquireItem("minecraft:white_wool", 3),
                PlannerWorldSnapshot(),
            )
            assertTrue(emptyPlan.feasible)
            assertTrue(emptyPlan.requiresHunting)
            val hunt = assertIs<GoalNode.HuntNode>(emptyPlan.orderedLeafSteps.single())
            assertEquals(HuntMode.COLLECT_DROP, hunt.mode)
            assertEquals(listOf("minecraft:sheep"), hunt.candidateEntityTypes)
            assertTrue(hunt.preferShears)
            assertFalse(hunt.isHostile)

            val withString = GoalPlanner.plan(
                GoalRequest.AcquireItem("minecraft:white_wool", 1),
                PlannerWorldSnapshot(inventoryCounts = mapOf("minecraft:string" to 4)),
            )
            assertTrue(withString.feasible)
            assertFalse(withString.requiresHunting)
            assertIs<GoalNode.CraftNode>(withString.orderedLeafSteps.single())
        }

        @Test
        fun `direct hunt supports kill count and honors allowHostileHunting`() {
            val killPlan = GoalPlanner.plan(
                GoalRequest.DirectHuntGoal(entityTypeId = "minecraft:zombie", dropItemId = null, count = 5),
                PlannerWorldSnapshot(),
                PlannerConfig(allowHostileHunting = true),
            )
            assertTrue(killPlan.feasible)
            assertTrue(killPlan.requiresHunting)
            val node = assertIs<GoalNode.HuntNode>(killPlan.orderedLeafSteps.single())
            assertEquals(HuntMode.KILL_COUNT, node.mode)
            assertNull(node.targetItemId)
            assertEquals(5, node.targetCount)
            assertTrue(node.isHostile)

            val blockedHostile = GoalPlanner.plan(
                GoalRequest.AcquireItem("minecraft:ender_pearl", 1),
                PlannerWorldSnapshot(),
                PlannerConfig(allowHostileHunting = false),
            )
            assertFalse(blockedHostile.feasible)
            assertFalse(blockedHostile.requiresHunting)
            assertTrue(blockedHostile.blockers.first().contains("AllowHostileHunting"))
        }

        @Test
        fun `allowHunting false blocks passive sheep wool hunting even when hostile hunting is enabled`() {
            val noChestPlan = GoalPlanner.plan(
                GoalRequest.AcquireItem("minecraft:white_wool", 3),
                PlannerWorldSnapshot(),
                PlannerConfig(allowHunting = false, allowHostileHunting = true),
            )
            assertFalse(noChestPlan.feasible)
            assertFalse(noChestPlan.requiresHunting)
            assertTrue(noChestPlan.orderedLeafSteps.none { it is GoalNode.HuntNode })
            assertTrue(noChestPlan.blockers.any { it.contains("COMBAT_ENTITY") })

            val directPassive = GoalPlanner.plan(
                GoalRequest.DirectHuntGoal(entityTypeId = "minecraft:sheep", dropItemId = null, count = 2),
                PlannerWorldSnapshot(),
                PlannerConfig(allowHunting = false, allowHostileHunting = true),
            )
            assertFalse(directPassive.feasible)
            assertFalse(directPassive.requiresHunting)
            assertTrue(directPassive.blockers.any { it.contains("COMBAT_ENTITY") })

            val defaults = PlannerConfig()
            assertEquals(48, defaults.maxChestRadius)
            assertEquals(32, defaults.huntSearchRadius)
            assertTrue(defaults.allowHunting)
        }

        @Test
        fun `blaze rod is blocked in overworld and feasible in nether`() {
            val overworld = GoalPlanner.plan(
                GoalRequest.AcquireItem("minecraft:blaze_rod", 2),
                PlannerWorldSnapshot(dimensionId = "minecraft:overworld"),
            )
            assertFalse(overworld.feasible)
            assertTrue(overworld.blockers.first().contains("minecraft:the_nether"))

            val nether = GoalPlanner.plan(
                GoalRequest.AcquireItem("minecraft:blaze_rod", 2),
                PlannerWorldSnapshot(dimensionId = "minecraft:the_nether"),
            )
            assertTrue(nether.feasible)
            assertTrue(nether.requiresHunting)
            val hunt = assertIs<GoalNode.HuntNode>(nether.orderedLeafSteps.single())
            assertEquals(listOf("minecraft:blaze"), hunt.candidateEntityTypes)
        }

        @Test
        fun `cycle guard prevents iron block and dynamic recipe infinite recursion`() {
            val packBlock = GoalPlanner.plan(
                GoalRequest.AcquireItem("minecraft:iron_block", 1),
                PlannerWorldSnapshot(),
            )
            assertTrue(packBlock.feasible)
            val smelted = packBlock.orderedLeafSteps
                .filterIsInstance<GoalNode.SmeltNode>()
                .filter { it.outputItemId == "minecraft:iron_ingot" }
                .sumOf { it.outputCount }
            assertEquals(9, smelted)

            val unpackOwned = GoalPlanner.plan(
                GoalRequest.AcquireItem("minecraft:iron_ingot", 9),
                PlannerWorldSnapshot(inventoryCounts = mapOf("minecraft:iron_block" to 1)),
            )
            assertTrue(unpackOwned.feasible)
            assertIs<GoalNode.CraftNode>(unpackOwned.orderedLeafSteps.single())

            val cycleA = CatalogCraftRecipe(
                outputItemId = "test:alpha",
                outputPerCraft = 1,
                width = 1,
                height = 1,
                cells = listOf(CatalogIngredientSpec("test:beta", setOf("test:beta"))),
            )
            val cycleB = CatalogCraftRecipe(
                outputItemId = "test:beta",
                outputPerCraft = 1,
                width = 1,
                height = 1,
                cells = listOf(CatalogIngredientSpec("test:alpha", setOf("test:alpha"))),
            )
            val cyclic = GoalPlanner.plan(
                GoalRequest.AcquireItem("test:alpha", 1),
                PlannerWorldSnapshot(unlockedDynamicRecipes = listOf(cycleA, cycleB)),
            )
            assertFalse(cyclic.feasible)
            assertTrue(cyclic.blockers.first().contains("cycle", ignoreCase = true))
        }

        @Test
        fun `max plan depth blocks overly deep plans cleanly`() {
            val result = GoalPlanner.plan(
                GoalRequest.AcquireItem("minecraft:diamond_pickaxe", 1),
                PlannerWorldSnapshot(),
                PlannerConfig(maxPlanDepth = 2),
            )
            assertFalse(result.feasible)
            assertTrue(result.blockers.first().contains("depth", ignoreCase = true))
        }

        @Test
        fun `knowledge catalog exposes all expanded recipes fuels kits and aliases`() {
            val expectedRecipes = listOf(
                "red_bed", "blue_bed", "black_bed", "golden_boots", "golden_chestplate",
                "blast_furnace", "smoker", "anvil", "enchanting_table", "bookshelf", "book",
                "paper", "lantern", "hopper", "piston", "observer", "redstone_torch",
                "repeater", "comparator", "tnt", "rail", "minecart", "compass", "clock",
                "glass_pane", "iron_bars", "golden_apple", "hay_block", "bow", "arrow",
                "fishing_rod", "coal_block", "iron_block", "gold_block", "diamond_block",
            )
            for (name in expectedRecipes) {
                assertNotNull(GoalKnowledgeCatalog.findCraftRecipe(name), "Missing craft recipe for $name")
            }
            assertEquals(8.0, GoalKnowledgeCatalog.fuelItemsPerUnit("coal"))
            assertEquals(8.0, GoalKnowledgeCatalog.fuelItemsPerUnit("charcoal"))
            assertEquals(12.0, GoalKnowledgeCatalog.fuelItemsPerUnit("blaze_rod"))
            assertEquals(80.0, GoalKnowledgeCatalog.fuelItemsPerUnit("coal_block"))
            assertEquals(1.5, GoalKnowledgeCatalog.fuelItemsPerUnit("oak_planks"))
            assertEquals(0.5, GoalKnowledgeCatalog.fuelItemsPerUnit("stick"))
            assertEquals(
                listOf("starter_tools", "iron_kit", "diamond_kit", "nether_kit"),
                GoalKnowledgeCatalog.presetKitIds(),
            )
            assertEquals("minecraft:iron_pickaxe", GoalKnowledgeCatalog.canonicalizeItemId("iron_pick"))
        }
    }
}
