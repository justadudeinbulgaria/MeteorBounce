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

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.frankenstein.goals.GoalStartResult
import net.ccbluex.liquidbounce.frankenstein.goals.GoalTaskManager
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalPlanResult
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalRequest
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSessionState
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSource
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalStatusSnapshot
import net.ccbluex.liquidbounce.frankenstein.goals.model.ItemRequirement
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerConfig
import net.ccbluex.liquidbounce.frankenstein.goals.model.RememberedChest
import net.ccbluex.liquidbounce.frankenstein.goals.planner.ChestMemoryStore
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.core.BlockPos
import java.util.Locale

private const val DEFAULT_DIMENSION = "minecraft:overworld"
private const val DEFAULT_HUNT_RADIUS = 48
private const val MIN_HUNT_RADIUS = 4
private const val MAX_HUNT_RADIUS = 128
private const val MAX_BLUEPRINT_PREP_VOXELS = 4096

/**
 * First-class MCP tool suite for Track 3 GoalPlanner, ChestMemoryStore, smelting, and mob hunting.
 */
internal object McpGoalTools {

    init {
        wirePolicyHooks()
    }

    internal fun wirePolicyHooks() {
        GoalTaskManager.canMcpHunt = {
            McpAccessPolicy.checkScope(McpScope.COMBAT_ENTITY, toolName = "startGoal").allowed
        }
    }

    fun tools(): List<McpTool> {
        wirePolicyHooks()
        return McpGoalPlannerToolDescriptors.tools() + McpGoalDirectToolDescriptors.tools()
    }

    fun parseGoalRequest(args: JsonObject): GoalRequest =
        McpGoalRequestParser.parseGoalRequest(args)

    fun parseDirectSmeltRequest(args: JsonObject): GoalRequest.DirectSmeltGoal =
        McpGoalRequestParser.parseDirectSmeltRequest(args)

    fun parseDirectHuntRequest(args: JsonObject): GoalRequest.DirectHuntGoal =
        McpGoalRequestParser.parseDirectHuntRequest(args)

    fun readChestMemory(
        item: String? = null,
        radius: Int? = null,
        dimension: String? = null,
    ): Map<String, Any?> {
        if (radius != null) {
            require(radius > 0) { "Argument 'radius' must be positive (got $radius)" }
        }
        val nowMs = System.currentTimeMillis()
        val client = NullableBypass.mc()
        val liveDim = client?.level?.dimension()?.identifier()?.toString()
        val origin = client?.player?.blockPosition() ?: BlockPos.ZERO
        val effectiveDim = dimension?.trim()?.takeIf { it.isNotEmpty() }
            ?.let(McpGoalRequestParser::normalizeDimensionId)
            ?: liveDim
        val canonicalItem = item?.trim()?.takeIf { it.isNotEmpty() }
            ?.let(GoalKnowledgeCatalog::canonicalizeItemId)

        val matched = if (radius != null) {
            ChestMemoryStore.query(
                dimensionId = effectiveDim ?: DEFAULT_DIMENSION,
                nearX = origin.x,
                nearY = origin.y,
                nearZ = origin.z,
                maxRadius = radius,
                itemFilter = canonicalItem,
            )
        } else {
            ChestMemoryStore.snapshotAll()
                .asSequence()
                .filter { chest ->
                    chest.explicitlyAllowed && (effectiveDim == null || chest.key.dimensionId == effectiveDim)
                }
                .filter { chest -> canonicalItem == null || (chest.itemCounts[canonicalItem] ?: 0) > 0 }
                .sortedWith(
                    compareBy<RememberedChest>(
                        { chestDistSq(it, origin) },
                        { it.key.x },
                        { it.key.y },
                        { it.key.z },
                    ),
                )
                .toList()
        }

        return mapOf(
            "totalChests" to ChestMemoryStore.count(),
            "matchedCount" to matched.size,
            "dimension" to effectiveDim,
            "itemFilter" to canonicalItem,
            "radius" to radius,
            "chests" to matched.map { McpGoalSerializer.serializeRememberedChest(it, nowMs) },
        )
    }

