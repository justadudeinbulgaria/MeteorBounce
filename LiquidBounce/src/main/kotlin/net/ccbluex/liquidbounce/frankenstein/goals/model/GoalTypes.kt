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

package net.ccbluex.liquidbounce.frankenstein.goals.model

import net.minecraft.core.BlockPos

enum class ToolTier(
    val rank: Int,
    val pickaxeItemId: String?,
) {
    NONE(0, null),
    WOOD(1, "minecraft:wooden_pickaxe"),
    STONE(2, "minecraft:stone_pickaxe"),
    IRON(3, "minecraft:iron_pickaxe"),
    DIAMOND(4, "minecraft:diamond_pickaxe"),
    NETHERITE(5, "minecraft:netherite_pickaxe"),
}

enum class WorkstationType(
    val blockId: String,
    val itemId: String,
    val displayName: String,
) {
    CRAFTING_TABLE("minecraft:crafting_table", "minecraft:crafting_table", "Crafting Table"),
    FURNACE("minecraft:furnace", "minecraft:furnace", "Furnace"),
}

enum class HuntMode {
    COLLECT_DROP,
    KILL_COUNT,
}

enum class GoalNodeStatus {
    PENDING,
    ACTIVE,
    DONE,
    BLOCKED,
}

enum class GoalSource {
    USER,
    MCP,
}

enum class GoalSessionState {
    IDLE,
    RUNNING,
    PAUSED_USER,
    PAUSED_SURVIVAL,
    RECLAIMING,
    COMPLETED,
    FAILED,
    CANCELLED,
}

data class ItemRequirement(
    val itemId: String,
    val count: Int,
)

data class ChestKey(
    val dimensionId: String,
    val x: Int,
    val y: Int,
    val z: Int,
)

data class RememberedChest(
    val key: ChestKey,
    val secondaryPos: Triple<Int, Int, Int>? = null,
    val blockId: String,
    val itemCounts: Map<String, Int>,
    val lastSeenMs: Long,
    val explicitlyAllowed: Boolean = true,
)

sealed interface GoalRequest {
    val label: String

    data class AcquireItem(
        val itemId: String,
        val count: Int = 1,
    ) : GoalRequest {
        override val label: String
            get() = "$count x ${shortGoalItemName(itemId)}"
    }

    data class CompoundGoal(
        val name: String,
        val targets: List<ItemRequirement>,
    ) : GoalRequest {
        override val label: String
            get() = name.ifBlank { "Compound Goal (${targets.size} items)" }
    }

    data class PresetKitGoal(
        val kitId: String,
    ) : GoalRequest {
        override val label: String
            get() = "Kit: $kitId"
    }

    data class BlueprintPrepGoal(
        val name: String,
        val targets: List<ItemRequirement>,
    ) : GoalRequest {
        override val label: String
            get() = "Blueprint Prep: ${name.ifBlank { "${targets.size} items" }}"
    }

    data class DirectSmeltGoal(
        val itemId: String,
        val inputOverride: String? = null,
        val outputOverride: String? = null,
        val count: Int = 1,
        val preferredFuelId: String? = null,
    ) : GoalRequest {
        override val label: String
            get() = "Smelt $count x ${shortGoalItemName(outputOverride ?: itemId)}"
    }

    data class DirectHuntGoal(
        val entityTypeId: String? = null,
        val dropItemId: String? = null,
        val count: Int = 1,
        val maxRadius: Int = 48,
    ) : GoalRequest {
        override val label: String
            get() = when {
                dropItemId != null -> "Hunt $count x ${shortGoalItemName(dropItemId)}"
                entityTypeId != null -> "Hunt $count x ${shortGoalItemName(entityTypeId)}"
                else -> "Hunt Mob"
            }
    }

    data class DirectChestWithdrawGoal(
        val dimensionId: String,
        val x: Int,
        val y: Int,
        val z: Int,
        val itemId: String,
        val count: Int = 1,
    ) : GoalRequest {
        override val label: String
            get() = "Withdraw $count x ${shortGoalItemName(itemId)} ($x, $y, $z)"
    }
}

sealed interface GoalNode {
    val id: String
    val label: String
    val status: GoalNodeStatus

    data class CompositeNode(
        override val id: String,
        override val label: String,
        val children: List<GoalNode>,
        override val status: GoalNodeStatus = GoalNodeStatus.PENDING,
    ) : GoalNode

    @Suppress("LongParameterList")
    data class WithdrawChestNode(
        override val id: String,
        val chestPos: BlockPos,
        val dimensionId: String,
        val itemId: String,
        val count: Int,
        override val status: GoalNodeStatus = GoalNodeStatus.PENDING,
        val chestKey: ChestKey = ChestKey(dimensionId, chestPos.x, chestPos.y, chestPos.z),
        override val label: String =
            "Withdraw $count x ${shortGoalItemName(itemId)} at (${chestPos.x}, ${chestPos.y}, ${chestPos.z})",
    ) : GoalNode

    @Suppress("LongParameterList")
    data class CraftNode(
        override val id: String,
        val outputItemId: String,
        val outputCount: Int,
        val recipeId: String,
        val requiresCraftingTable: Boolean,
        val inputs: List<ItemRequirement>,
        override val status: GoalNodeStatus = GoalNodeStatus.PENDING,
        override val label: String = "Craft $outputCount x ${shortGoalItemName(outputItemId)}",
    ) : GoalNode

    @Suppress("LongParameterList")
    data class SmeltNode(
        override val id: String,
        val inputItemId: String,
        val outputItemId: String,
        val outputCount: Int,
        val fuelItemId: String,
        val fuelCount: Int,
        override val status: GoalNodeStatus = GoalNodeStatus.PENDING,
        override val label: String =
            "Smelt $outputCount x ${shortGoalItemName(outputItemId)} from ${shortGoalItemName(inputItemId)}",
    ) : GoalNode

