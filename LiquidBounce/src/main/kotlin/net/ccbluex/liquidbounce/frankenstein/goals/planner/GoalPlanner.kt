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

package net.ccbluex.liquidbounce.frankenstein.goals.planner

import net.ccbluex.liquidbounce.frankenstein.goals.model.CatalogCraftRecipe
import net.ccbluex.liquidbounce.frankenstein.goals.model.CatalogIngredientSpec
import net.ccbluex.liquidbounce.frankenstein.goals.model.CatalogMineSource
import net.ccbluex.liquidbounce.frankenstein.goals.model.CatalogMobDropSource
import net.ccbluex.liquidbounce.frankenstein.goals.model.CatalogSmeltRecipe
import net.ccbluex.liquidbounce.frankenstein.goals.model.ChestKey
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNodeStatus
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalPlanResult
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalRequest
import net.ccbluex.liquidbounce.frankenstein.goals.model.HuntMode
import net.ccbluex.liquidbounce.frankenstein.goals.model.ItemRequirement
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerConfig
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerWorldSnapshot
import net.ccbluex.liquidbounce.frankenstein.goals.model.RememberedChest
import net.ccbluex.liquidbounce.frankenstein.goals.model.ToolTier
import net.ccbluex.liquidbounce.frankenstein.goals.model.WorkstationType
import net.minecraft.core.BlockPos
import kotlin.math.ceil

object GoalPlanner {

    fun plan(
        request: GoalRequest,
        snapshot: PlannerWorldSnapshot,
        config: PlannerConfig = PlannerConfig(),
    ): GoalPlanResult {
        val ledger = MutableInventoryLedger.from(snapshot, config)
        val context = PlannerContext(snapshot, config)
        val root = when (request) {
            is GoalRequest.AcquireItem -> planAcquireItem(request, ledger, context)
            is GoalRequest.CompoundGoal -> planTargets(request.label, request.targets, ledger, context)
            is GoalRequest.PresetKitGoal -> planPresetKit(request, ledger, context)
            is GoalRequest.BlueprintPrepGoal -> planTargets(request.label, request.targets, ledger, context)
            is GoalRequest.DirectSmeltGoal -> DirectSmeltPlanner.plan(request, ledger, context)
            is GoalRequest.DirectHuntGoal -> DirectGoalPlanner.planDirectHunt(request, ledger, context)
            is GoalRequest.DirectChestWithdrawGoal -> DirectGoalPlanner.planDirectChestWithdraw(request, ledger, context)
        }
        return buildPlanResult(request, root)
    }

    private fun planAcquireItem(
        request: GoalRequest.AcquireItem,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): GoalNode {
        val itemId = GoalKnowledgeCatalog.canonicalizeItemId(request.itemId)
        if (itemId.isEmpty() || request.count <= 0) {
            return GoalNode.CompositeNode(ledger.nextId("root"), request.label, emptyList(), GoalNodeStatus.DONE)
        }
        val cursor = PlanCursor(ledger, context, depth = 0, visited = emptySet())
        val candidate = RoutePlanner.acquireItem(itemId, request.count, cursor, isTopLevel = true)
        return wrapNodes(ledger.nextId("root"), request.label, candidate)
    }

    private fun planPresetKit(
        request: GoalRequest.PresetKitGoal,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): GoalNode {
        val targets = GoalKnowledgeCatalog.presetKit(request.kitId)
        if (targets == null) {
            val available = GoalKnowledgeCatalog.presetKitIds().joinToString(", ")
            return GoalNode.BlockedNode(
                id = ledger.nextId("blocked"),
                label = request.label,
                reason = "Unknown preset kit '${request.kitId}'. Available kits: $available",
            )
        }
        return planTargets(request.label, targets, ledger, context)
    }

    private fun planTargets(
        label: String,
        rawTargets: List<ItemRequirement>,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): GoalNode {
        val merged = aggregateRequirements(rawTargets)
        val children = ArrayList<GoalNode>(merged.size)
        for (req in merged) {
            val cursor = PlanCursor(ledger, context, depth = 0, visited = emptySet())
            val candidate = RoutePlanner.acquireItem(req.itemId, req.count, cursor, isTopLevel = true)
            if (candidate.feasible) ledger.adopt(candidate.ledgerAfter)
            val subNode = wrapNodes(
                id = ledger.nextId("target"),
                label = "${req.count} x ${req.itemId.substringAfter(':')}",
                candidate = candidate,
            )
            if (subNode !is GoalNode.CompositeNode || subNode.children.isNotEmpty()) children.add(subNode)
        }
        val status = when {
            children.any(::containsBlocked) -> GoalNodeStatus.BLOCKED
            children.isEmpty() -> GoalNodeStatus.DONE
            else -> GoalNodeStatus.PENDING
        }
        return GoalNode.CompositeNode(ledger.nextId("root"), label, children, status)
    }

    private fun buildPlanResult(request: GoalRequest, root: GoalNode): GoalPlanResult {
        val leaves = ArrayList<GoalNode>()
        collectLeaves(root, leaves)
        val blockers = leaves.filterIsInstance<GoalNode.BlockedNode>().map { it.reason }.distinct()
        val feasible = blockers.isEmpty()
        val alreadySatisfied = feasible && leaves.isEmpty()
        val activeLeaf = leaves.firstOrNull { it !is GoalNode.BlockedNode && it.status != GoalNodeStatus.DONE }
        val requiresHunting = leaves.any { it is GoalNode.HuntNode }
        val summary = when {
            alreadySatisfied -> "${request.label}: already satisfied"
            !feasible -> "${request.label}: blocked — ${blockers.first()}"
            else -> "${request.label}: ${leaves.size} step(s), next: ${activeLeaf?.label ?: "done"}"
        }
        return GoalPlanResult(
            request = request,
            feasible = feasible,
            alreadySatisfied = alreadySatisfied,
            root = root,
            orderedLeafSteps = leaves,
            activeLeaf = activeLeaf,
            blockers = blockers,
            summaryText = summary,
            requiresHunting = requiresHunting,
        )
    }

    private fun collectLeaves(node: GoalNode, out: MutableList<GoalNode>) {
        if (node is GoalNode.CompositeNode) {
            for (child in node.children) {
                collectLeaves(child, out)
            }
        } else {
            out.add(node)
        }
    }

    private fun containsBlocked(node: GoalNode): Boolean = when (node) {
        is GoalNode.BlockedNode -> true
        is GoalNode.CompositeNode -> node.children.any(::containsBlocked)
        else -> false
    }