    internal suspend fun executeStartGoal(args: JsonObject): Any {
        val request = McpGoalRequestParser.parseGoalRequest(args)
        val configOverride = McpGoalRequestParser.parseConfigOverride(args)
        return onMinecraftOrDirect {
            val dryRun = GoalTaskManager.plan(request, configOverride)
            if (dryRun.requiresHunting) {
                val combatCheck = McpAccessPolicy.checkScope(McpScope.COMBAT_ENTITY, toolName = "startGoal")
                if (!combatCheck.allowed) {
                    return@onMinecraftOrDirect McpPolicyDenialPayload(
                        combatCheck.denialMessage
                            ?: "Tool 'startGoal' requires COMBAT_ENTITY scope for plans that hunt mobs.",
                    )
                }
            }
            val result = GoalTaskManager.start(request, GoalSource.MCP, configOverride)
            McpGoalSerializer.serializeStartResult(result)
        }
    }

    internal suspend fun executeResumeGoal(): Any = onMinecraftOrDirect {
        val snap = GoalTaskManager.statusSnapshot()
        if (snap.source == GoalSource.USER && isActiveSessionState(snap.state)) {
            val refused = GoalTaskManager.resumeForCaller(caller = GoalSource.MCP)
            return@onMinecraftOrDirect McpPolicyDenialPayload(
                refused.error ?: "Cannot resume active USER-owned goal from MCP",
            )
        }
        val needsHunt = snap.plan?.requiresHunting == true ||
            (snap.request != null && GoalTaskManager.plan(snap.request).requiresHunting)
        if (needsHunt) {
            val combatCheck = McpAccessPolicy.checkScope(McpScope.COMBAT_ENTITY, toolName = "resumeGoal")
            if (!combatCheck.allowed) {
                return@onMinecraftOrDirect McpPolicyDenialPayload(
                    combatCheck.denialMessage
                        ?: "Tool 'resumeGoal' requires COMBAT_ENTITY scope to resume a hunting goal.",
                )
            }
        }
        val result = GoalTaskManager.resumeForCaller(caller = GoalSource.MCP)
        if (!result.started && result.error != null) {
            return@onMinecraftOrDirect McpPolicyDenialPayload(result.error)
        }
        McpGoalSerializer.serializeStartResult(result)
    }

    internal suspend fun executeWithdrawFromChest(args: JsonObject): Map<String, Any?> {
        val x = McpToolSupport.argInt(args, "x")
        val y = McpToolSupport.argInt(args, "y")
        val z = McpToolSupport.argInt(args, "z")
        val rawItem = McpToolSupport.argStrOpt(args, "item") ?: McpToolSupport.argStr(args, "itemId")
        val canonicalItem = GoalKnowledgeCatalog.canonicalizeItemId(rawItem)
        require(canonicalItem.isNotEmpty()) { "Argument 'item' cannot be blank" }
        val count = McpToolSupport.argIntOpt(args, "count") ?: 1
        require(count > 0) { "Argument 'count' must be positive (got $count)" }
        val requestedDim = McpToolSupport.argStrOpt(args, "dimension")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(McpGoalRequestParser::normalizeDimensionId)

        return onMinecraftOrDirect {
            val resolvedDim = requestedDim
                ?: NullableBypass.mc()?.level?.dimension()?.identifier()?.toString()
                ?: DEFAULT_DIMENSION
            val remembered = ChestMemoryStore.getAt(resolvedDim, x, y, z)
            if (remembered == null || !remembered.explicitlyAllowed) {
                return@onMinecraftOrDirect mapOf(
                    "started" to false,
                    "sessionId" to null,
                    "error" to "Container at ($x, $y, $z) has not been opened/remembered; " +
                        "refusing to open unknown SMP container",
                    "plan" to null,
                    "status" to McpGoalSerializer.serializeStatus(GoalTaskManager.statusSnapshot()),
                )
            }
            val request = GoalRequest.DirectChestWithdrawGoal(
                dimensionId = resolvedDim,
                x = x,
                y = y,
                z = z,
                itemId = canonicalItem,
                count = count,
            )
            val result = GoalTaskManager.start(request, GoalSource.MCP)
            McpGoalSerializer.serializeStartResult(result)
        }
    }
}

internal object McpGoalRequestParser {

