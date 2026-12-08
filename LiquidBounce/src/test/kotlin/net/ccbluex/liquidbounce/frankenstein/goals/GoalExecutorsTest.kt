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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.frankenstein.goals.exec.CraftingGridDriver
import net.ccbluex.liquidbounce.frankenstein.goals.exec.GoalExecContext
import net.ccbluex.liquidbounce.frankenstein.goals.exec.GoalExecutorRegistry
import net.ccbluex.liquidbounce.frankenstein.goals.exec.GoalMobHuntExecutor
import net.ccbluex.liquidbounce.frankenstein.goals.exec.LeafTickOutcome
import net.ccbluex.liquidbounce.frankenstein.goals.exec.WorkstationHelper
import net.ccbluex.liquidbounce.frankenstein.goals.exec.computeRequiredFuelCount
import net.ccbluex.liquidbounce.frankenstein.goals.exec.isValidHuntTarget
import net.ccbluex.liquidbounce.frankenstein.goals.exec.selectBestWeaponSlot
import net.ccbluex.liquidbounce.frankenstein.goals.exec.shouldAttackNow
import net.ccbluex.liquidbounce.frankenstein.goals.exec.shouldConfirmMissingEntityKill
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerConfig
import net.ccbluex.liquidbounce.integration.interop.mcp.McpSurvivalActions
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Nested
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GoalExecutorsTest {

    @Nested
    inner class MobHuntPureGateTests {

        @Test
        fun `isValidHuntTarget accepts matching adult unnamed untamed non-hazard mobs`() {
            assertTrue(
                isValidHuntTarget(
                    isPlayer = false,
                    isBaby = false,
                    hasCustomName = false,
                    isTame = false,
                    inHazard = false,
                    entityTypeId = "minecraft:sheep",
                    candidateTypes = listOf("minecraft:sheep"),
                ),
            )
            assertTrue(
                isValidHuntTarget(
                    isPlayer = false,
                    isBaby = false,
                    hasCustomName = false,
                    isTame = false,
                    inHazard = false,
                    entityTypeId = "spider",
                    candidateTypes = listOf("minecraft:spider", "minecraft:cave_spider"),
                ),
            )
        }

        @Test
        fun `isValidHuntTarget rejects players babies custom-named tamed pets and hazard mobs`() {
            val candidates = listOf("minecraft:sheep", "minecraft:wolf", "minecraft:cow")
            assertFalse(
                isValidHuntTarget(
                    isPlayer = true,
                    isBaby = false,
                    hasCustomName = false,
                    isTame = false,
                    inHazard = false,
                    entityTypeId = "minecraft:sheep",
                    candidateTypes = candidates,
                ),
            )
            assertFalse(
                isValidHuntTarget(
                    isPlayer = false,
                    isBaby = true,
                    hasCustomName = false,
                    isTame = false,
                    inHazard = false,
                    entityTypeId = "minecraft:sheep",
                    candidateTypes = candidates,
                ),
            )
            assertFalse(
                isValidHuntTarget(
                    isPlayer = false,
                    isBaby = false,
                    hasCustomName = true,
                    isTame = false,
                    inHazard = false,
                    entityTypeId = "minecraft:sheep",
                    candidateTypes = candidates,
                ),
            )
            assertFalse(
                isValidHuntTarget(
                    isPlayer = false,
                    isBaby = false,
                    hasCustomName = false,
                    isTame = true,
                    inHazard = false,
                    entityTypeId = "minecraft:wolf",
                    candidateTypes = candidates,
                ),
            )
            assertFalse(
                isValidHuntTarget(
                    isPlayer = false,
                    isBaby = false,
                    hasCustomName = false,
                    isTame = false,
                    inHazard = true,
                    entityTypeId = "minecraft:cow",
                    candidateTypes = candidates,
                ),
            )
        }

        @Test
        fun `isValidHuntTarget rejects non-candidate and blank entity types`() {
            assertFalse(
                isValidHuntTarget(
                    isPlayer = false,
                    isBaby = false,
                    hasCustomName = false,
                    isTame = false,
                    inHazard = false,
                    entityTypeId = "minecraft:villager",
                    candidateTypes = listOf("minecraft:sheep", "minecraft:cow"),
                ),
            )
            assertFalse(
                isValidHuntTarget(
                    isPlayer = false,
                    isBaby = false,
                    hasCustomName = false,
                    isTame = false,
                    inHazard = false,
                    entityTypeId = "   ",
                    candidateTypes = listOf("minecraft:sheep"),
                ),
            )
        }

        @Test
        fun `shouldAttackNow enforces cooldown aim reach spacing and finite bounds`() {
            assertTrue(
                shouldAttackNow(
                    attackStrength = 0.92f,
                    aimErrorDeg = 18.0f,
                    distanceSq = 2.95 * 2.95,
                    ticksSinceLastAttack = 4L,
                ),
            )
            assertFalse(
                shouldAttackNow(
                    attackStrength = 0.91f,
                    aimErrorDeg = 5.0f,
                    distanceSq = 4.0,
                    ticksSinceLastAttack = 10L,
                ),
            )
            assertFalse(
                shouldAttackNow(
                    attackStrength = 1.0f,
                    aimErrorDeg = 18.1f,
                    distanceSq = 4.0,
                    ticksSinceLastAttack = 10L,
                ),
            )
            assertFalse(
                shouldAttackNow(
                    attackStrength = 1.0f,
                    aimErrorDeg = 4.0f,
                    distanceSq = 2.96 * 2.96,
                    ticksSinceLastAttack = 10L,
                ),
            )
            assertFalse(
                shouldAttackNow(
                    attackStrength = 1.0f,
                    aimErrorDeg = 4.0f,
                    distanceSq = 4.0,
                    ticksSinceLastAttack = 3L,
                ),
            )
            assertFalse(
                shouldAttackNow(
                    attackStrength = Float.NaN,
                    aimErrorDeg = 0.0f,
                    distanceSq = 4.0,
                    ticksSinceLastAttack = 10L,
                ),
            )
        }

        @Test
        fun `selectBestWeaponSlot prefers shears on unsheared sheep and sword over axe otherwise`() {
            val withShears = listOf(
                "minecraft:diamond_sword",
                "minecraft:iron_axe",
                "minecraft:shears",
                "minecraft:iron_pickaxe",
            )
            assertEquals(
                2,
                selectBestWeaponSlot(withShears, preferShears = true, isUnshearedSheep = true),
            )
            assertEquals(
                0,
                selectBestWeaponSlot(withShears, preferShears = true, isUnshearedSheep = false),
            )
            assertEquals(
                0,
                selectBestWeaponSlot(withShears, preferShears = false, isUnshearedSheep = true),
            )

            val swordVsAxe = listOf("minecraft:diamond_axe", "minecraft:stone_sword", "minecraft:iron_axe")
            assertEquals(
                1,
                selectBestWeaponSlot(swordVsAxe, preferShears = false, isUnshearedSheep = false),
            )

            val axesOnly = listOf("minecraft:wooden_axe", "minecraft:diamond_axe", "minecraft:stone_axe")
            assertEquals(
                1,
                selectBestWeaponSlot(axesOnly, preferShears = false, isUnshearedSheep = false),
            )

            val nonWeapons = listOf("minecraft:iron_pickaxe", "minecraft:oak_planks", null)
            assertNull(selectBestWeaponSlot(nonWeapons, preferShears = true, isUnshearedSheep = true))
        }
    }

    @Nested
    inner class SmeltFuelTests {

        @Test
        fun `computeRequiredFuelCount computes exact ceilings for coal planks sticks and invalid rates`() {
            assertEquals(0, computeRequiredFuelCount(smeltCount = 0, fuelItemsPerUnit = 8.0))
            assertEquals(0, computeRequiredFuelCount(smeltCount = -3, fuelItemsPerUnit = 8.0))
            assertEquals(1, computeRequiredFuelCount(smeltCount = 1, fuelItemsPerUnit = 8.0))
            assertEquals(1, computeRequiredFuelCount(smeltCount = 8, fuelItemsPerUnit = 8.0))
            assertEquals(2, computeRequiredFuelCount(smeltCount = 9, fuelItemsPerUnit = 8.0))
            assertEquals(2, computeRequiredFuelCount(smeltCount = 3, fuelItemsPerUnit = 1.5))
            assertEquals(3, computeRequiredFuelCount(smeltCount = 4, fuelItemsPerUnit = 1.5))
            assertEquals(2, computeRequiredFuelCount(smeltCount = 1, fuelItemsPerUnit = 0.5))
            assertEquals(6, computeRequiredFuelCount(smeltCount = 3, fuelItemsPerUnit = 0.5))
            assertEquals(Int.MAX_VALUE, computeRequiredFuelCount(smeltCount = 4, fuelItemsPerUnit = 0.0))
            assertEquals(Int.MAX_VALUE, computeRequiredFuelCount(smeltCount = 4, fuelItemsPerUnit = -1.5))
            assertEquals(Int.MAX_VALUE, computeRequiredFuelCount(smeltCount = 4, fuelItemsPerUnit = Double.NaN))
        }
    }

    @Nested
    inner class CraftingGridParityAndRegistryTests {

        @Test
        fun `CraftingGridDriver resolvePlan matches McpSurvivalActions across 2x2 3x3 and shortfalls`() {
            val cases = listOf(
                Triple("oak_planks", 4, false) to mapOf("minecraft:oak_log" to 2),
                Triple("minecraft:torch", 8, false) to mapOf("minecraft:charcoal" to 2, "minecraft:stick" to 2),
                Triple("wooden_pickaxe", 1, false) to mapOf("minecraft:oak_planks" to 3, "minecraft:stick" to 2),
                Triple("wooden_pickaxe", 1, true) to mapOf("minecraft:oak_planks" to 3, "minecraft:stick" to 2),
                Triple("furnace", 1, true) to mapOf("minecraft:cobblestone" to 3),
                Triple("unknown_mod:custom_gear", 1, true) to emptyMap(),
            )
            for ((spec, inventory) in cases) {
                val (itemId, count, hasTable) = spec
                val driverPlan = CraftingGridDriver.resolvePlan(itemId, count, hasTable, inventory)
                val mcpPlan = McpSurvivalActions.resolveCraftingPlan(itemId, count, hasTable, inventory)

                assertEquals(mcpPlan.canCraft, driverPlan.canCraft, "canCraft mismatch for $itemId")
                assertEquals(mcpPlan.outputItemId, driverPlan.outputItemId, "outputItemId mismatch for $itemId")
                assertEquals(mcpPlan.batches, driverPlan.batches, "batches mismatch for $itemId")
                assertEquals(mcpPlan.outputCount, driverPlan.outputCount, "outputCount mismatch for $itemId")
                assertEquals(
                    mcpPlan.requiresCraftingTable,
                    driverPlan.requiresCraftingTable,
                    "requiresCraftingTable mismatch for $itemId",
                )
                assertEquals(mcpPlan.missing, driverPlan.missing, "missing mismatch for $itemId")
                assertEquals(mcpPlan.error, driverPlan.error, "error mismatch for $itemId")
            }
        }

        @Test
        fun `CraftingGridDriver resolvePlan normalizes aliases and validates bad arguments`() {
            val aliasPlan = CraftingGridDriver.resolvePlan(
                itemId = "iron_pick",
                count = 1,
                hasCraftingTable = true,
                inventoryCounts = mapOf("iron_ingot" to 3, "stick" to 2),
            )
            assertTrue(aliasPlan.canCraft)
            assertEquals("minecraft:iron_pickaxe", aliasPlan.outputItemId)
            assertEquals(1, aliasPlan.batches)
            assertNotNull(aliasPlan.recipe)

            assertThrows(IllegalArgumentException::class.java) {
                CraftingGridDriver.resolvePlan("oak_planks", 0, false, emptyMap())
            }
            assertThrows(IllegalArgumentException::class.java) {
                CraftingGridDriver.resolvePlan("   ", 1, false, emptyMap())
            }
        }

        @Test
        fun `GoalExecutorRegistry returns Blocked for BlockedNode and CompositeNode with default context`() {
            val config = PlannerConfig(stepStallTimeoutSec = 30)
            val dummyOwner = object : EventListener {
                override val running: Boolean = false
            }
            val ctx = GoalExecContext(config = config, rotationOwner = dummyOwner)
            assertEquals(600, ctx.stallTimeoutTicks)

            val registry = GoalExecutorRegistry()
            val blocked = registry.tickLeaf(
                ctx,
                GoalNode.BlockedNode("b1", "Blaze Rod", "Requires minecraft:the_nether"),
            )
            val blockedOutcome = assertIs<LeafTickOutcome.Blocked>(blocked)
            assertEquals("Requires minecraft:the_nether", blockedOutcome.reason)

            val composite = registry.tickLeaf(
                ctx,
                GoalNode.CompositeNode("c1", "Kit", emptyList()),
            )
            assertIs<LeafTickOutcome.Blocked>(composite)
        }

        @Test
        fun `computeUniformPassBatches caps mixed-variant recipes cleanly without throwing`() {
            val torch = requireNotNull(GoalKnowledgeCatalog.findCraftRecipe("minecraft:torch"))
            assertEquals(
                1,
                CraftingGridDriver.computeUniformPassBatches(
                    recipe = torch,
                    remainingBatches = 2,
                    inventoryCounts = mapOf("minecraft:coal" to 1, "minecraft:charcoal" to 1, "minecraft:stick" to 2),
                ),
            )
            assertEquals(
                0,
                CraftingGridDriver.computeUniformPassBatches(
                    recipe = torch,
                    remainingBatches = 2,
                    inventoryCounts = mapOf("minecraft:coal" to 2),
                ),
            )

            val table = requireNotNull(GoalKnowledgeCatalog.findCraftRecipe("minecraft:crafting_table"))
            assertEquals(
                1,
                CraftingGridDriver.computeUniformPassBatches(
                    recipe = table,
                    remainingBatches = 1,
                    inventoryCounts = mapOf("minecraft:oak_planks" to 3, "minecraft:spruce_planks" to 1),
                ),
            )
            assertEquals(
                1,
                CraftingGridDriver.computeUniformPassBatches(
                    recipe = table,
                    remainingBatches = 2,
                    inventoryCounts = mapOf("minecraft:oak_planks" to 5, "minecraft:spruce_planks" to 3),
                ),
            )

            val stick = requireNotNull(GoalKnowledgeCatalog.findCraftRecipe("minecraft:stick"))
            assertEquals(
                2,
                CraftingGridDriver.computeUniformPassBatches(
                    recipe = stick,
                    remainingBatches = 3,
                    inventoryCounts = mapOf("minecraft:oak_planks" to 4, "minecraft:spruce_planks" to 2),
                ),
            )
        }

        @Test
        fun `confirmedKillsByNodeId survives pauseForSurvival clears on abort and headless abortActive is safe`() {
            val dummyOwner = object : EventListener {
                override val running: Boolean = false
            }
            val ctx = GoalExecContext(config = PlannerConfig(), rotationOwner = dummyOwner)
            ctx.confirmedKillsByNodeId["hunt_1"] = 2

            val huntExecutor = GoalMobHuntExecutor()
            huntExecutor.pauseForSurvival(ctx)
            assertEquals(2, ctx.confirmedKillsByNodeId["hunt_1"])

            val registry = GoalExecutorRegistry()
            registry.pauseActiveForSurvival(ctx)
            assertEquals(2, ctx.confirmedKillsByNodeId["hunt_1"])

            // Headless safety: abortActive and tickReclaimStation must never NPE when Minecraft is unstarted.
            val reclaimOutcome = WorkstationHelper.tickReclaimStation(ctx, BlockPos.ZERO)
            assertIs<LeafTickOutcome.Blocked>(reclaimOutcome)
            registry.abortActive(ctx)
            assertTrue(ctx.confirmedKillsByNodeId.isEmpty())

            ctx.confirmedKillsByNodeId["hunt_2"] = 1
            huntExecutor.abort(ctx)
            assertTrue(ctx.confirmedKillsByNodeId.isEmpty())
        }

        @Test
        fun `shouldConfirmMissingEntityKill rejects distant or stale despawns and confirms close recent hits`() {
            assertTrue(shouldConfirmMissingEntityKill(lastDistSq = 9.0, wasDeadOrDying = false, ticksSinceLastHit = 15L))
            assertTrue(shouldConfirmMissingEntityKill(lastDistSq = 144.0, wasDeadOrDying = false, ticksSinceLastHit = 40L))
            assertTrue(shouldConfirmMissingEntityKill(lastDistSq = 100.0, wasDeadOrDying = true, ticksSinceLastHit = 120L))
            assertFalse(shouldConfirmMissingEntityKill(lastDistSq = 145.0, wasDeadOrDying = true, ticksSinceLastHit = 1L))
            assertFalse(shouldConfirmMissingEntityKill(lastDistSq = 25.0, wasDeadOrDying = false, ticksSinceLastHit = 41L))
            assertFalse(shouldConfirmMissingEntityKill(lastDistSq = Double.NaN, wasDeadOrDying = true, ticksSinceLastHit = 1L))
        }
    }
}