    private fun aggregateRequirements(rawTargets: List<ItemRequirement>): List<ItemRequirement> {
        val totals = LinkedHashMap<String, Int>()
        for (req in rawTargets) {
            if (req.count <= 0) continue
            val canonical = GoalKnowledgeCatalog.canonicalizeItemId(req.itemId)
            if (canonical.isEmpty()) continue
            totals[canonical] = (totals[canonical] ?: 0) + req.count
        }
        return totals.map { (id, count) -> ItemRequirement(id, count) }
    }

    private fun wrapNodes(id: String, label: String, candidate: RouteCandidate): GoalNode {
        if (!candidate.feasible) {
            val blocked = candidate.nodes.firstOrNull { it is GoalNode.BlockedNode }
            return blocked ?: GoalNode.BlockedNode(id, label, candidate.blockerReason ?: "Unachievable goal")
        }
        val status = if (candidate.nodes.isEmpty()) GoalNodeStatus.DONE else GoalNodeStatus.PENDING
        return GoalNode.CompositeNode(id, label, candidate.nodes, status)
    }
}

private class PlannerContext(
    val snapshot: PlannerWorldSnapshot,
    val config: PlannerConfig,
) {
    val blacklistedItems: Set<String> = snapshot.blacklistedItems
        .mapTo(HashSet()) { GoalKnowledgeCatalog.canonicalizeItemId(it) }

    private val dynamicRecipesByOutput: Map<String, List<CatalogCraftRecipe>> = snapshot.unlockedDynamicRecipes
        .groupBy { GoalKnowledgeCatalog.canonicalizeItemId(it.outputItemId) }

    fun craftRecipesFor(itemId: String): List<CatalogCraftRecipe> {
        val builtIn = GoalKnowledgeCatalog.findCraftRecipe(itemId)
        val dynamic = dynamicRecipesByOutput[itemId].orEmpty()
        return when {
            builtIn == null -> dynamic
            dynamic.isEmpty() -> listOf(builtIn)
            else -> buildList(1 + dynamic.size) {
                add(builtIn)
                addAll(dynamic)
            }
        }
    }
}

private data class PlanCursor(
    val ledger: MutableInventoryLedger,
    val context: PlannerContext,
    val depth: Int,
    val visited: Set<String>,
) {
    fun fork(nextLedger: MutableInventoryLedger = ledger.copy()): PlanCursor = copy(ledger = nextLedger)

    fun descend(itemId: String, nextLedger: MutableInventoryLedger = ledger.copy()): PlanCursor =
        PlanCursor(nextLedger, context, depth + 1, visited + itemId)
}

private class MutableInventoryLedger(
    private val inventory: MutableMap<String, Int>,
    private val reservedTools: MutableMap<String, Int>,
    private val chestBalances: LinkedHashMap<ChestKey, MutableMap<String, Int>>,
    val availableWorkstations: MutableSet<WorkstationType>,
    var bestPickaxeTier: ToolTier,
    private var nextSeq: Int,
) {
    fun copy(): MutableInventoryLedger = MutableInventoryLedger(
        inventory = LinkedHashMap(inventory),
        reservedTools = LinkedHashMap(reservedTools),
        chestBalances = chestBalances.entries.associateTo(LinkedHashMap()) { (k, v) -> k to LinkedHashMap(v) },
        availableWorkstations = LinkedHashSet(availableWorkstations),
        bestPickaxeTier = bestPickaxeTier,
        nextSeq = nextSeq,
    )

    fun adopt(other: MutableInventoryLedger) {
        inventory.clear()
        inventory.putAll(other.inventory)
        reservedTools.clear()
        reservedTools.putAll(other.reservedTools)
        chestBalances.clear()
        for ((k, v) in other.chestBalances) {
            chestBalances[k] = LinkedHashMap(v)
        }
        availableWorkstations.clear()
        availableWorkstations.addAll(other.availableWorkstations)
        bestPickaxeTier = other.bestPickaxeTier
        nextSeq = other.nextSeq
    }

    fun nextId(prefix: String): String {
        nextSeq += 1
        return "${prefix}_$nextSeq"
    }

    fun availableInInventory(itemId: String): Int = inventory[itemId] ?: 0

    fun totalInChests(itemId: String): Int = chestBalances.values.sumOf { it[itemId] ?: 0 }

    fun takeInventory(itemId: String, needed: Int, allowReservedTools: Boolean): Int {
        if (needed <= 0) return 0
        var taken = takeFromMap(inventory, itemId, needed)
        if (allowReservedTools && taken < needed) {
            taken += takeFromMap(reservedTools, itemId, needed - taken)
        }
        return taken
    }

    fun creditInventory(itemId: String, amount: Int) {
        if (amount <= 0) return
        inventory[itemId] = (inventory[itemId] ?: 0) + amount
    }

    fun protectTool(itemId: String) {
        reservedTools[itemId] = (reservedTools[itemId] ?: 0) + 1
        val tier = GoalKnowledgeCatalog.pickaxeTierOf(itemId)
        if (tier.rank > bestPickaxeTier.rank) bestPickaxeTier = tier
    }

    fun withdrawFromChests(itemId: String, needed: Int, outNodes: MutableList<GoalNode>): Int {
        if (needed <= 0) return 0
        var remaining = needed
        var totalTaken = 0
        for ((key, contents) in chestBalances) {
            if (remaining <= 0) break
            val taken = takeFromMap(contents, itemId, remaining)
            if (taken > 0) {
                outNodes.add(
                    GoalNode.WithdrawChestNode(
                        id = nextId("withdraw"),
                        chestPos = BlockPos(key.x, key.y, key.z),
                        dimensionId = key.dimensionId,
                        itemId = itemId,
                        count = taken,
                        chestKey = key,
                    ),
                )
                remaining -= taken
                totalTaken += taken
            }
        }
        return totalTaken
    }

    companion object {
        fun from(snapshot: PlannerWorldSnapshot, config: PlannerConfig): MutableInventoryLedger {
            val inv = LinkedHashMap<String, Int>()
            for ((rawId, count) in snapshot.inventoryCounts) {
                if (count <= 0) continue
                val id = GoalKnowledgeCatalog.canonicalizeItemId(rawId)
                if (id.isNotEmpty()) inv[id] = (inv[id] ?: 0) + count
            }
            val reserved = LinkedHashMap<String, Int>()
            var bestTier = snapshot.bestPickaxeTier
            val bestPickId = findBestPickaxeId(inv)
            if (bestPickId != null) {
                val tier = GoalKnowledgeCatalog.pickaxeTierOf(bestPickId)
                if (tier.rank > bestTier.rank) bestTier = tier
                takeFromMap(inv, bestPickId, 1)
                reserved[bestPickId] = 1
            }
            return MutableInventoryLedger(
                inventory = inv,
                reservedTools = reserved,
                chestBalances = buildChestBalances(snapshot, config),
                availableWorkstations = LinkedHashSet(snapshot.nearbyWorkstations.keys),
                bestPickaxeTier = bestTier,
                nextSeq = 0,
            )
        }

        private fun findBestPickaxeId(inv: Map<String, Int>): String? {
            var bestId: String? = null
            var bestRank = ToolTier.NONE.rank
            for ((id, count) in inv) {
                if (count <= 0) continue
                val rank = GoalKnowledgeCatalog.pickaxeTierOf(id).rank
                if (rank > bestRank) {
                    bestRank = rank
                    bestId = id
                }
            }
            return bestId
        }

        private fun buildChestBalances(
            snapshot: PlannerWorldSnapshot,
            config: PlannerConfig,
        ): LinkedHashMap<ChestKey, MutableMap<String, Int>> {
            val maxDistSq = config.maxChestRadius.toLong() * config.maxChestRadius.toLong()
            val px = snapshot.playerPos.x
            val py = snapshot.playerPos.y
            val pz = snapshot.playerPos.z
            val eligible = snapshot.rememberedChests
                .filter { chest ->
                    chest.explicitlyAllowed &&
                        chest.key.dimensionId == snapshot.dimensionId &&
                        chest.key !in snapshot.blacklistedChestKeys &&
                        distanceSq(px, py, pz, chest.key) <= maxDistSq
                }
                .sortedWith(
                    compareBy<RememberedChest>(
                        { distanceSq(px, py, pz, it.key) },
                        { it.key.x },
                        { it.key.y },
                        { it.key.z },
                    ),
                )
            val result = LinkedHashMap<ChestKey, MutableMap<String, Int>>(eligible.size)
            for (chest in eligible) {
                val map = LinkedHashMap<String, Int>()
                for ((rawId, count) in chest.itemCounts) {
                    if (count <= 0) continue
                    val id = GoalKnowledgeCatalog.canonicalizeItemId(rawId)
                    if (id.isNotEmpty()) map[id] = (map[id] ?: 0) + count
                }
                if (map.isNotEmpty()) result[chest.key] = map
            }
            return result
        }

        private fun distanceSq(px: Int, py: Int, pz: Int, key: ChestKey): Long {
            val dx = (key.x - px).toLong()
            val dy = (key.y - py).toLong()
            val dz = (key.z - pz).toLong()
            return dx * dx + dy * dy + dz * dz
        }

        private fun takeFromMap(map: MutableMap<String, Int>, key: String, amount: Int): Int {
            val have = map[key] ?: 0
            val taken = minOf(have, amount)
            if (taken <= 0) return 0
            val left = have - taken
            if (left <= 0) map.remove(key) else map[key] = left
            return taken
        }
    }
}