    fun parseGoalRequest(args: JsonObject): GoalRequest {
        val hasItem = hasNonNull(args, "item", "itemId")
        val hasItems = hasNonNull(args, "items")
        val hasKit = hasNonNull(args, "kit", "kitId")
        val hasBlueprint = hasNonNull(args, "blueprintVoxels", "voxels")
        val modeCount = listOf(hasItem, hasItems, hasKit, hasBlueprint).count { it }
        require(modeCount > 0) { "Must specify one of 'item', 'items', 'kit', or 'blueprintVoxels'" }
        require(modeCount == 1) { "Specify only one of 'item', 'items', 'kit', or 'blueprintVoxels'" }
        return when {
            hasItem -> parseSingleItemGoal(args)
            hasItems -> parseCompoundGoal(args)
            hasKit -> {
                val rawKit = McpToolSupport.argStrOpt(args, "kit") ?: McpToolSupport.argStr(args, "kitId")
                val kitId = rawKit.trim()
                require(kitId.isNotEmpty()) { "Goal 'kit' cannot be blank" }
                GoalRequest.PresetKitGoal(kitId)
            }
            else -> parseBlueprintPrepGoal(args)
        }
    }

    fun parseConfigOverride(args: JsonObject): PlannerConfig? {
        val useChests = McpToolSupport.argBoolOpt(args, "useRememberedChests")
        val allowHostile = McpToolSupport.argBoolOpt(args, "allowHostileHunting")
        if (useChests == null && allowHostile == null) return null
        val base = GoalTaskManager.currentConfig()
        return base.copy(
            useRememberedChests = useChests ?: base.useRememberedChests,
            allowHostileHunting = allowHostile ?: base.allowHostileHunting,
        )
    }

    fun parseDirectSmeltRequest(args: JsonObject): GoalRequest.DirectSmeltGoal {
        val rawItem = McpToolSupport.argStrOpt(args, "item")?.trim()?.takeIf { it.isNotEmpty() }
        val rawInput = McpToolSupport.argStrOpt(args, "input")?.trim()?.takeIf { it.isNotEmpty() }
        val rawOutput = McpToolSupport.argStrOpt(args, "output")?.trim()?.takeIf { it.isNotEmpty() }
        val primaryRaw = requireNotNull(rawItem ?: rawOutput ?: rawInput) {
            "Must specify at least one of 'item', 'input', or 'output'"
        }
        val count = McpToolSupport.argIntOpt(args, "count") ?: 1
        require(count > 0) { "Argument 'count' must be positive (got $count)" }
        val fuel = McpToolSupport.argStrOpt(args, "fuel")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(GoalKnowledgeCatalog::canonicalizeItemId)
        return GoalRequest.DirectSmeltGoal(
            itemId = GoalKnowledgeCatalog.canonicalizeItemId(primaryRaw),
            inputOverride = rawInput?.let(GoalKnowledgeCatalog::canonicalizeItemId),
            outputOverride = rawOutput?.let(GoalKnowledgeCatalog::canonicalizeItemId),
            count = count,
            preferredFuelId = fuel,
        )
    }

    fun parseDirectHuntRequest(args: JsonObject): GoalRequest.DirectHuntGoal {
        val entityType = McpToolSupport.argStrOpt(args, "entityType")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(GoalKnowledgeCatalog::canonicalizeItemId)
        val dropItem = McpToolSupport.argStrOpt(args, "dropItem")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(GoalKnowledgeCatalog::canonicalizeItemId)
        require(entityType != null || dropItem != null) {
            "Must specify at least one of 'entityType' or 'dropItem'"
        }
        val count = McpToolSupport.argIntOpt(args, "count") ?: 1
        require(count > 0) { "Argument 'count' must be positive (got $count)" }
        val maxRadius = McpToolSupport.argIntOpt(args, "maxRadius") ?: DEFAULT_HUNT_RADIUS
        require(maxRadius in MIN_HUNT_RADIUS..MAX_HUNT_RADIUS) {
            "Argument 'maxRadius' must be between $MIN_HUNT_RADIUS and $MAX_HUNT_RADIUS (got $maxRadius)"
        }
        return GoalRequest.DirectHuntGoal(
            entityTypeId = entityType,
            dropItemId = dropItem,
            count = count,
            maxRadius = maxRadius,
        )
    }

    fun normalizeDimensionId(raw: String): String {
        val cleaned = raw.trim().lowercase(Locale.ENGLISH)
        return when {
            cleaned.isEmpty() -> ""
            cleaned.contains(':') -> cleaned
            cleaned == "nether" -> "minecraft:the_nether"
            cleaned == "end" -> "minecraft:the_end"
            else -> "minecraft:$cleaned"
        }
    }

