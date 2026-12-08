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

package net.ccbluex.liquidbounce.frankenstein.goals.exec

import net.ccbluex.liquidbounce.frankenstein.goals.model.CatalogCraftRecipe
import net.ccbluex.liquidbounce.frankenstein.goals.model.CatalogIngredientSpec
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.minecraft.client.gui.screens.recipebook.SearchRecipeBookCategory
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.player.StackedItemContents
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.CraftingMenu
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.crafting.display.RecipeDisplayId
import net.minecraft.world.item.crafting.display.SlotDisplayContext
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Shared 2x2 / 3x3 crafting planner and container grid click driver used by both
 * [GoalCraftExecutor] and `McpSurvivalActions.craftItem`.
 */
object CraftingGridDriver {

    private const val MAIN_INV_SIZE = 36

    @Suppress("LongParameterList")
    data class GridCraftPlan(
        val canCraft: Boolean,
        val outputItemId: String,
        val batches: Int,
        val requiresCraftingTable: Boolean,
        val recipe: CatalogCraftRecipe? = null,
        val outputCount: Int = if (canCraft && recipe != null) batches * recipe.outputPerCraft else 0,
        val missing: List<Map<String, Any?>> = emptyList(),
        val error: String? = null,
    )

    internal sealed interface RecipeBookPlaceOutcome {
        data class Placed(val perCraft: Int) : RecipeBookPlaceOutcome
        data class Failed(
            val error: String,
            val missing: List<Map<String, Any?>> = emptyList(),
        ) : RecipeBookPlaceOutcome
    }