private data class RouteCandidate(
    val feasible: Boolean,
    val nodes: List<GoalNode>,
    val cost: Double,
    val ledgerAfter: MutableInventoryLedger,
    val blockerReason: String? = null,
) {
    companion object {
        fun blocked(ledger: MutableInventoryLedger, reason: String): RouteCandidate = RouteCandidate(
            feasible = false,
            nodes = emptyList(),
            cost = Double.POSITIVE_INFINITY,
            ledgerAfter = ledger,
            blockerReason = reason,
        )

        fun ok(nodes: List<GoalNode>, ledger: MutableInventoryLedger): RouteCandidate = RouteCandidate(
            feasible = true,
            nodes = nodes,
            cost = RouteCostEstimator.estimate(nodes),
            ledgerAfter = ledger,
        )
    }
}

private object RouteCostEstimator {
    fun estimate(nodes: List<GoalNode>): Double {
        var total = 0.0
        for (node in nodes) {
            total += when (node) {
                is GoalNode.WithdrawChestNode -> 2.0 + 0.05 * node.count
                is GoalNode.CraftNode -> 3.0 + 0.1 * node.outputCount
                is GoalNode.EnsureWorkstationNode -> 5.0
                is GoalNode.SmeltNode -> 8.0 + 0.8 * node.outputCount
                is GoalNode.MineNode -> 12.0 + 1.5 * node.targetCount + node.requiredPickaxeTier.rank * 2.0
                is GoalNode.HuntNode -> if (node.isHostile) {
                    30.0 + 4.0 * node.targetCount
                } else {
                    16.0 + 2.5 * node.targetCount
                }
                is GoalNode.CompositeNode -> estimate(node.children)
                is GoalNode.BlockedNode -> Double.POSITIVE_INFINITY
            }
        }
        return total
    }

    fun pickBestBlockerReason(itemId: String, reasons: List<String>): String {
        if (reasons.isEmpty()) return "No known craft, smelt, mine, or hunt route for '$itemId'"
        val prioritized = reasons.firstOrNull {
            it.contains("COMBAT_ENTITY") ||
                it.contains("requires minecraft:") ||
                it.contains("AllowHostileHunting") ||
                it.contains("blacklisted")
        }
        return prioritized ?: reasons.first()
    }
}

private object RoutePlanner {

    fun acquireItem(itemId: String, count: Int, cursor: PlanCursor, isTopLevel: Boolean): RouteCandidate {
        if (count <= 0) return RouteCandidate.ok(emptyList(), cursor.ledger)
        val working = cursor.ledger.copy()
        val prefixNodes = ArrayList<GoalNode>()
        var remaining = count - working.takeInventory(itemId, count, allowReservedTools = isTopLevel)
        if (remaining > 0 && cursor.context.config.useRememberedChests) {
            remaining -= working.withdrawFromChests(itemId, remaining, prefixNodes)
        }
        if (remaining <= 0) {
            updatePickaxeTierIfTopLevel(itemId, working, isTopLevel)
            return RouteCandidate.ok(prefixNodes, working)
        }
        val guardFailure = checkGuards(itemId, cursor)
        if (guardFailure != null) return RouteCandidate.blocked(working, guardFailure)
        val candidates = evaluateAllRoutes(itemId, remaining, cursor.descend(itemId, working))
        val best = candidates.filter { it.feasible }.minByOrNull { it.cost }
        if (best == null) {
            val reason = RouteCostEstimator.pickBestBlockerReason(itemId, candidates.mapNotNull { it.blockerReason })
            return RouteCandidate.blocked(working, reason)
        }
        val combined = if (prefixNodes.isEmpty()) best.nodes else prefixNodes + best.nodes
        updatePickaxeTierIfTopLevel(itemId, best.ledgerAfter, isTopLevel)
        return RouteCandidate.ok(combined, best.ledgerAfter)
    }