    private fun parseSingleItemGoal(args: JsonObject): GoalRequest.AcquireItem {
        val rawItem = McpToolSupport.argStrOpt(args, "item") ?: McpToolSupport.argStr(args, "itemId")
        val canonical = GoalKnowledgeCatalog.canonicalizeItemId(rawItem)
        require(canonical.isNotEmpty()) { "Goal 'item' cannot be blank" }
        val count = McpToolSupport.argIntOpt(args, "count") ?: 1
        require(count > 0) { "Goal 'count' must be positive (got $count)" }
        return GoalRequest.AcquireItem(itemId = canonical, count = count)
    }

    private fun parseCompoundGoal(args: JsonObject): GoalRequest.CompoundGoal {
        val arr = requireNotNull(args.get("items")?.takeIf { it.isJsonArray }?.asJsonArray) {
            "Argument 'items' must be a JSON array"
        }
        require(!arr.isEmpty) { "Argument 'items' must contain at least one item requirement" }
        val targets = arr.mapIndexed { index, elem ->
            val obj = requireNotNull(elem.takeIf { it.isJsonObject }?.asJsonObject) {
                "Item entry at index $index must be a JSON object"
            }
            val rawItem = requireNotNull(
                McpToolSupport.argStrOpt(obj, "item") ?: McpToolSupport.argStrOpt(obj, "itemId"),
            ) { "Item entry at index $index missing string 'item'" }
            val canonical = GoalKnowledgeCatalog.canonicalizeItemId(rawItem)
            require(canonical.isNotEmpty()) { "Item entry at index $index has a blank 'item'" }
            val count = McpToolSupport.argIntOpt(obj, "count") ?: 1
            require(count > 0) { "Item entry at index $index must have positive 'count' (got $count)" }
            ItemRequirement(itemId = canonical, count = count)
        }
        val name = McpToolSupport.argStrOpt(args, "name")?.trim().orEmpty()
        return GoalRequest.CompoundGoal(name = name, targets = targets)
    }

    private fun parseBlueprintPrepGoal(args: JsonObject): GoalRequest.BlueprintPrepGoal {
        val arrElem = args.get("blueprintVoxels") ?: args.get("voxels")
        val arr = requireNotNull(arrElem?.takeIf { it.isJsonArray }?.asJsonArray) {
            "Argument 'blueprintVoxels' must be a JSON array"
        }
        require(!arr.isEmpty) { "Argument 'blueprintVoxels' must contain at least one voxel" }
        require(arr.size() <= MAX_BLUEPRINT_PREP_VOXELS) {
            "Argument 'blueprintVoxels' has ${arr.size()} entries, exceeding max $MAX_BLUEPRINT_PREP_VOXELS"
        }
        val counts = LinkedHashMap<String, Int>()
        arr.forEachIndexed { index, elem ->
            val obj = requireNotNull(elem.takeIf { it.isJsonObject }?.asJsonObject) {
                "Blueprint voxel at index $index must be a JSON object"
            }
            requireVoxelCoord(obj, "dx", "x", index)
            requireVoxelCoord(obj, "dy", "y", index)
            requireVoxelCoord(obj, "dz", "z", index)
            val rawBlock = requireNotNull(
                McpToolSupport.argStrOpt(obj, "block") ?: McpToolSupport.argStrOpt(obj, "blockId"),
            ) { "Blueprint voxel at index $index missing string 'block'" }
            val canonical = GoalKnowledgeCatalog.canonicalizeItemId(rawBlock)
            require(canonical.isNotEmpty()) { "Blueprint voxel at index $index has a blank 'block'" }
            if (canonical != "minecraft:air") {
                counts[canonical] = (counts[canonical] ?: 0) + 1
            }
        }
        require(counts.isNotEmpty()) { "Argument 'blueprintVoxels' must contain at least one non-air block" }
        val targets = counts.map { (id, qty) -> ItemRequirement(itemId = id, count = qty) }
        val name = McpToolSupport.argStrOpt(args, "name")?.trim().orEmpty()
        return GoalRequest.BlueprintPrepGoal(name = name, targets = targets)
    }

    private fun hasNonNull(args: JsonObject, vararg keys: String): Boolean =
        keys.any { key -> args.get(key)?.let { !it.isJsonNull } == true }
}

internal object McpGoalSerializer {