    fun countPlayerInventory(player: LocalPlayer): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (slot in 0 until MAIN_INV_SIZE) {
            val stack = player.inventory.getItem(slot)
            if (stack.isEmpty) continue
            val id = GridClickSupport.itemIdOf(stack)
            counts[id] = (counts[id] ?: 0) + stack.count
        }
        return counts
    }

    fun resolvePlan(
        itemId: String,
        count: Int,
        hasCraftingTable: Boolean,
        inventoryCounts: Map<String, Int>,
    ): GridCraftPlan {
        require(count > 0) { "Craft count must be positive (got $count)" }
        val canonicalTarget = GoalKnowledgeCatalog.canonicalizeItemId(itemId)
        require(canonicalTarget.isNotEmpty()) { "Item ID cannot be blank" }

        val recipe = GoalKnowledgeCatalog.findCraftRecipe(canonicalTarget)
            ?: return GridCraftPlan(
                canCraft = false,
                outputItemId = canonicalTarget,
                batches = 0,
                outputCount = 0,
                requiresCraftingTable = false,
                error = "No built-in recipe for '$canonicalTarget'",
            )

        val batches = ceil(count.toDouble() / recipe.outputPerCraft.toDouble()).toInt().coerceAtLeast(1)
        val normalizedCounts = GridClickSupport.canonicalizeCounts(inventoryCounts)
        val missing = GridClickSupport.computeMissingIngredients(recipe, batches, normalizedCounts)
        val needsTable = recipe.requires3x3 && !hasCraftingTable
        return buildGridPlan(recipe = recipe, batches = batches, needsTable = needsTable, missing = missing)
    }

    /**
     * Computes the maximum number of batches (at most [remainingBatches] and capped to one output
     * stack) that can be placed into the crafting grid in a single pass with each grid cell holding
     * one uniform item variant. Returns `0` if even 1 batch cannot be formed from [inventoryCounts].
     */
    fun computeUniformPassBatches(
        recipe: CatalogCraftRecipe,
        remainingBatches: Int,
        inventoryCounts: Map<String, Int>,
    ): Int {
        if (remainingBatches <= 0) return 0
        val maxStackBatches = max(1, min(64, 64 / recipe.outputPerCraft.coerceAtLeast(1)))
        val upperBound = min(remainingBatches, maxStackBatches)
        val cells = recipe.cells.filterNotNull().sortedBy { it.acceptedIds.size }
        if (cells.isEmpty()) return upperBound

        val canonicalPool = GridClickSupport.canonicalizeCounts(inventoryCounts)
        for (candidate in upperBound downTo 1) {
            if (RecipeBookHelper.canFillUniformCells(cells, candidate, canonicalPool)) {
                return candidate
            }
        }
        return 0
    }

    fun executeBuiltInCraft(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractContainerMenu,
        plan: GridCraftPlan,
    ): Map<String, Any?> {
        val recipe = requireNotNull(plan.recipe)
        val gridWidth = if (menu is CraftingMenu) 3 else 2
        val gridCount = gridWidth * gridWidth
        val playerSlotRange = if (menu is CraftingMenu) 10 until 46 else 9 until 45
        GridClickSupport.clearGridAndCursor(player, gameMode, menu, gridCount)

        var batchesRemaining = plan.batches
        var totalBatches = 0
        var errorReason: String? = null
        while (batchesRemaining > 0) {
            val liveCounts = RecipeBookHelper.countMenuRange(menu, playerSlotRange)
            val passBatches = computeUniformPassBatches(recipe, batchesRemaining, liveCounts)
            if (passBatches <= 0) {
                errorReason = "Insufficient uniform ingredients for '${recipe.outputItemId}' ($batchesRemaining batch(es) left)"
                break
            }
            val placed = placeRecipePass(
                player = player,
                gameMode = gameMode,
                menu = menu,
                recipe = recipe,
                gridWidth = gridWidth,
                passBatches = passBatches,
                playerSlotRange = playerSlotRange,
            )
            if (!placed) {
                GridClickSupport.clearGridAndCursor(player, gameMode, menu, gridCount)
                errorReason = "Inventory changed while filling grid for '${recipe.outputItemId}'"
                break
            }
            gameMode.handleContainerInput(menu.containerId, 0, 0, ContainerInput.QUICK_MOVE, player)
            GridClickSupport.clearGridAndCursor(player, gameMode, menu, gridCount)
            totalBatches += passBatches
            batchesRemaining -= passBatches
        }
        val remaining = GridClickSupport.computeRemainingIngredients(recipe, countPlayerInventory(player))
        return buildMap {
            put("craftedCount", totalBatches * recipe.outputPerCraft)
            put("batches", totalBatches)
            put("outputItem", recipe.outputItemId)
            put("usedCraftingTable", menu is CraftingMenu)
            put("remainingIngredients", remaining)
            errorReason?.let { put("error", it) }
        }
    }

    fun tryRecipeBookFallback(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractContainerMenu,
        canonicalTarget: String,
        count: Int,
    ): Map<String, Any?> {
        val gridCount = if (menu is CraftingMenu) 9 else 4
        val outcome = requestRecipeBookPlacement(
            player = player,
            gameMode = gameMode,
            menu = menu,
            canonicalTarget = canonicalTarget,
            count = count,
        )
        if (outcome is RecipeBookPlaceOutcome.Failed) {
            return mapOf(
                "craftedCount" to 0,
                "outputItem" to canonicalTarget,
                "missing" to outcome.missing,
                "error" to outcome.error,
            )
        }
        val placed = outcome as RecipeBookPlaceOutcome.Placed
        if (menu.slots[0].item.isEmpty) {
            return mapOf(
                "craftedCount" to 0,
                "batches" to 0,
                "outputItem" to canonicalTarget,
                "usedCraftingTable" to (menu is CraftingMenu),
                "usedRecipeBookFallback" to true,
                "pendingServerSync" to true,
                "remainingIngredients" to emptyMap<String, Int>(),
            )
        }
        val beforeCount = countPlayerInventory(player)[canonicalTarget] ?: 0
        gameMode.handleContainerInput(menu.containerId, 0, 0, ContainerInput.QUICK_MOVE, player)
        GridClickSupport.clearGridAndCursor(player, gameMode, menu, gridCount)
        val afterCount = countPlayerInventory(player)[canonicalTarget] ?: 0
        val actualCrafted = (afterCount - beforeCount).coerceAtLeast(0)
        val batches = if (actualCrafted > 0) (actualCrafted / placed.perCraft).coerceAtLeast(1) else 0
        return mapOf(
            "craftedCount" to actualCrafted,
            "batches" to batches,
            "outputItem" to canonicalTarget,
            "usedCraftingTable" to (menu is CraftingMenu),
            "usedRecipeBookFallback" to true,
            "remainingIngredients" to emptyMap<String, Int>(),
        )
    }

    internal fun requestRecipeBookPlacement(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractContainerMenu,
        canonicalTarget: String,
        count: Int,
    ): RecipeBookPlaceOutcome {
        val level = NullableBypass.mc()?.level
            ?: return RecipeBookPlaceOutcome.Failed("No recipe found for '$canonicalTarget'")
        val gridCount = if (menu is CraftingMenu) 9 else 4
        GridClickSupport.clearGridAndCursor(player, gameMode, menu, gridCount)

        val match = RecipeBookHelper.findCraftableRecipe(player, level, canonicalTarget)
        if (match == null) {
            return RecipeBookPlaceOutcome.Failed("No known or craftable recipe for '$canonicalTarget'")
        }
        if (!match.craftable) {
            return RecipeBookPlaceOutcome.Failed(
                error = "Recipe '$canonicalTarget' is not currently craftable with inventory items",
                missing = listOf(mapOf("item" to canonicalTarget, "reason" to "missing ingredients")),
            )
        }
        gameMode.handlePlaceRecipe(menu.containerId, match.recipeId, count > match.perCraft)
        return RecipeBookPlaceOutcome.Placed(match.perCraft)
    }

    @Suppress("LongParameterList")
    private fun placeRecipePass(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractContainerMenu,
        recipe: CatalogCraftRecipe,
        gridWidth: Int,
        passBatches: Int,
        playerSlotRange: IntRange,
    ): Boolean {
        for (row in 0 until recipe.height) {
            for (col in 0 until recipe.width) {
                val spec = recipe.cells[row * recipe.width + col] ?: continue
                val ok = GridClickSupport.placeIntoGridSlot(
                    player = player,
                    gameMode = gameMode,
                    menu = menu,
                    spec = spec,
                    gridSlotId = 1 + row * gridWidth + col,
                    amount = passBatches,
                    playerSlotRange = playerSlotRange,
                )
                if (!ok) return false
            }
        }
        return true
    }

    private fun buildGridPlan(
        recipe: CatalogCraftRecipe,
        batches: Int,
        needsTable: Boolean,
        missing: List<Map<String, Any?>>,
    ): GridCraftPlan = when {
        needsTable -> GridCraftPlan(
            canCraft = false,
            outputItemId = recipe.outputItemId,
            batches = batches,
            outputCount = 0,
            requiresCraftingTable = true,
            recipe = recipe,
            missing = missing,
            error = "Recipe for '${recipe.outputItemId}' requires an open 3x3 Crafting Table",
        )
        missing.isNotEmpty() -> GridCraftPlan(
            canCraft = false,
            outputItemId = recipe.outputItemId,
            batches = batches,
            outputCount = 0,
            requiresCraftingTable = false,
            recipe = recipe,
            missing = missing,
            error = "Insufficient ingredients for '${recipe.outputItemId}'",
        )
        else -> GridCraftPlan(
            canCraft = true,
            outputItemId = recipe.outputItemId,
            batches = batches,
            outputCount = batches * recipe.outputPerCraft,
            requiresCraftingTable = false,
            recipe = recipe,
        )
    }
}