    private fun checkGuards(itemId: String, cursor: PlanCursor): String? = when {
        itemId in cursor.context.blacklistedItems -> "Item '$itemId' is blacklisted for this session"
        itemId in cursor.visited -> "Dependency cycle detected while planning '$itemId'"
        cursor.depth > cursor.context.config.maxPlanDepth ->
            "Max planning depth (${cursor.context.config.maxPlanDepth}) exceeded while planning '$itemId'"
        else -> null
    }

    private fun evaluateAllRoutes(itemId: String, remaining: Int, nextCursor: PlanCursor): List<RouteCandidate> {
        val candidates = ArrayList<RouteCandidate>(4)
        for (recipe in nextCursor.context.craftRecipesFor(itemId)) {
            candidates.add(planCraftRoute(recipe, remaining, nextCursor.fork()))
        }
        GoalKnowledgeCatalog.findSmeltByOutput(itemId)?.let { smelt ->
            candidates.add(planSmeltRoute(smelt, remaining, nextCursor.fork()))
        }
        GoalKnowledgeCatalog.findMineSource(itemId)?.let { mine ->
            candidates.add(planMineRoute(mine, remaining, nextCursor.fork()))
        }
        GoalKnowledgeCatalog.findMobDropSource(itemId)?.let { hunt ->
            candidates.add(planHuntRoute(hunt, remaining, nextCursor.fork()))
        }
        return candidates
    }

    private fun planCraftRoute(recipe: CatalogCraftRecipe, needed: Int, cursor: PlanCursor): RouteCandidate {
        val batches = ceil(needed.toDouble() / recipe.outputPerCraft.toDouble()).toInt().coerceAtLeast(1)
        val totalOutput = batches * recipe.outputPerCraft
        val nodes = ArrayList<GoalNode>()
        if (recipe.requires3x3) {
            val station = ensureWorkstation(WorkstationType.CRAFTING_TABLE, cursor)
            if (!station.feasible) return station
            nodes.addAll(station.nodes)
        }
        val specCounts = LinkedHashMap<CatalogIngredientSpec, Int>()
        for (cell in recipe.cells) {
            if (cell != null) specCounts[cell] = (specCounts[cell] ?: 0) + batches
        }
        val inputTotals = LinkedHashMap<String, Int>()
        for ((spec, qty) in specCounts) {
            val resolved = IngredientSpecResolver.resolve(spec, qty, cursor)
            if (!resolved.candidate.feasible) return resolved.candidate
            cursor.ledger.adopt(resolved.candidate.ledgerAfter)
            nodes.addAll(resolved.candidate.nodes)
            for ((inId, inCount) in resolved.usedItems) {
                inputTotals[inId] = (inputTotals[inId] ?: 0) + inCount
            }
        }
        nodes.add(
            GoalNode.CraftNode(
                id = cursor.ledger.nextId("craft"),
                outputItemId = recipe.outputItemId,
                outputCount = totalOutput,
                recipeId = recipe.outputItemId,
                requiresCraftingTable = recipe.requires3x3,
                inputs = inputTotals.map { (id, qty) -> ItemRequirement(id, qty) },
            ),
        )
        if (totalOutput > needed) cursor.ledger.creditInventory(recipe.outputItemId, totalOutput - needed)
        return RouteCandidate.ok(nodes, cursor.ledger)
    }

    private fun planSmeltRoute(recipe: CatalogSmeltRecipe, needed: Int, cursor: PlanCursor): RouteCandidate {
        val nodes = ArrayList<GoalNode>()
        val station = ensureWorkstation(WorkstationType.FURNACE, cursor)
        if (!station.feasible) return station
        nodes.addAll(station.nodes)

        val chosenInput = chooseSmeltInputId(recipe, needed, cursor)
        val inputCandidate = acquireItem(chosenInput, needed, cursor, isTopLevel = false)
        if (!inputCandidate.feasible) return inputCandidate
        cursor.ledger.adopt(inputCandidate.ledgerAfter)
        nodes.addAll(inputCandidate.nodes)

        val fuelResult = FuelPlanner.acquireFuel(needed, null, cursor)
        if (!fuelResult.candidate.feasible) return fuelResult.candidate
        cursor.ledger.adopt(fuelResult.candidate.ledgerAfter)
        nodes.addAll(fuelResult.candidate.nodes)

        nodes.add(
            GoalNode.SmeltNode(
                id = cursor.ledger.nextId("smelt"),
                inputItemId = chosenInput,
                outputItemId = recipe.outputItemId,
                outputCount = needed,
                fuelItemId = fuelResult.fuelItemId,
                fuelCount = fuelResult.fuelCount,
            ),
        )
        return RouteCandidate.ok(nodes, cursor.ledger)
    }

    private fun planMineRoute(source: CatalogMineSource, needed: Int, cursor: PlanCursor): RouteCandidate {
        val dim = cursor.context.snapshot.dimensionId
        if (dim !in source.dimensions) {
            return RouteCandidate.blocked(
                cursor.ledger,
                "${source.dropItemId} requires ${source.dimensions.joinToString()} (currently in $dim)",
            )
        }
        val nodes = ArrayList<GoalNode>()
        if (cursor.ledger.bestPickaxeTier.rank < source.minPickaxeTier.rank) {
            val pickId = source.minPickaxeTier.pickaxeItemId
                ?: return RouteCandidate.blocked(cursor.ledger, "No pickaxe defined for tier ${source.minPickaxeTier}")
            val pickCandidate = acquireItem(pickId, 1, cursor, isTopLevel = false)
            if (!pickCandidate.feasible) return pickCandidate
            cursor.ledger.adopt(pickCandidate.ledgerAfter)
            cursor.ledger.protectTool(pickId)
            nodes.addAll(pickCandidate.nodes)
        }
        nodes.add(
            GoalNode.MineNode(
                id = cursor.ledger.nextId("mine"),
                targetItemId = source.dropItemId,
                targetCount = needed,
                candidateBlocks = source.candidateBlocks,
                requiredPickaxeTier = source.minPickaxeTier,
            ),
        )
        return RouteCandidate.ok(nodes, cursor.ledger)
    }