    fun serializePlan(plan: GoalPlanResult): Map<String, Any?> = mapOf(
        "goalLabel" to plan.request.label,
        "feasible" to plan.feasible,
        "alreadySatisfied" to plan.alreadySatisfied,
        "requiresHunting" to plan.requiresHunting,
        "summary" to plan.summaryText,
        "blockers" to plan.blockers,
        "stepCount" to plan.orderedLeafSteps.size,
        "activeLeaf" to plan.activeLeaf?.let(::serializeNode),
        "orderedSteps" to plan.orderedLeafSteps.map(::serializeNode),
        "tree" to serializeNode(plan.root),
    )

    fun serializeStartResult(result: GoalStartResult): Map<String, Any?> = mapOf(
        "started" to result.started,
        "sessionId" to result.sessionId,
        "error" to result.error,
        "plan" to result.plan?.let(::serializePlan),
        "status" to result.status?.let(::serializeStatus),
    )

    fun serializeStatus(status: GoalStatusSnapshot): Map<String, Any?> = mapOf(
        "active" to isActiveSessionState(status.state),
        "state" to status.state.name,
        "source" to status.source?.name,
        "sessionId" to status.sessionId,
        "goalLabel" to status.goalLabel,
        "activeStepLabel" to status.activeStepLabel,
        "activeStepDetail" to status.activeStepDetail,
        "completedSteps" to status.completedSteps,
        "totalSteps" to status.totalSteps,
        "survivalPauseCount" to status.survivalPauseCount,
        "replanCount" to status.replanCount,
        "temporaryWorkstations" to status.temporaryWorkstations.entries.associate { (type, pos) ->
            type.name to posMap(pos)
        },
        "lastError" to status.lastError,
        "startedAtMs" to status.startedAtMs,
        "updatedAtMs" to status.updatedAtMs,
        "orderedSteps" to status.plan?.orderedLeafSteps.orEmpty().map(::serializeNode),
    )

    fun serializeStatusSummary(status: GoalStatusSnapshot): Map<String, Any?> = mapOf(
        "active" to isActiveSessionState(status.state),
        "state" to status.state.name,
        "source" to status.source?.name,
        "sessionId" to status.sessionId,
        "goalLabel" to status.goalLabel,
        "activeStepLabel" to status.activeStepLabel,
        "activeStepDetail" to status.activeStepDetail,
        "completedSteps" to status.completedSteps,
        "totalSteps" to status.totalSteps,
        "survivalPauseCount" to status.survivalPauseCount,
        "replanCount" to status.replanCount,
        "temporaryWorkstationCount" to status.temporaryWorkstations.size,
        "lastError" to status.lastError,
        "startedAtMs" to status.startedAtMs,
        "updatedAtMs" to status.updatedAtMs,
    )

    fun serializeNode(node: GoalNode): Map<String, Any?> = when (node) {
        is GoalNode.CompositeNode -> mapOf(
            "id" to node.id,
            "type" to "COMPOSITE",
            "label" to node.label,
            "status" to node.status.name,
            "children" to node.children.map(::serializeNode),
        )
        is GoalNode.WithdrawChestNode -> mapOf(
            "id" to node.id,
            "type" to "WITHDRAW_CHEST",
            "label" to node.label,
            "status" to node.status.name,
            "dimension" to node.dimensionId,
            "position" to posMap(node.chestPos),
            "item" to node.itemId,
            "count" to node.count,
        )
        is GoalNode.CraftNode -> mapOf(
            "id" to node.id,
            "type" to "CRAFT",
            "label" to node.label,
            "status" to node.status.name,
            "outputItem" to node.outputItemId,
            "outputCount" to node.outputCount,
            "recipeId" to node.recipeId,
            "requiresCraftingTable" to node.requiresCraftingTable,
            "inputs" to node.inputs.map { mapOf("item" to it.itemId, "count" to it.count) },
        )
        is GoalNode.SmeltNode -> mapOf(
            "id" to node.id,
            "type" to "SMELT",
            "label" to node.label,
            "status" to node.status.name,
            "inputItem" to node.inputItemId,
            "outputItem" to node.outputItemId,
            "outputCount" to node.outputCount,
            "fuelItem" to node.fuelItemId,
            "fuelCount" to node.fuelCount,
        )
        else -> serializeActionLeafNode(node)
    }