private object RecipeBookHelper {

    data class RecipeBookMatch(
        val recipeId: RecipeDisplayId,
        val perCraft: Int,
        val craftable: Boolean,
    )

    fun canFillUniformCells(
        sortedCells: List<CatalogIngredientSpec>,
        batchSize: Int,
        canonicalPool: Map<String, Int>,
    ): Boolean {
        val remaining = LinkedHashMap<String, Int>(canonicalPool)
        for (spec in sortedCells) {
            val chosen = remaining.entries
                .asSequence()
                .filter { (id, qty) -> qty >= batchSize && spec.matches(id) }
                .maxByOrNull { it.value }
                ?.key
                ?: return false
            val next = (remaining[chosen] ?: 0) - batchSize
            if (next <= 0) remaining.remove(chosen) else remaining[chosen] = next
        }
        return true
    }

    fun countMenuRange(menu: AbstractContainerMenu, playerSlotRange: IntRange): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (idx in playerSlotRange) {
            val stack = menu.slots[idx].item
            if (stack.isEmpty) continue
            val id = GridClickSupport.itemIdOf(stack)
            counts[id] = (counts[id] ?: 0) + stack.count
        }
        return counts
    }

    fun findCraftableRecipe(
        player: LocalPlayer,
        level: ClientLevel,
        canonicalTarget: String,
    ): RecipeBookMatch? {
        val context = SlotDisplayContext.fromLevel(level)
        val stacked = StackedItemContents()
        player.inventory.fillStackedContents(stacked)
        var uncraftableMatch: RecipeBookMatch? = null
        for (collection in player.recipeBook.getCollection(SearchRecipeBookCategory.CRAFTING)) {
            for (recipe in collection.recipes) {
                val resultStack = recipe.resultItems(context)
                    .firstOrNull { GridClickSupport.itemIdOf(it) == canonicalTarget }
                    ?: continue
                val perCraft = resultStack.count.coerceAtLeast(1)
                val hasReqs = recipe.craftingRequirements().isPresent
                val craftable = !hasReqs || recipe.canCraft(stacked) || collection.isCraftable(recipe.id)
                if (craftable) return RecipeBookMatch(recipe.id, perCraft, craftable = true)
                if (uncraftableMatch == null) uncraftableMatch = RecipeBookMatch(recipe.id, perCraft, craftable = false)
            }
        }
        return uncraftableMatch
    }
}