    private fun planHuntRoute(source: CatalogMobDropSource, needed: Int, cursor: PlanCursor): RouteCandidate {
        if (!cursor.context.config.allowHunting) {
            return RouteCandidate.blocked(cursor.ledger, "Mob hunting requires COMBAT_ENTITY authorization")
        }
        val dim = cursor.context.snapshot.dimensionId
        if (dim !in source.dimensions) {
            return RouteCandidate.blocked(
                cursor.ledger,
                "${source.dropItemId} requires ${source.dimensions.joinToString()} (currently in $dim)",
            )
        }
        if (source.isHostile && !cursor.context.config.allowHostileHunting) {
            return RouteCandidate.blocked(
                cursor.ledger,
                "${source.dropItemId} requires hostile hunting (enable AllowHostileHunting)",
            )
        }
        val node = GoalNode.HuntNode(
            id = cursor.ledger.nextId("hunt"),
            mode = HuntMode.COLLECT_DROP,
            targetItemId = source.dropItemId,
            targetCount = needed,
            candidateEntityTypes = source.candidateEntities,
            preferShears = source.preferShears && cursor.context.config.preferShearsForWool,
            isHostile = source.isHostile,
            maxRadius = cursor.context.config.huntSearchRadius,
        )
        return RouteCandidate.ok(listOf(node), cursor.ledger)
    }

    private fun ensureWorkstation(type: WorkstationType, cursor: PlanCursor): RouteCandidate {
        if (type in cursor.ledger.availableWorkstations) return RouteCandidate.ok(emptyList(), cursor.ledger)
        val acquireStation = acquireItem(type.itemId, 1, cursor, isTopLevel = false)
        if (!acquireStation.feasible) return acquireStation
        cursor.ledger.adopt(acquireStation.ledgerAfter)
        val nodes = ArrayList<GoalNode>(acquireStation.nodes.size + 1)
        nodes.addAll(acquireStation.nodes)
        nodes.add(GoalNode.EnsureWorkstationNode(cursor.ledger.nextId("station"), type))
        cursor.ledger.availableWorkstations.add(type)
        return RouteCandidate.ok(nodes, cursor.ledger)
    }

    private fun chooseSmeltInputId(recipe: CatalogSmeltRecipe, needed: Int, cursor: PlanCursor): String {
        val useChests = cursor.context.config.useRememberedChests
        val bestLocal = recipe.acceptedInputs.maxByOrNull { inputId ->
            cursor.ledger.availableInInventory(inputId) + if (useChests) cursor.ledger.totalInChests(inputId) else 0
        }
        if (bestLocal != null) {
            val total = cursor.ledger.availableInInventory(bestLocal) +
                if (useChests) cursor.ledger.totalInChests(bestLocal) else 0
            if (total >= needed) return bestLocal
        }
        return recipe.inputItemId
    }

    private fun updatePickaxeTierIfTopLevel(itemId: String, ledger: MutableInventoryLedger, isTopLevel: Boolean) {
        if (!isTopLevel) return
        val tier = GoalKnowledgeCatalog.pickaxeTierOf(itemId)
        if (tier.rank > ledger.bestPickaxeTier.rank) ledger.bestPickaxeTier = tier
    }
}

private object IngredientSpecResolver {

    data class ResolvedSpec(
        val candidate: RouteCandidate,
        val usedItems: Map<String, Int>,
    )

    fun resolve(spec: CatalogIngredientSpec, needed: Int, cursor: PlanCursor): ResolvedSpec {
        val working = cursor.ledger.copy()
        val used = LinkedHashMap<String, Int>()
        val prefixNodes = ArrayList<GoalNode>()
        val remaining = deductFromStock(
            spec = spec,
            needed = needed,
            ledger = working,
            useChests = cursor.context.config.useRememberedChests,
            used = used,
            nodes = prefixNodes,
        )
        if (remaining <= 0) return ResolvedSpec(RouteCandidate.ok(prefixNodes, working), used)

        var best: RouteCandidate? = null
        var bestId: String? = null
        val failures = ArrayList<String>()
        for (candidateId in selectCandidates(spec, working, cursor.context)) {
            val trial = RoutePlanner.acquireItem(candidateId, remaining, cursor.fork(working.copy()), isTopLevel = false)
            if (trial.feasible) {
                if (best == null || trial.cost < best.cost) {
                    best = trial
                    bestId = candidateId
                }
            } else {
                trial.blockerReason?.let(failures::add)
            }
        }
        if (best == null || bestId == null) {
            val reason = RouteCostEstimator.pickBestBlockerReason(spec.label, failures)
            return ResolvedSpec(RouteCandidate.blocked(working, reason), used)
        }
        used[bestId] = (used[bestId] ?: 0) + remaining
        val combined = if (prefixNodes.isEmpty()) best.nodes else prefixNodes + best.nodes
        return ResolvedSpec(RouteCandidate.ok(combined, best.ledgerAfter), used)
    }

    private fun deductFromStock(
        spec: CatalogIngredientSpec,
        needed: Int,
        ledger: MutableInventoryLedger,
        useChests: Boolean,
        used: MutableMap<String, Int>,
        nodes: MutableList<GoalNode>,
    ): Int {
        var remaining = needed
        for (id in spec.acceptedIds) {
            if (remaining <= 0) break
            val taken = ledger.takeInventory(id, remaining, allowReservedTools = false)
            if (taken > 0) {
                used[id] = (used[id] ?: 0) + taken
                remaining -= taken
            }
        }
        if (remaining > 0 && useChests) {
            for (id in spec.acceptedIds) {
                if (remaining <= 0) break
                val taken = ledger.withdrawFromChests(id, remaining, nodes)
                if (taken > 0) {
                    used[id] = (used[id] ?: 0) + taken
                    remaining -= taken
                }
            }
        }
        return remaining
    }

    private fun selectCandidates(
        spec: CatalogIngredientSpec,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): List<String> {
        if (spec.acceptedIds.size <= 3) return spec.acceptedIds.toList()
        val chosen = LinkedHashSet<String>()
        for (id in spec.acceptedIds) {
            if (hasOwnedCraftIngredient(id, ledger, context)) chosen.add(id)
        }
        for (id in spec.acceptedIds) {
            if (id in context.blacklistedItems) continue
            val recipe = GoalKnowledgeCatalog.findCraftRecipe(id)
            val directInput = recipe?.cells?.firstOrNull { it != null }?.acceptedIds?.firstOrNull()
            if (directInput != null && directInput in context.blacklistedItems) continue
            chosen.add(id)
            if (chosen.size >= 3) break
        }
        return if (chosen.isEmpty()) listOf(spec.acceptedIds.first()) else chosen.toList()
    }

    private fun hasOwnedCraftIngredient(
        itemId: String,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): Boolean {
        val recipe = GoalKnowledgeCatalog.findCraftRecipe(itemId) ?: return false
        val firstCell = recipe.cells.firstOrNull { it != null } ?: return false
        return firstCell.acceptedIds.any { id ->
            ledger.availableInInventory(id) > 0 || (context.config.useRememberedChests && ledger.totalInChests(id) > 0)
        }
    }
}