    fun serializeRememberedChest(chest: RememberedChest, nowMs: Long): Map<String, Any?> = mapOf(
        "x" to chest.key.x,
        "y" to chest.key.y,
        "z" to chest.key.z,
        "position" to mapOf("x" to chest.key.x, "y" to chest.key.y, "z" to chest.key.z),
        "secondaryPos" to chest.secondaryPos?.let { (sx, sy, sz) ->
            mapOf("x" to sx, "y" to sy, "z" to sz)
        },
        "dimension" to chest.key.dimensionId,
        "blockId" to chest.blockId,
        "itemCounts" to chest.itemCounts,
        "lastSeenMs" to chest.lastSeenMs,
        "ageMs" to (nowMs - chest.lastSeenMs).coerceAtLeast(0L),
    )

    private fun serializeActionLeafNode(node: GoalNode): Map<String, Any?> = when (node) {
        is GoalNode.MineNode -> mapOf(
            "id" to node.id,
            "type" to "MINE",
            "label" to node.label,
            "status" to node.status.name,
            "targetItem" to node.targetItemId,
            "targetCount" to node.targetCount,
            "candidateBlocks" to node.candidateBlocks,
            "requiredPickaxeTier" to node.requiredPickaxeTier.name,
        )
        is GoalNode.HuntNode -> mapOf(
            "id" to node.id,
            "type" to "HUNT",
            "label" to node.label,
            "status" to node.status.name,
            "mode" to node.mode.name,
            "targetItem" to node.targetItemId,
            "targetCount" to node.targetCount,
            "candidateEntityTypes" to node.candidateEntityTypes,
            "preferShears" to node.preferShears,
            "isHostile" to node.isHostile,
            "maxRadius" to node.maxRadius,
        )
        is GoalNode.EnsureWorkstationNode -> mapOf(
            "id" to node.id,
            "type" to "ENSURE_WORKSTATION",
            "label" to node.label,
            "status" to node.status.name,
            "stationType" to node.stationType.name,
            "searchRadius" to node.searchRadius,
        )
        is GoalNode.BlockedNode -> mapOf(
            "id" to node.id,
            "type" to "BLOCKED",
            "label" to node.label,
            "status" to node.status.name,
            "reason" to node.reason,
        )
        else -> mapOf("id" to node.id, "type" to "UNKNOWN", "label" to node.label, "status" to node.status.name)
    }
}

private object McpGoalSchemas {

    fun goalRequestSchema(): JsonObject {
        val props = JsonObject().apply {
            add("item", prop("string", "Single item ID or alias to acquire (e.g. 'iron_pickaxe', 'torch')."))
            add("count", prop("integer", "Quantity for single-item goal (default 1)."))
            add("items", itemTargetsArraySchema())
            add("kit", prop("string", "Preset kit ID (starter_tools, iron_kit, diamond_kit, nether_kit)."))
            add("blueprintVoxels", blueprintVoxelsArraySchema())
            add("name", prop("string", "Optional label for compound or blueprint prep goals."))
            add("useRememberedChests", prop("boolean", "Override whether remembered opened chests may be used."))
            add("allowHostileHunting", prop("boolean", "Override whether hostile mob hunting is permitted."))
        }
        return JsonObject().apply {
            addProperty("type", "object")
            add("properties", props)
        }
    }

    private fun itemTargetsArraySchema(): JsonObject {
        val itemProps = JsonObject().apply {
            add("item", prop("string"))
            add("count", prop("integer"))
        }
        val required = JsonArray().apply { add("item") }
        return JsonObject().apply {
            addProperty("type", "array")
            addProperty("description", "Multiple item targets [{item, count}] for a compound goal.")
            add(
                "items",
                JsonObject().apply {
                    addProperty("type", "object")
                    add("properties", itemProps)
                    add("required", required)
                },
            )
        }
    }

    private fun blueprintVoxelsArraySchema(): JsonObject {
        val voxelProps = JsonObject().apply {
            add("dx", prop("integer"))
            add("dy", prop("integer"))
            add("dz", prop("integer"))
            add("block", prop("string"))
        }
        val required = JsonArray().apply {
            add("dx")
            add("dy")
            add("dz")
            add("block")
        }
        return JsonObject().apply {
            addProperty("type", "array")
            addProperty("description", "Blueprint voxel list [{dx, dy, dz, block}] to plan missing material prep.")
            add(
                "items",
                JsonObject().apply {
                    addProperty("type", "object")
                    add("properties", voxelProps)
                    add("required", required)
                },
            )
        }
    }

    private fun prop(type: String, description: String? = null): JsonObject = JsonObject().apply {
        addProperty("type", type)
        if (description != null) addProperty("description", description)
    }
}