    data class MineNode(
        override val id: String,
        val targetItemId: String,
        val targetCount: Int,
        val candidateBlocks: List<String>,
        val requiredPickaxeTier: ToolTier,
        override val status: GoalNodeStatus = GoalNodeStatus.PENDING,
        override val label: String = "Mine $targetCount x ${shortGoalItemName(targetItemId)}",
    ) : GoalNode

    @Suppress("LongParameterList")
    data class HuntNode(
        override val id: String,
        val mode: HuntMode,
        val targetItemId: String?,
        val targetCount: Int,
        val candidateEntityTypes: List<String>,
        val preferShears: Boolean,
        val isHostile: Boolean,
        val maxRadius: Int = 48,
        override val status: GoalNodeStatus = GoalNodeStatus.PENDING,
        override val label: String = if (mode == HuntMode.COLLECT_DROP && targetItemId != null) {
            "Hunt $targetCount x ${shortGoalItemName(targetItemId)}"
        } else {
            "Hunt $targetCount x ${candidateEntityTypes.firstOrNull()?.let(::shortGoalItemName) ?: "mob"}"
        },
    ) : GoalNode

    data class EnsureWorkstationNode(
        override val id: String,
        val stationType: WorkstationType,
        val searchRadius: Int = 8,
        override val status: GoalNodeStatus = GoalNodeStatus.PENDING,
        override val label: String = "Ensure ${stationType.displayName}",
    ) : GoalNode

    data class BlockedNode(
        override val id: String,
        override val label: String,
        val reason: String,
        override val status: GoalNodeStatus = GoalNodeStatus.BLOCKED,
    ) : GoalNode
}

@Suppress("LongParameterList")
data class PlannerConfig(
    val useRememberedChests: Boolean = true,
    val allowHostileHunting: Boolean = true,
    val preferShearsForWool: Boolean = true,
    val reclaimWorkstations: Boolean = true,
    val minHuntHealth: Float = 12.0f,
    val maxChestRadius: Int = 48,
    val huntSearchRadius: Int = 32,
    val maxPlanDepth: Int = 12,
    val stepStallTimeoutSec: Int = 45,
    val allowHunting: Boolean = true,
)

@Suppress("LongParameterList")
data class PlannerWorldSnapshot(
    val dimensionId: String = "minecraft:overworld",
    val playerPos: BlockPos = BlockPos.ZERO,
    val inventoryCounts: Map<String, Int> = emptyMap(),
    val equippedArmorPoints: Int = 0,
    val effectiveHealth: Float = 20.0f,
    val bestPickaxeTier: ToolTier = GoalKnowledgeCatalog.bestPickaxeTier(inventoryCounts),
    val bestWeaponTier: ToolTier = GoalKnowledgeCatalog.bestWeaponTier(inventoryCounts),
    val hasShears: Boolean = (inventoryCounts["minecraft:shears"] ?: 0) > 0,
    val nearbyWorkstations: Map<WorkstationType, BlockPos> = emptyMap(),
    val rememberedChests: List<RememberedChest> = emptyList(),
    val unlockedDynamicRecipes: List<CatalogCraftRecipe> = emptyList(),
    val blacklistedChestKeys: Set<ChestKey> = emptySet(),
    val blacklistedItems: Set<String> = emptySet(),
)

@Suppress("LongParameterList")
data class GoalPlanResult(
    val request: GoalRequest,
    val feasible: Boolean,
    val alreadySatisfied: Boolean,
    val root: GoalNode,
    val orderedLeafSteps: List<GoalNode>,
    val activeLeaf: GoalNode?,
    val blockers: List<String>,
    val summaryText: String,
    val requiresHunting: Boolean,
)

@Suppress("LongParameterList")
data class GoalStatusSnapshot(
    val sessionId: Long? = null,
    val source: GoalSource? = null,
    val state: GoalSessionState = GoalSessionState.IDLE,
    val goalLabel: String = "",
    val request: GoalRequest? = null,
    val plan: GoalPlanResult? = null,
    val activeStepLabel: String? = null,
    val activeStepDetail: String? = null,
    val completedSteps: Int = 0,
    val totalSteps: Int = 0,
    val survivalPauseCount: Int = 0,
    val replanCount: Int = 0,
    val temporaryWorkstations: Map<WorkstationType, BlockPos> = emptyMap(),
    val lastError: String? = null,
    val startedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
)

data class CatalogIngredientSpec(
    val label: String,
    val acceptedIds: Set<String>,
) {
    fun matches(itemId: String): Boolean = itemId in acceptedIds
}

data class CatalogCraftRecipe(
    val outputItemId: String,
    val outputPerCraft: Int,
    val width: Int,
    val height: Int,
    val cells: List<CatalogIngredientSpec?>,
) {
    val requires3x3: Boolean
        get() = width > 2 || height > 2
}

data class CatalogSmeltRecipe(
    val inputItemId: String,
    val outputItemId: String,
    val acceptedInputs: Set<String> = setOf(inputItemId),
)

data class CatalogMineSource(
    val dropItemId: String,
    val candidateBlocks: List<String>,
    val minPickaxeTier: ToolTier,
    val yieldPerBlock: Double,
    val dimensions: Set<String>,
)

data class CatalogMobDropSource(
    val dropItemId: String,
    val candidateEntities: List<String>,
    val isHostile: Boolean,
    val preferShears: Boolean,
    val avgDropPerKill: Double,
    val minWeaponTier: ToolTier,
    val dimensions: Set<String>,
)

internal fun shortGoalItemName(itemId: String): String = itemId.substringAfter(':')