private data class FuelResolution(
    val candidate: RouteCandidate,
    val fuelItemId: String,
    val fuelCount: Int,
)

private object FuelPlanner {
    fun requiredFuelCount(smeltCount: Int, fuelItemId: String): Int {
        val rate = GoalKnowledgeCatalog.fuelItemsPerUnit(fuelItemId)
        if (rate <= 0.0) return Int.MAX_VALUE
        return ceil(smeltCount.toDouble() / rate).toInt().coerceAtLeast(1)
    }

    fun acquireFuel(smeltCount: Int, preferredFuelId: String?, cursor: PlanCursor): FuelResolution {
        val local = tryLocalFuel(smeltCount, preferredFuelId, cursor.ledger, cursor.context)
        if (local != null) return local

        val fallbacks = buildList {
            if (preferredFuelId != null) add(GoalKnowledgeCatalog.canonicalizeItemId(preferredFuelId))
            add("minecraft:coal")
            add("minecraft:oak_planks")
        }.distinct()
        for (fuelId in fallbacks) {
            if (GoalKnowledgeCatalog.fuelItemsPerUnit(fuelId) <= 0.0) continue
            val fuelNeeded = requiredFuelCount(smeltCount, fuelId)
            val trial = RoutePlanner.acquireItem(fuelId, fuelNeeded, cursor.fork(), isTopLevel = false)
            if (trial.feasible) return FuelResolution(trial, fuelId, fuelNeeded)
        }
        return FuelResolution(
            RouteCandidate.blocked(cursor.ledger, "No feasible fuel source available for smelting $smeltCount item(s)"),
            "minecraft:coal",
            0,
        )
    }

    fun tryLocalFuel(
        smeltCount: Int,
        preferredFuelId: String?,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): FuelResolution? {
        val order = if (preferredFuelId != null) {
            listOf(GoalKnowledgeCatalog.canonicalizeItemId(preferredFuelId))
        } else {
            GoalKnowledgeCatalog.preferredFuelOrder
        }
        val fromInv = pickSufficientLocalFuel(smeltCount, order, ledger, useChests = false)
        if (fromInv != null) return fromInv
        return if (context.config.useRememberedChests) {
            pickSufficientLocalFuel(smeltCount, order, ledger, useChests = true)
        } else {
            null
        }
    }

    private fun pickSufficientLocalFuel(
        smeltCount: Int,
        order: List<String>,
        ledger: MutableInventoryLedger,
        useChests: Boolean,
    ): FuelResolution? {
        for (fuelId in order) {
            val rate = GoalKnowledgeCatalog.fuelItemsPerUnit(fuelId)
            if (rate <= 0.0) continue
            val needed = requiredFuelCount(smeltCount, fuelId)
            val available = ledger.availableInInventory(fuelId) + if (useChests) ledger.totalInChests(fuelId) else 0
            if (available < needed) continue
            val working = ledger.copy()
            val nodes = ArrayList<GoalNode>()
            val rem = needed - working.takeInventory(fuelId, needed, allowReservedTools = false)
            if (rem > 0 && useChests) working.withdrawFromChests(fuelId, rem, nodes)
            return FuelResolution(RouteCandidate.ok(nodes, working), fuelId, needed)
        }
        return null
    }
}

private object DirectSmeltPlanner {

    private val COBBLE_IDS = listOf("minecraft:cobblestone", "minecraft:cobbled_deepslate", "minecraft:blackstone")
    private val PLANK_IDS = listOf(
        "minecraft:oak_planks", "minecraft:spruce_planks", "minecraft:birch_planks",
        "minecraft:jungle_planks", "minecraft:acacia_planks", "minecraft:dark_oak_planks",
        "minecraft:mangrove_planks", "minecraft:cherry_planks", "minecraft:pale_oak_planks",
        "minecraft:crimson_planks", "minecraft:warped_planks", "minecraft:bamboo_planks",
    )

    fun plan(
        request: GoalRequest.DirectSmeltGoal,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): GoalNode {
        if (request.count <= 0) {
            return GoalNode.CompositeNode(ledger.nextId("root"), request.label, emptyList(), GoalNodeStatus.DONE)
        }
        val resolved = resolveRecipe(request)
            ?: return GoalNode.BlockedNode(
                ledger.nextId("blocked"),
                request.label,
                "No known smelting recipe for '${request.outputOverride ?: request.inputOverride ?: request.itemId}'",
            )
        return buildLocalSmeltPlan(
            request = request,
            recipe = resolved.first,
            forcedInput = resolved.second,
            ledger = ledger,
            context = context,
        )
    }

    private fun buildLocalSmeltPlan(
        request: GoalRequest.DirectSmeltGoal,
        recipe: CatalogSmeltRecipe,
        forcedInput: String?,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): GoalNode {
        val nodes = ArrayList<GoalNode>()
        val furnaceErr = ensureLocalFurnace(ledger, context.config.useRememberedChests, nodes)
        if (furnaceErr != null) return GoalNode.BlockedNode(ledger.nextId("blocked"), request.label, furnaceErr)

        val inputIds = if (forcedInput != null) listOf(forcedInput) else recipe.acceptedInputs.toList()
        val chosenInput = consumeLocalInput(
            inputIds = inputIds,
            count = request.count,
            ledger = ledger,
            useChests = context.config.useRememberedChests,
            nodes = nodes,
        )
            ?: return GoalNode.BlockedNode(
                ledger.nextId("blocked"),
                request.label,
                "Missing local input for ${request.count} x ${recipe.outputItemId} " +
                    "(need ${request.count} x ${inputIds.first()}). Use startGoal to gather materials.",
            )

        val prefFuel = request.preferredFuelId?.let(GoalKnowledgeCatalog::canonicalizeItemId)
        val fuel = FuelPlanner.tryLocalFuel(request.count, prefFuel, ledger, context)
            ?: return GoalNode.BlockedNode(
                ledger.nextId("blocked"),
                request.label,
                "Missing local fuel to smelt ${request.count} x ${recipe.outputItemId}. " +
                    "Use startGoal to gather fuel.",
            )
        ledger.adopt(fuel.candidate.ledgerAfter)
        nodes.addAll(fuel.candidate.nodes)
        nodes.add(
            GoalNode.SmeltNode(
                id = ledger.nextId("smelt"),
                inputItemId = chosenInput,
                outputItemId = recipe.outputItemId,
                outputCount = request.count,
                fuelItemId = fuel.fuelItemId,
                fuelCount = fuel.fuelCount,
            ),
        )
        return GoalNode.CompositeNode(ledger.nextId("root"), request.label, nodes, GoalNodeStatus.PENDING)
    }