private object McpGoalPlannerToolDescriptors {

    fun tools(): List<McpTool> = listOf(
        planGoalTool(),
        startGoalTool(),
        goalStatusTool(),
        pauseGoalTool(),
        resumeGoalTool(),
        cancelGoalTool(),
    )

    private fun planGoalTool() = McpTool(
        name = "planGoal",
        description = "Dry-run recursive GoalPlanner expansion for an item, compound items list, preset kit, " +
            "or blueprintVoxels. Returns feasibility, requiresHunting, blockers, orderedSteps, and tree.",
        inputSchema = McpGoalSchemas.goalRequestSchema(),
        requiredScopes = setOf(McpScope.OBSERVE),
        handler = { args ->
            val request = McpGoalRequestParser.parseGoalRequest(args)
            val configOverride = McpGoalRequestParser.parseConfigOverride(args)
            onMinecraftOrDirect {
                McpGoalSerializer.serializePlan(GoalTaskManager.plan(request, configOverride))
            }
        },
    )

    private fun startGoalTool() = McpTool(
        name = "startGoal",
        description = "Start an autonomous GoalPlanner session for an item, items list, preset kit, or " +
            "blueprintVoxels. Dynamically requires COMBAT_ENTITY only when the plan involves hunting mobs. " +
            "Poll progress via goalStatus.",
        inputSchema = McpGoalSchemas.goalRequestSchema(),
        requiredScopes = setOf(McpScope.NAVIGATION, McpScope.INVENTORY, McpScope.WORLD_BUILD),
        handler = { args -> McpGoalTools.executeStartGoal(args) },
    )

    private fun goalStatusTool() = McpTool(
        name = "goalStatus",
        description = "Read live GoalPlanner session status: state, source, sessionId, active step, " +
            "completedSteps/totalSteps, survivalPauseCount, replanCount, temporaryWorkstations, and orderedSteps.",
        inputSchema = McpToolSupport.schema(),
        requiredScopes = setOf(McpScope.OBSERVE),
        handler = {
            onMinecraftOrDirect {
                McpGoalSerializer.serializeStatus(GoalTaskManager.statusSnapshot())
            }
        },
    )

    private fun pauseGoalTool() = McpTool(
        name = "pauseGoal",
        description = "Pause the currently active MCP GoalPlanner session cleanly without losing progress.",
        inputSchema = McpToolSupport.schema("reason:string?"),
        requiredScopes = setOf(McpScope.NAVIGATION),
        handler = { args ->
            val reason = McpToolSupport.argStrOpt(args, "reason")?.takeIf { it.isNotBlank() } ?: "MCP pauseGoal"
            onMinecraftOrDirect {
                val result = GoalTaskManager.pauseForCaller(reason = reason, caller = GoalSource.MCP)
                if (!result.started && result.error != null) {
                    return@onMinecraftOrDirect McpPolicyDenialPayload(result.error)
                }
                McpGoalSerializer.serializeStatus(result.status ?: GoalTaskManager.statusSnapshot())
            }
        },
    )

    private fun resumeGoalTool() = McpTool(
        name = "resumeGoal",
        description = "Resume a paused MCP GoalPlanner session and re-plan from live inventory and world state.",
        inputSchema = McpToolSupport.schema(),
        requiredScopes = setOf(McpScope.NAVIGATION),
        handler = { McpGoalTools.executeResumeGoal() },
    )

    private fun cancelGoalTool() = McpTool(
        name = "cancelGoal",
        description = "Immediately cancel the active MCP GoalPlanner session and release movement/Baritone leases.",
        inputSchema = McpToolSupport.schema("reason:string?"),
        requiredScopes = setOf(McpScope.NAVIGATION),
        handler = { args ->
            val reason = McpToolSupport.argStrOpt(args, "reason")?.takeIf { it.isNotBlank() } ?: "MCP cancelGoal"
            onMinecraftOrDirect {
                val result = GoalTaskManager.cancelForCaller(reason = reason, caller = GoalSource.MCP)
                if (!result.started && result.error != null) {
                    return@onMinecraftOrDirect McpPolicyDenialPayload(result.error)
                }
                McpGoalSerializer.serializeStatus(result.status ?: GoalTaskManager.statusSnapshot())
            }
        },
    )
}

private object McpGoalDirectToolDescriptors {