private object GridClickSupport {

    fun itemIdOf(stack: ItemStack): String = BuiltInRegistries.ITEM.getKey(stack.item).toString()

    fun canonicalizeCounts(raw: Map<String, Int>): Map<String, Int> {
        val result = LinkedHashMap<String, Int>(raw.size)
        for ((key, value) in raw) {
            if (value <= 0) continue
            val id = GoalKnowledgeCatalog.canonicalizeItemId(key)
            if (id.isNotEmpty()) result[id] = (result[id] ?: 0) + value
        }
        return result
    }

    fun computeMissingIngredients(
        recipe: CatalogCraftRecipe,
        batches: Int,
        inventoryCounts: Map<String, Int>,
    ): List<Map<String, Any?>> {
        val requiredBySpec = LinkedHashMap<CatalogIngredientSpec, Int>()
        for (cell in recipe.cells) {
            if (cell != null) requiredBySpec[cell] = (requiredBySpec[cell] ?: 0) + batches
        }
        return buildList {
            for ((spec, needed) in requiredBySpec) {
                val available = sumMatching(inventoryCounts, spec)
                if (available < needed) {
                    add(
                        mapOf(
                            "item" to spec.label,
                            "required" to needed,
                            "available" to available,
                            "missing" to (needed - available),
                        ),
                    )
                }
            }
        }
    }

    fun computeRemainingIngredients(recipe: CatalogCraftRecipe, counts: Map<String, Int>): Map<String, Int> {
        val result = LinkedHashMap<String, Int>()
        for (spec in recipe.cells.filterNotNull().distinct()) {
            result[spec.label] = max(0, sumMatching(counts, spec))
        }
        return result
    }