    private fun resolveRecipe(request: GoalRequest.DirectSmeltGoal): Pair<CatalogSmeltRecipe, String?>? {
        val inOverride = request.inputOverride?.let(GoalKnowledgeCatalog::canonicalizeItemId)?.takeIf { it.isNotEmpty() }
        val outOverride =
            request.outputOverride?.let(GoalKnowledgeCatalog::canonicalizeItemId)?.takeIf { it.isNotEmpty() }
        return when {
            inOverride != null && outOverride != null -> {
                val r = GoalKnowledgeCatalog.findSmeltByInput(inOverride)
                if (r != null && r.outputItemId == outOverride) r to inOverride else null
            }
            outOverride != null -> GoalKnowledgeCatalog.findSmeltByOutput(outOverride)?.let { it to null }
            inOverride != null -> GoalKnowledgeCatalog.findSmeltByInput(inOverride)?.let { it to inOverride }
            else -> {
                val id = GoalKnowledgeCatalog.canonicalizeItemId(request.itemId)
                val byOut = GoalKnowledgeCatalog.findSmeltByOutput(id)
                if (byOut != null) {
                    byOut to null
                } else {
                    GoalKnowledgeCatalog.findSmeltByInput(id)?.let { it to id }
                }
            }
        }
    }

    private fun ensureLocalFurnace(
        ledger: MutableInventoryLedger,
        useChests: Boolean,
        nodes: MutableList<GoalNode>,
    ): String? {
        if (WorkstationType.FURNACE in ledger.availableWorkstations) return null
        if (takeLocalExact("minecraft:furnace", 1, ledger, useChests = useChests, nodes = nodes)) {
            nodes.add(GoalNode.EnsureWorkstationNode(ledger.nextId("station"), WorkstationType.FURNACE))
            ledger.availableWorkstations.add(WorkstationType.FURNACE)
            return null
        }
        val trial = ledger.copy()
        val trialNodes = ArrayList<GoalNode>()
        val hasTable = ensureLocalCraftingTable(trial, useChests, trialNodes)
        val cobbleUsed = consumeLocalAny(
            candidateIds = COBBLE_IDS,
            needed = 8,
            ledger = trial,
            useChests = useChests,
            nodes = trialNodes,
        )
        if (!hasTable || cobbleUsed == null) {
            return "Missing local furnace (and insufficient local cobblestone/crafting table to craft one). " +
                "Use startGoal to gather materials."
        }
        ledger.adopt(trial)
        nodes.addAll(trialNodes)
        nodes.add(
            GoalNode.CraftNode(
                id = ledger.nextId("craft"),
                outputItemId = "minecraft:furnace",
                outputCount = 1,
                recipeId = "minecraft:furnace",
                requiresCraftingTable = true,
                inputs = cobbleUsed,
            ),
        )
        nodes.add(GoalNode.EnsureWorkstationNode(ledger.nextId("station"), WorkstationType.FURNACE))
        ledger.availableWorkstations.add(WorkstationType.FURNACE)
        return null
    }

    private fun ensureLocalCraftingTable(
        ledger: MutableInventoryLedger,
        useChests: Boolean,
        nodes: MutableList<GoalNode>,
    ): Boolean {
        if (WorkstationType.CRAFTING_TABLE in ledger.availableWorkstations) return true
        if (takeLocalExact("minecraft:crafting_table", 1, ledger, useChests = useChests, nodes = nodes)) {
            nodes.add(GoalNode.EnsureWorkstationNode(ledger.nextId("station"), WorkstationType.CRAFTING_TABLE))
            ledger.availableWorkstations.add(WorkstationType.CRAFTING_TABLE)
            return true
        }
        val planksUsed = consumeLocalAny(
            candidateIds = PLANK_IDS,
            needed = 4,
            ledger = ledger,
            useChests = useChests,
            nodes = nodes,
        ) ?: return false
        nodes.add(
            GoalNode.CraftNode(
                id = ledger.nextId("craft"),
                outputItemId = "minecraft:crafting_table",
                outputCount = 1,
                recipeId = "minecraft:crafting_table",
                requiresCraftingTable = false,
                inputs = planksUsed,
            ),
        )
        nodes.add(GoalNode.EnsureWorkstationNode(ledger.nextId("station"), WorkstationType.CRAFTING_TABLE))
        ledger.availableWorkstations.add(WorkstationType.CRAFTING_TABLE)
        return true
    }

    private fun consumeLocalInput(
        inputIds: List<String>,
        count: Int,
        ledger: MutableInventoryLedger,
        useChests: Boolean,
        nodes: MutableList<GoalNode>,
    ): String? {
        for (inputId in inputIds) {
            if (takeLocalExact(inputId, count, ledger, useChests = useChests, nodes = nodes)) return inputId
        }
        return null
    }

    private fun takeLocalExact(
        itemId: String,
        count: Int,
        ledger: MutableInventoryLedger,
        useChests: Boolean,
        nodes: MutableList<GoalNode>,
    ): Boolean {
        val total = ledger.availableInInventory(itemId) + if (useChests) ledger.totalInChests(itemId) else 0
        if (total < count) return false
        val remaining = count - ledger.takeInventory(itemId, count, allowReservedTools = false)
        if (remaining > 0 && useChests) ledger.withdrawFromChests(itemId, remaining, nodes)
        return true
    }

    private fun consumeLocalAny(
        candidateIds: List<String>,
        needed: Int,
        ledger: MutableInventoryLedger,
        useChests: Boolean,
        nodes: MutableList<GoalNode>,
    ): List<ItemRequirement>? {
        val total = candidateIds.sumOf { id ->
            ledger.availableInInventory(id) + if (useChests) ledger.totalInChests(id) else 0
        }
        if (total < needed) return null
        val used = LinkedHashMap<String, Int>()
        var remaining = needed
        for (id in candidateIds) {
            if (remaining <= 0) break
            val fromInv = ledger.takeInventory(id, remaining, allowReservedTools = false)
            if (fromInv > 0) {
                used[id] = (used[id] ?: 0) + fromInv
                remaining -= fromInv
            }
            if (remaining > 0 && useChests) {
                val fromChest = ledger.withdrawFromChests(id, remaining, nodes)
                if (fromChest > 0) {
                    used[id] = (used[id] ?: 0) + fromChest
                    remaining -= fromChest
                }
            }
        }
        return used.map { (id, qty) -> ItemRequirement(id, qty) }
    }
}

private object DirectGoalPlanner {