    fun tools(): List<McpTool> = listOf(
        getChestMemoryTool(),
        withdrawFromChestTool(),
        smeltItemTool(),
        huntMobTool(),
    )

    private fun getChestMemoryTool() = McpTool(
        name = "getChestMemory",
        description = "Query passively remembered opened containers (chests, barrels, shulker boxes) in this " +
            "session with optional item, radius, and dimension filters.",
        inputSchema = McpToolSupport.schema("item:string?", "radius:int?", "dimension:string?"),
        requiredScopes = setOf(McpScope.OBSERVE),
        handler = { args ->
            val item = McpToolSupport.argStrOpt(args, "item")
            val radius = McpToolSupport.argIntOpt(args, "radius")
            val dimension = McpToolSupport.argStrOpt(args, "dimension")
            onMinecraftOrDirect {
                McpGoalTools.readChestMemory(item = item, radius = radius, dimension = dimension)
            }
        },
    )

    private fun withdrawFromChestTool() = McpTool(
        name = "withdrawFromChest",
        description = "Withdraw items from a previously opened/remembered container at (x, y, z). " +
            "Strictly refuses unknown/unopened SMP containers.",
        inputSchema = McpToolSupport.schema(
            "x:int",
            "y:int",
            "z:int",
            "item:string",
            "count:int?",
            "dimension:string?",
        ),
        requiredScopes = setOf(McpScope.NAVIGATION, McpScope.INVENTORY),
        handler = { args -> McpGoalTools.executeWithdrawFromChest(args) },
    )

    private fun smeltItemTool() = McpTool(
        name = "smeltItem",
        description = "Start a local furnace smelting goal for {item?, input?, output?, count?, fuel?}. " +
            "Resolves 'item' output-first (e.g. 'stone' -> cobblestone->stone; use 'input: stone' for smooth_stone).",
        inputSchema = McpToolSupport.schema("item:string?", "input:string?", "output:string?", "count:int?", "fuel:string?"),
        requiredScopes = setOf(McpScope.INVENTORY, McpScope.WORLD_BUILD, McpScope.NAVIGATION),
        handler = { args ->
            val request = McpGoalRequestParser.parseDirectSmeltRequest(args)
            onMinecraftOrDirect {
                McpGoalSerializer.serializeStartResult(GoalTaskManager.start(request, GoalSource.MCP))
            }
        },
    )

    private fun huntMobTool() = McpTool(
        name = "huntMob",
        description = "Start an anti-cheat-safe mob hunting goal by entityType (kill count) and/or dropItem " +
            "(collect drop), protecting players, baby animals, named mobs, and tamed pets.",
        inputSchema = McpToolSupport.schema("entityType:string?", "dropItem:string?", "count:int?", "maxRadius:int?"),
        requiredScopes = setOf(McpScope.COMBAT_ENTITY, McpScope.NAVIGATION),
        handler = { args ->
            val request = McpGoalRequestParser.parseDirectHuntRequest(args)
            onMinecraftOrDirect {
                McpGoalSerializer.serializeStartResult(GoalTaskManager.start(request, GoalSource.MCP))
            }
        },
    )
}

private suspend fun <T> onMinecraftOrDirect(block: () -> T): T =
    if (NullableBypass.mc() != null) {
        withContext(Dispatchers.Minecraft) { block() }
    } else {
        block()
    }

private fun posMap(pos: BlockPos): Map<String, Int> = mapOf(
    "x" to pos.x,
    "y" to pos.y,
    "z" to pos.z,
)

private fun chestDistSq(chest: RememberedChest, origin: BlockPos): Long {
    val dx = (chest.key.x - origin.x).toLong()
    val dy = (chest.key.y - origin.y).toLong()
    val dz = (chest.key.z - origin.z).toLong()
    return dx * dx + dy * dy + dz * dz
}

private fun isActiveSessionState(state: GoalSessionState): Boolean =
    state == GoalSessionState.RUNNING ||
        state == GoalSessionState.PAUSED_USER ||
        state == GoalSessionState.PAUSED_SURVIVAL ||
        state == GoalSessionState.RECLAIMING

private fun requireVoxelCoord(obj: JsonObject, primary: String, fallback: String, index: Int): Int =
    requireNotNull(McpToolSupport.argIntOpt(obj, primary) ?: McpToolSupport.argIntOpt(obj, fallback)) {
        "Blueprint voxel at index $index missing integer '$primary'"
    }