    fun clearGridAndCursor(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractContainerMenu,
        gridCount: Int,
    ) {
        if (!menu.carried.isEmpty) {
            menu.slots.firstOrNull { it.container === player.inventory && it.item.isEmpty }?.let { emptySlot ->
                gameMode.handleContainerInput(menu.containerId, emptySlot.index, 0, ContainerInput.PICKUP, player)
            }
        }
        for (gridSlot in 1..gridCount) {
            if (!menu.slots[gridSlot].item.isEmpty) {
                gameMode.handleContainerInput(menu.containerId, gridSlot, 0, ContainerInput.QUICK_MOVE, player)
            }
        }
    }

    @Suppress("LongParameterList")
    fun placeIntoGridSlot(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractContainerMenu,
        spec: CatalogIngredientSpec,
        gridSlotId: Int,
        amount: Int,
        playerSlotRange: IntRange,
    ): Boolean {
        var remaining = amount
        val preferredItem = selectDominantMatchingItem(menu, spec, playerSlotRange, amount)
        for (slotIdx in playerSlotRange) {
            if (remaining <= 0) break
            val stack = menu.slots[slotIdx].item
            if (!canUseSlotForGrid(stack, menu.slots[gridSlotId].item, spec, preferredItem)) continue

            gameMode.handleContainerInput(menu.containerId, slotIdx, 0, ContainerInput.PICKUP, player)
            val take = min(remaining, menu.carried.count)
            repeat(take) {
                gameMode.handleContainerInput(menu.containerId, gridSlotId, 1, ContainerInput.PICKUP, player)
            }
            remaining -= take
            returnCarriedItem(
                player = player,
                gameMode = gameMode,
                menu = menu,
                preferredSlot = slotIdx,
                playerSlotRange = playerSlotRange,
            )
        }
        return remaining <= 0
    }

    private fun returnCarriedItem(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractContainerMenu,
        preferredSlot: Int,
        playerSlotRange: IntRange,
    ) {
        if (!menu.carried.isEmpty) {
            gameMode.handleContainerInput(menu.containerId, preferredSlot, 0, ContainerInput.PICKUP, player)
        }
        if (!menu.carried.isEmpty) {
            playerSlotRange.firstOrNull { menu.slots[it].item.isEmpty }?.let { empty ->
                gameMode.handleContainerInput(menu.containerId, empty, 0, ContainerInput.PICKUP, player)
            }
        }
    }

    private fun canUseSlotForGrid(
        stack: ItemStack,
        currentGrid: ItemStack,
        spec: CatalogIngredientSpec,
        preferredItem: String?,
    ): Boolean {
        if (stack.isEmpty || !spec.matches(itemIdOf(stack))) return false
        if (!currentGrid.isEmpty) {
            return ItemStack.isSameItemSameComponents(currentGrid, stack)
        }
        return preferredItem == null || itemIdOf(stack) == preferredItem
    }

    private fun selectDominantMatchingItem(
        menu: AbstractContainerMenu,
        spec: CatalogIngredientSpec,
        playerSlotRange: IntRange,
        minCount: Int,
    ): String? {
        if (spec.acceptedIds.size <= 1 || minCount <= 1) return null
        val totals = LinkedHashMap<String, Int>()
        for (idx in playerSlotRange) {
            val st = menu.slots[idx].item
            if (st.isEmpty) continue
            val id = itemIdOf(st)
            if (spec.matches(id)) {
                totals[id] = (totals[id] ?: 0) + st.count
            }
        }
        return totals.entries
            .asSequence()
            .filter { it.value >= minCount }
            .maxByOrNull { it.value }
            ?.key
    }

    private fun sumMatching(counts: Map<String, Int>, spec: CatalogIngredientSpec): Int {
        var total = 0
        for ((id, qty) in counts) {
            if (spec.matches(id)) total += qty
        }
        return total
    }
}