    fun planDirectHunt(
        request: GoalRequest.DirectHuntGoal,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): GoalNode {
        if (request.count <= 0) {
            return GoalNode.CompositeNode(ledger.nextId("root"), request.label, emptyList(), GoalNodeStatus.DONE)
        }
        val dropId = request.dropItemId?.let(GoalKnowledgeCatalog::canonicalizeItemId)?.takeIf { it.isNotEmpty() }
        val entityId = request.entityTypeId?.let(GoalKnowledgeCatalog::canonicalizeItemId)?.takeIf { it.isNotEmpty() }
        return when {
            dropId != null -> buildDirectDropHunt(
                dropId = dropId,
                entityOverride = entityId,
                request = request,
                ledger = ledger,
                context = context,
            )
            entityId != null -> buildDirectKillHunt(entityId, request, ledger, context)
            else -> GoalNode.BlockedNode(
                ledger.nextId("blocked"),
                request.label,
                "DirectHuntGoal requires either entityTypeId or dropItemId",
            )
        }
    }

    fun planDirectChestWithdraw(
        request: GoalRequest.DirectChestWithdrawGoal,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): GoalNode {
        val itemId = GoalKnowledgeCatalog.canonicalizeItemId(request.itemId)
        val targetPos = Triple(request.x, request.y, request.z)
        val chest = context.snapshot.rememberedChests.firstOrNull { remembered ->
            remembered.key.dimensionId == request.dimensionId && (
                (remembered.key.x == request.x && remembered.key.y == request.y && remembered.key.z == request.z) ||
                    remembered.secondaryPos == targetPos
                )
        }
        val blockReason = validateDirectChest(chest, request, itemId, context)
        if (blockReason != null || chest == null) {
            return GoalNode.BlockedNode(
                ledger.nextId("blocked"),
                request.label,
                blockReason ?: "Container is not remembered",
            )
        }
        val node = GoalNode.WithdrawChestNode(
            id = ledger.nextId("withdraw"),
            chestPos = BlockPos(chest.key.x, chest.key.y, chest.key.z),
            dimensionId = chest.key.dimensionId,
            itemId = itemId,
            count = request.count,
            chestKey = chest.key,
        )
        return GoalNode.CompositeNode(ledger.nextId("root"), request.label, listOf(node), GoalNodeStatus.PENDING)
    }

    private fun buildDirectDropHunt(
        dropId: String,
        entityOverride: String?,
        request: GoalRequest.DirectHuntGoal,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): GoalNode {
        val source = GoalKnowledgeCatalog.findMobDropSource(dropId)
        val entities = if (entityOverride != null) listOf(entityOverride) else source?.candidateEntities
        if (entities.isNullOrEmpty()) {
            return GoalNode.BlockedNode(ledger.nextId("blocked"), request.label, "No known mob drops '$dropId'")
        }
        val dims = if (entityOverride != null) {
            GoalKnowledgeCatalog.validDimensionsForEntity(entityOverride)
        } else {
            source?.dimensions
        }
        val isHostile = if (entityOverride != null) {
            GoalKnowledgeCatalog.isHostileEntity(entityOverride)
        } else {
            source?.isHostile ?: entities.any(GoalKnowledgeCatalog::isHostileEntity)
        }
        val gateErr = checkHuntGates(dropId, dims, isHostile, context)
        if (gateErr != null) return GoalNode.BlockedNode(ledger.nextId("blocked"), request.label, gateErr)
        val node = GoalNode.HuntNode(
            id = ledger.nextId("hunt"),
            mode = HuntMode.COLLECT_DROP,
            targetItemId = dropId,
            targetCount = request.count,
            candidateEntityTypes = entities,
            preferShears = (source?.preferShears ?: false) && context.config.preferShearsForWool,
            isHostile = isHostile,
            maxRadius = request.maxRadius,
        )
        return GoalNode.CompositeNode(ledger.nextId("root"), request.label, listOf(node), GoalNodeStatus.PENDING)
    }

    private fun buildDirectKillHunt(
        entityId: String,
        request: GoalRequest.DirectHuntGoal,
        ledger: MutableInventoryLedger,
        context: PlannerContext,
    ): GoalNode {
        val dims = GoalKnowledgeCatalog.validDimensionsForEntity(entityId)
        val isHostile = GoalKnowledgeCatalog.isHostileEntity(entityId)
        val gateErr = checkHuntGates(entityId, dims, isHostile, context)
        if (gateErr != null) return GoalNode.BlockedNode(ledger.nextId("blocked"), request.label, gateErr)
        val node = GoalNode.HuntNode(
            id = ledger.nextId("hunt"),
            mode = HuntMode.KILL_COUNT,
            targetItemId = null,
            targetCount = request.count,
            candidateEntityTypes = listOf(entityId),
            preferShears = false,
            isHostile = isHostile,
            maxRadius = request.maxRadius,
        )
        return GoalNode.CompositeNode(ledger.nextId("root"), request.label, listOf(node), GoalNodeStatus.PENDING)
    }

    private fun checkHuntGates(
        subject: String,
        validDims: Set<String>?,
        isHostile: Boolean,
        context: PlannerContext,
    ): String? {
        if (!context.config.allowHunting) return "Mob hunting requires COMBAT_ENTITY authorization"
        val dim = context.snapshot.dimensionId
        if (validDims != null && dim !in validDims) {
            return "$subject requires ${validDims.joinToString()} (currently in $dim)"
        }
        if (isHostile && !context.config.allowHostileHunting) {
            return "$subject requires hostile hunting (enable AllowHostileHunting)"
        }
        return null
    }

    private fun validateDirectChest(
        chest: RememberedChest?,
        request: GoalRequest.DirectChestWithdrawGoal,
        itemId: String,
        context: PlannerContext,
    ): String? {
        if (chest == null) {
            return "Container at (${request.x}, ${request.y}, ${request.z}) in ${request.dimensionId} " +
                "is not in remembered chest memory; open it manually first."
        }
        if (request.dimensionId != context.snapshot.dimensionId) {
            return "Container is in ${request.dimensionId} (currently in ${context.snapshot.dimensionId})"
        }
        if (!chest.explicitlyAllowed || chest.key in context.snapshot.blacklistedChestKeys) {
            return "Container at (${chest.key.x}, ${chest.key.y}, ${chest.key.z}) is blacklisted or disallowed"
        }
        val available = chest.itemCounts.entries
            .filter { GoalKnowledgeCatalog.canonicalizeItemId(it.key) == itemId }
            .sumOf { it.value }
        return when {
            request.count <= 0 -> "Withdraw count must be positive"
            available < request.count ->
                "Remembered container at (${chest.key.x}, ${chest.key.y}, ${chest.key.z}) " +
                    "only has $available x $itemId (requested ${request.count})"
            else -> null
        }
    }
}
