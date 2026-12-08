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
@file:Suppress("TooManyFunctions")

package net.ccbluex.liquidbounce.integration.interop.mcp

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.frankenstein.goals.exec.CraftingGridDriver
import net.ccbluex.liquidbounce.frankenstein.goals.model.CatalogCraftRecipe
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.interactBlock
import net.ccbluex.liquidbounce.utils.entity.interactBlockLikeVanilla
import net.ccbluex.liquidbounce.utils.entity.interactEntity
import net.ccbluex.liquidbounce.utils.entity.interactEntityLikeVanilla
import net.ccbluex.liquidbounce.utils.entity.useItem as performUseItem
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.InteractionResult
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.CraftingMenu
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.EntityHitResult
import net.minecraft.world.phys.Vec3
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

/**
 * Facade for Survival play, inventory/container control, crafting, combat, and block placement.
 */
internal object McpSurvivalActions {

    internal const val MAX_VANILLA_REACH = 4.5
    private const val MAX_CHAT_LENGTH = 256
    private const val MAX_HOLD_TICKS = 200
    private const val HOTBAR_SIZE = 9

    enum class BlockFace(val stepX: Int, val stepY: Int, val stepZ: Int) {
        DOWN(0, -1, 0),
        UP(0, 1, 0),
        NORTH(0, 0, -1),
        SOUTH(0, 0, 1),
        WEST(-1, 0, 0),
        EAST(1, 0, 0);

        val opposite: BlockFace
            get() = when (this) {
                DOWN -> UP
                UP -> DOWN
                NORTH -> SOUTH
                SOUTH -> NORTH
                WEST -> EAST
                EAST -> WEST
            }

        fun toDirection(): Direction = when (this) {
            DOWN -> Direction.DOWN
            UP -> Direction.UP
            NORTH -> Direction.NORTH
            SOUTH -> Direction.SOUTH
            WEST -> Direction.WEST
            EAST -> Direction.EAST
        }

        companion object {
            fun parse(raw: String): BlockFace = entries.firstOrNull {
                it.name.equals(raw.trim(), ignoreCase = true)
            } ?: throw IllegalArgumentException(
                "Invalid face '$raw' (expected DOWN, UP, NORTH, SOUTH, WEST, or EAST)",
            )
        }
    }

    data class SupportFaceResult(
        val supportX: Int,
        val supportY: Int,
        val supportZ: Int,
        val clickFace: BlockFace,
    )

    data class CraftingPlan(
        val canCraft: Boolean,
        val outputItemId: String,
        val batches: Int,
        val outputCount: Int,
        val requiresCraftingTable: Boolean,
        val recipe: CatalogCraftRecipe? = null,
        val missing: List<Map<String, Any?>> = emptyList(),
        val error: String? = null,
    )

    fun validatePlainChatMessage(raw: String): String {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "Chat message cannot be blank" }
        require(!trimmed.startsWith("/") && !trimmed.startsWith(".")) {
            "Plain chat message cannot start with '/' or '.' (use runCommand with COMMANDS scope)"
        }
        require(trimmed.length <= MAX_CHAT_LENGTH) {
            "Chat message exceeds maximum length of $MAX_CHAT_LENGTH characters"
        }
        require(trimmed.none { it == '\n' || it == '\r' || it == '\u00a7' }) {
            "Chat message contains disallowed control characters"
        }
        return trimmed
    }

    fun sendChat(raw: String): Map<String, Any?> {
        val clean = validatePlainChatMessage(raw)
        val player = mc.player ?: error("Not in world")
        player.connection.sendChat(clean)
        return mapOf("sent" to true, "message" to clean)
    }

    fun findSupportFace(
        targetX: Int,
        targetY: Int,
        targetZ: Int,
        isSolidSupport: (x: Int, y: Int, z: Int) -> Boolean,
    ): SupportFaceResult? = McpWorldInteraction.findSupportFace(targetX, targetY, targetZ, isSolidSupport)

    fun resolveCraftingPlan(
        targetItemId: String,
        requestedCount: Int,
        isCraftingTableOpen: Boolean,
        inventoryCounts: Map<String, Int>,
    ): CraftingPlan = McpInventoryCrafting.resolveCraftingPlan(
        targetItemId,
        requestedCount,
        isCraftingTableOpen,
        inventoryCounts,
    )

    fun selectHotbarSlot(slot: Int?, itemId: String?): Map<String, Any?> =
        McpInventoryCrafting.selectHotbarSlot(slot, itemId, exactOnly = false)

    internal fun trySelectHotbarItem(itemId: String, exactOnly: Boolean = true): Boolean =
        McpInventoryCrafting.trySelectHotbarItem(itemId, exactOnly)

    internal fun matchesItemQuery(itemId: String, query: String, exactOnly: Boolean = false): Boolean =
        McpInventoryCrafting.matchesItemQuery(itemId, query, exactOnly)

    internal fun findBestInventorySlot(
        slotItemIds: List<String?>,
        selectedSlot: Int,
        query: String,
        exactOnly: Boolean = false,
    ): Int? = McpInventoryCrafting.findBestInventorySlot(slotItemIds, selectedSlot, query, exactOnly)

    fun clickContainerSlot(
        slotId: Int,
        button: Int,
        action: String,
        containerId: Int?,
    ): Map<String, Any?> = McpInventoryCrafting.clickContainerSlot(slotId, button, action, containerId)

    fun craftItem(itemId: String, count: Int): Map<String, Any?> =
        McpInventoryCrafting.craftItem(itemId, count)

    fun lookAt(x: Double?, y: Double?, z: Double?, entityId: Int?): Map<String, Any?> =
        McpWorldInteraction.lookAt(x, y, z, entityId)

    suspend fun useItem(hand: String, holdTicks: Int): Map<String, Any?> {
        require(holdTicks >= 0) { "holdTicks must be >= 0 (got $holdTicks)" }
        val interactionHand = McpWorldInteraction.parseHand(hand)
        val boundedHold = holdTicks.coerceAtMost(MAX_HOLD_TICKS)

        val startInfo = withContext(Dispatchers.Minecraft) {
            val player = mc.player ?: error("Not in world")
            val stackBefore = player.getItemInHand(interactionHand).copy()
            val foodBefore = player.foodData.foodLevel
            val result = performUseItem(interactionHand)
            val succeeded = result is InteractionResult.Success
            val holdDeferred = if (succeeded && boundedHold > 0) {
                McpBlueprintBuilder.beginUseHoldOnMinecraftThread(boundedHold)
            } else {
                null
            }
            UseStartSnapshot(
                itemId = McpInventoryCrafting.itemIdOf(stackBefore),
                countBefore = stackBefore.count,
                foodBefore = foodBefore,
                result = result,
                succeeded = succeeded,
                holdDeferred = holdDeferred,
            )
        }
        if (!startInfo.succeeded || boundedHold == 0) {
            return mapOf(
                "used" to startInfo.succeeded,
                "hand" to interactionHand.name,
                "item" to startInfo.itemId,
                "result" to startInfo.result.toString(),
                "heldTicks" to 0,
            )
        }
        val heldTicks = McpBlueprintBuilder.awaitUseHold(requireNotNull(startInfo.holdDeferred), boundedHold)
        return withContext(Dispatchers.Minecraft) {
            val player = mc.player
            val afterStack = player?.getItemInHand(interactionHand) ?: ItemStack.EMPTY
            val foodAfter = player?.foodData?.foodLevel ?: startInfo.foodBefore
            val consumed = afterStack.count < startInfo.countBefore ||
                McpInventoryCrafting.itemIdOf(afterStack) != startInfo.itemId ||
                foodAfter > startInfo.foodBefore
            mapOf(
                "used" to true,
                "hand" to interactionHand.name,
                "item" to startInfo.itemId,
                "result" to startInfo.result.toString(),
                "heldTicks" to heldTicks,
                "consumed" to consumed,
                "foodLevel" to foodAfter,
                "countRemaining" to afterStack.count,
            )
        }
    }

    fun attackEntity(entityId: Int): Map<String, Any?> = McpWorldInteraction.attackEntity(entityId)

    fun interactEntity(entityId: Int, hand: String): Map<String, Any?> =
        McpWorldInteraction.interactEntity(entityId, hand)

    fun interactBlock(x: Int, y: Int, z: Int, face: String?, hand: String): Map<String, Any?> =
        McpWorldInteraction.interactBlock(x, y, z, face, hand)

    internal data class PlacementPlan(
        val pos: BlockPos,
        val support: SupportFaceResult,
        val hitResult: BlockHitResult,
        val targetYaw: Float,
        val targetPitch: Float,
        val heldItemBlockId: String,
        val needsRotationSync: Boolean,
        val shouldSneak: Boolean,
    )

    internal fun resolveItemIdForBlockQuery(query: String): String =
        McpWorldInteraction.resolveItemIdForBlockQuery(query)

    internal fun placedBlockMatchesRequested(
        placedBlockId: String,
        requestedId: String,
        heldItemBlockId: String? = null,
    ): Boolean = McpWorldInteraction.placedBlockMatchesRequested(placedBlockId, requestedId, heldItemBlockId)

    internal fun computePlacementRotationForFacing(
        blockId: String,
        desiredFacing: BlockFace,
    ): Pair<Float, Float> = McpWorldInteraction.computePlacementRotationForFacing(blockId, desiredFacing)

    internal fun isDirectionalBlock(blockId: String): Boolean = McpWorldInteraction.isDirectionalBlock(blockId)

    @Suppress("LongParameterList")
    suspend fun placeBlock(
        x: Int,
        y: Int,
        z: Int,
        blockId: String?,
        face: String?,
        autoSelect: Boolean,
        facing: String? = null,
        sneak: Boolean? = null,
    ): Map<String, Any?> = McpWorldInteraction.placeBlock(x, y, z, blockId, face, autoSelect, facing, sneak)

    @Suppress("LongParameterList")
    internal fun preparePlacement(
        x: Int,
        y: Int,
        z: Int,
        blockId: String?,
        face: String?,
        autoSelect: Boolean,
        facing: String? = null,
        sneak: Boolean? = null,
    ): PlacementPlan = McpWorldInteraction.preparePlacement(x, y, z, blockId, face, autoSelect, facing, sneak)

    internal fun checkPlaceBlockPolicyAfterSync(
        snap: McpPolicySnapshot,
        sameWorld: Boolean,
        selfDestructed: Boolean = SelfDestruct.isDestructed,
    ): String? = McpWorldInteraction.checkPlaceBlockPolicyAfterSync(snap, sameWorld, selfDestructed)

    internal fun executePreparedInteraction(plan: PlacementPlan): InteractionResult? =
        McpWorldInteraction.executePreparedInteraction(plan)

    internal fun computeLookRotation(
        fromX: Double,
        fromEyeY: Double,
        fromZ: Double,
        toX: Double,
        toY: Double,
        toZ: Double,
    ): Pair<Float, Float> = McpWorldInteraction.computeLookRotation(fromX, fromEyeY, fromZ, toX, toY, toZ)

    internal fun applyPlayerLook(player: LocalPlayer, yaw: Float, pitch: Float) =
        McpWorldInteraction.applyPlayerLook(player, yaw, pitch)

    internal fun distanceToBlockBox(eye: Vec3, bx: Int, by: Int, bz: Int): Double =
        McpWorldInteraction.distanceToBlockBox(eye, bx, by, bz)

    internal fun pickFacingDirection(eye: Vec3, bx: Int, by: Int, bz: Int): BlockFace =
        McpWorldInteraction.pickFacingDirection(eye, bx, by, bz)

    internal fun selectBestHotbarTool(player: LocalPlayer, state: BlockState): Int {
        var bestSlot = player.inventory.selectedSlot
        var bestSpeed = player.inventory.getItem(bestSlot).getDestroySpeed(state)
        for (slot in 0 until HOTBAR_SIZE) {
            val speed = player.inventory.getItem(slot).getDestroySpeed(state)
            if (speed > bestSpeed) {
                bestSpeed = speed
                bestSlot = slot
            }
        }
        if (bestSlot != player.inventory.selectedSlot) {
            McpInventoryCrafting.applyHotbarSelection(player, bestSlot)
        }
        return bestSlot
    }

    private data class UseStartSnapshot(
        val itemId: String,
        val countBefore: Int,
        val foodBefore: Int,
        val result: InteractionResult,
        val succeeded: Boolean,
        val holdDeferred: CompletableDeferred<Int>?,
    )
}

@Suppress("TooManyFunctions")
private object McpWorldInteraction {

    private const val ROTATION_SYNC_TICKS = 2
    private const val PLACE_SETTLE_TICKS = 1

    private val BLOCK_TO_ITEM_ALIASES = mapOf(
        "minecraft:redstone_wire" to "minecraft:redstone",
        "minecraft:tripwire" to "minecraft:string",
        "minecraft:wall_torch" to "minecraft:torch",
        "minecraft:redstone_wall_torch" to "minecraft:redstone_torch",
        "minecraft:soul_wall_torch" to "minecraft:soul_torch",
        "minecraft:copper_wall_torch" to "minecraft:copper_torch",
        "minecraft:wheat" to "minecraft:wheat_seeds",
        "minecraft:carrots" to "minecraft:carrot",
        "minecraft:potatoes" to "minecraft:potato",
        "minecraft:beetroots" to "minecraft:beetroot_seeds",
        "minecraft:cocoa" to "minecraft:cocoa_beans",
        "minecraft:pumpkin_stem" to "minecraft:pumpkin_seeds",
        "minecraft:melon_stem" to "minecraft:melon_seeds",
        "minecraft:sweet_berry_bush" to "minecraft:sweet_berries",
        "minecraft:cave_vines" to "minecraft:glow_berries",
    )

    private val OPPOSITE_AXIS_BLOCKS = setOf(
        "piston", "sticky_piston", "dispenser", "dropper", "crafter", "barrel",
    )

    private val SIGNAL_DIRECTION_BLOCKS = setOf("repeater", "comparator")

    private val DIRECTIONAL_EXACT_BLOCKS = setOf(
        "piston", "sticky_piston", "observer", "dispenser", "dropper", "crafter",
        "repeater", "comparator", "hopper", "lever", "chest", "trapped_chest",
        "ender_chest", "furnace", "blast_furnace", "smoker", "lectern", "stonecutter",
        "barrel", "loom", "anvil", "chipped_anvil", "damaged_anvil", "grindstone",
        "bell", "calibrated_sculk_sensor", "chiseled_bookshelf", "decorated_pot",
        "carved_pumpkin", "jack_o_lantern", "bee_nest", "beehive", "end_portal_frame",
        "shulker_box",
    )

    private val DIRECTIONAL_SUFFIXES = listOf(
        "_stairs", "_trapdoor", "_door", "_fence_gate", "_button", "_sign",
        "_hanging_sign", "_banner", "_shulker_box", "_glazed_terracotta", "_bed",
        "_anvil", "_head", "_skull",
    )

    private val INTERACTIVE_EXACT_BLOCKS = setOf(
        "hopper", "chest", "trapped_chest", "ender_chest", "dispenser", "dropper",
        "furnace", "blast_furnace", "smoker", "crafting_table", "repeater",
        "comparator", "lever", "crafter", "barrel", "shulker_box", "anvil",
        "chipped_anvil", "damaged_anvil", "enchanting_table", "brewing_stand",
        "beacon", "loom", "cartography_table", "grindstone", "smithing_table",
        "stonecutter", "lectern", "note_block", "jukebox", "bell",
        "chiseled_bookshelf", "decorated_pot",
    )

    private val INTERACTIVE_SUFFIXES = listOf(
        "_shulker_box", "_door", "_trapdoor", "_fence_gate", "_button",
        "_sign", "_hanging_sign", "_bed",
    )

    private val SUPPORT_SEARCH_ORDER = listOf(
        McpSurvivalActions.BlockFace.DOWN,
        McpSurvivalActions.BlockFace.NORTH,
        McpSurvivalActions.BlockFace.SOUTH,
        McpSurvivalActions.BlockFace.WEST,
        McpSurvivalActions.BlockFace.EAST,
        McpSurvivalActions.BlockFace.UP,
    )

    fun findSupportFace(
        targetX: Int,
        targetY: Int,
        targetZ: Int,
        isSolidSupport: (Int, Int, Int) -> Boolean,
    ): McpSurvivalActions.SupportFaceResult? {
        for (offsetDir in SUPPORT_SEARCH_ORDER) {
            val sx = targetX + offsetDir.stepX
            val sy = targetY + offsetDir.stepY
            val sz = targetZ + offsetDir.stepZ
            if (isSolidSupport(sx, sy, sz)) {
                return McpSurvivalActions.SupportFaceResult(sx, sy, sz, offsetDir.opposite)
            }
        }
        return null
    }

    fun lookAt(x: Double?, y: Double?, z: Double?, entityId: Int?): Map<String, Any?> {
        val player = mc.player ?: error("Not in world")
        val level = mc.level ?: error("Not in world")
        val (tx, ty, tz) = if (entityId != null) {
            val entity = level.getEntity(entityId) ?: error("Entity $entityId not found")
            Triple(entity.x, entity.eyeY, entity.z)
        } else {
            require(x != null && y != null && z != null) { "Must specify either (x, y, z) or entityId" }
            require(x.isFinite() && y.isFinite() && z.isFinite()) { "Target coordinates must be finite" }
            Triple(x, y, z)
        }
        val (yaw, pitch) = computeLookRotation(player.x, player.eyeY, player.z, tx, ty, tz)
        applyPlayerLook(player, yaw, pitch)
        return mapOf("success" to true, "yaw" to yaw, "pitch" to pitch, "target" to mapOf("x" to tx, "y" to ty, "z" to tz))
    }

    fun attackEntity(entityId: Int): Map<String, Any?> {
        val level = mc.level ?: error("Not in world")
        val player = mc.player ?: error("Not in world")
        val gameMode = mc.gameMode ?: error("Not in world")
        val entity = level.getEntity(entityId) ?: error("Entity $entityId not found")
        require(entity !== player) { "Cannot attack self" }

        val dist = distanceToEntityBox(player, entity)
        require(dist <= McpSurvivalActions.MAX_VANILLA_REACH) {
            "Entity $entityId is out of reach (${formatDist(dist)}m > ${McpSurvivalActions.MAX_VANILLA_REACH}m)"
        }
        lookAt(x = null, y = null, z = null, entityId = entityId)
        gameMode.attack(player, entity)
        player.swing(InteractionHand.MAIN_HAND)

        return buildMap {
            put("success", true)
            put("entityId", entityId)
            put("entityType", BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString())
            put("name", entity.name.string)
            put("distance", dist)
            put("isAlive", entity.isAlive)
            if (entity is LivingEntity) {
                put("health", entity.health)
                put("maxHealth", entity.maxHealth)
            }
        }
    }

    fun interactEntity(entityId: Int, hand: String): Map<String, Any?> {
        val interactionHand = parseHand(hand)
        val level = mc.level ?: error("Not in world")
        val player = mc.player ?: error("Not in world")
        val entity = level.getEntity(entityId) ?: error("Entity $entityId not found")
        val dist = distanceToEntityBox(player, entity)
        require(dist <= McpSurvivalActions.MAX_VANILLA_REACH) {
            "Entity $entityId is out of reach (${formatDist(dist)}m > ${McpSurvivalActions.MAX_VANILLA_REACH}m)"
        }
        lookAt(x = null, y = null, z = null, entityId = entityId)
        val hitResult = EntityHitResult(entity, Vec3(entity.x, entity.eyeY, entity.z))
        val result = if (interactionHand == InteractionHand.MAIN_HAND) {
            interactEntityLikeVanilla(entity, hitResult)
        } else {
            interactEntity(entity, hitResult, InteractionHand.OFF_HAND)?.takeIf { it is InteractionResult.Success }
        }
        return mapOf(
            "success" to (result != null),
            "entityId" to entityId,
            "entityType" to BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString(),
            "hand" to interactionHand.name,
            "distance" to dist,
            "result" to result?.toString(),
        )
    }

    fun interactBlock(x: Int, y: Int, z: Int, face: String?, hand: String): Map<String, Any?> {
        val interactionHand = parseHand(hand)
        val level = mc.level ?: error("Not in world")
        val player = mc.player ?: error("Not in world")
        val pos = BlockPos(x, y, z)
        val dist = distanceToBlockBox(player.eyePosition, x, y, z)
        require(dist <= McpSurvivalActions.MAX_VANILLA_REACH) {
            "Block ($x, $y, $z) is out of reach (${formatDist(dist)}m > ${McpSurvivalActions.MAX_VANILLA_REACH}m)"
        }
        val state = level.getBlockState(pos)
        if (state.isAir) error("Cannot interact with air at ($x, $y, $z)")

        val clickFace = face?.let { McpSurvivalActions.BlockFace.parse(it) }
            ?: pickFacingDirection(player.eyePosition, x, y, z)
        val hitVec = faceCenter(x, y, z, clickFace)
        lookAt(hitVec.x, hitVec.y, hitVec.z, null)

        val hitResult = BlockHitResult(hitVec, clickFace.toDirection(), pos, false)
        val outcome = if (interactionHand == InteractionHand.MAIN_HAND) {
            interactBlockLikeVanilla(hitResult)
        } else {
            interactBlock(hitResult, InteractionHand.OFF_HAND)
        }
        val succeeded = when (outcome) {
            is net.ccbluex.liquidbounce.utils.entity.StrictInteractionResult -> outcome.result is InteractionResult.Success
            is InteractionResult -> outcome is InteractionResult.Success
            else -> false
        }
        return mapOf(
            "success" to succeeded,
            "x" to x,
            "y" to y,
            "z" to z,
            "face" to clickFace.name,
            "hand" to interactionHand.name,
            "blockId" to BuiltInRegistries.BLOCK.getKey(state.block).toString(),
            "result" to outcome?.toString(),
        )
    }

    fun resolveItemIdForBlockQuery(query: String): String {
        val canonical = canonicalId(query)
        if (canonical.isEmpty()) return ""
        BLOCK_TO_ITEM_ALIASES[canonical]?.let { return it }
        if (canonical.startsWith("minecraft:") && canonical.contains("_wall_")) {
            return canonical.replace("_wall_", "_")
        }
        return canonical
    }

    fun placedBlockMatchesRequested(
        placedBlockId: String,
        requestedId: String,
        heldItemBlockId: String? = null,
    ): Boolean {
        val placed = canonicalId(placedBlockId)
        val requested = canonicalId(requestedId)
        if (placed.isEmpty() || requested.isEmpty()) return false
        if (placed == requested) return true
        val heldBlock = heldItemBlockId?.let(::canonicalId)?.takeIf { it.isNotEmpty() && it != "minecraft:air" }
        if (heldBlock != null && placed == heldBlock) return true
        return resolveItemIdForBlockQuery(placed) == resolveItemIdForBlockQuery(requested)
    }

    fun computePlacementRotationForFacing(
        blockId: String,
        desiredFacing: McpSurvivalActions.BlockFace,
    ): Pair<Float, Float> {
        val canonical = canonicalId(blockId)
        val short = canonical.removePrefix("minecraft:")
        return when {
            short in OPPOSITE_AXIS_BLOCKS -> lookRotationForDirection(desiredFacing.opposite)
            short == "observer" -> lookRotationForDirection(desiredFacing)
            short in SIGNAL_DIRECTION_BLOCKS -> {
                requireHorizontalFacing(canonical, desiredFacing)
                lookRotationForDirection(desiredFacing)
            }
            else -> {
                requireHorizontalFacing(canonical, desiredFacing)
                lookRotationForDirection(desiredFacing.opposite)
            }
        }
    }

    fun isDirectionalBlock(blockId: String): Boolean {
        val short = canonicalId(blockId).removePrefix("minecraft:")
        return short.isNotEmpty() && (short in DIRECTIONAL_EXACT_BLOCKS || DIRECTIONAL_SUFFIXES.any { short.endsWith(it) })
    }

    fun isInteractiveBlock(blockId: String): Boolean {
        val short = canonicalId(blockId).removePrefix("minecraft:")
        return short.isNotEmpty() && (short in INTERACTIVE_EXACT_BLOCKS || INTERACTIVE_SUFFIXES.any { short.endsWith(it) })
    }

    private fun requireHorizontalFacing(canonicalBlockId: String, facing: McpSurvivalActions.BlockFace) {
        require(facing != McpSurvivalActions.BlockFace.UP && facing != McpSurvivalActions.BlockFace.DOWN) {
            "Block '$canonicalBlockId' only supports horizontal facing (NORTH, SOUTH, EAST, WEST), got ${facing.name}"
        }
    }

    private fun lookRotationForDirection(dir: McpSurvivalActions.BlockFace): Pair<Float, Float> = when (dir) {
        McpSurvivalActions.BlockFace.NORTH -> 180f to 0f
        McpSurvivalActions.BlockFace.SOUTH -> 0f to 0f
        McpSurvivalActions.BlockFace.EAST -> -90f to 0f
        McpSurvivalActions.BlockFace.WEST -> 90f to 0f
        McpSurvivalActions.BlockFace.UP -> 0f to -90f
        McpSurvivalActions.BlockFace.DOWN -> 0f to 90f
    }

    private fun canonicalId(raw: String): String {
        val trimmed = raw.trim().lowercase(Locale.ENGLISH)
        if (trimmed.isEmpty()) return ""
        return if (trimmed.contains(':')) trimmed else "minecraft:$trimmed"
    }

    @Suppress("LongParameterList")
    suspend fun placeBlock(
        x: Int,
        y: Int,
        z: Int,
        blockId: String?,
        face: String?,
        autoSelect: Boolean,
        facing: String?,
        sneak: Boolean?,
    ): Map<String, Any?> {
        var engagedSneak = false
        try {
            val (plan, initialLevel) = withContext(Dispatchers.Minecraft) {
                val level = mc.level ?: error("Not in world")
                val prepared = preparePlacement(x, y, z, blockId, face, autoSelect, facing, sneak)
                val player = mc.player ?: error("Not in world")
                applyPlayerLook(player, prepared.targetYaw, prepared.targetPitch)
                if (prepared.shouldSneak) {
                    McpBlueprintBuilder.beginSneakHold(player)
                    engagedSneak = true
                }
                prepared to level
            }
            if (plan.needsRotationSync || engagedSneak) {
                McpBlueprintBuilder.awaitClientTicks(ROTATION_SYNC_TICKS) {
                    mc.player?.let { player ->
                        applyPlayerLook(player, plan.targetYaw, plan.targetPitch)
                        if (engagedSneak) player.isShiftKeyDown = true
                    }
                }
            }
            val interaction = withContext(Dispatchers.Minecraft) {
                verifyPlaceBlockStillPermitted(initialLevel)
                val outcome = executePreparedInteraction(plan)
                if (engagedSneak) {
                    McpBlueprintBuilder.releaseSneakHold(mc.player)
                    engagedSneak = false
                }
                outcome
            }
            if (interaction is InteractionResult.Success) {
                McpBlueprintBuilder.awaitClientTicks(PLACE_SETTLE_TICKS)
            }
            return withContext(Dispatchers.Minecraft) {
                readPlacementResult(plan, interaction, blockId)
            }
        } finally {
            if (engagedSneak) {
                McpBlueprintBuilder.releaseSneakHoldSafe()
            }
        }
    }

    @Suppress("LongParameterList")
    fun preparePlacement(
        x: Int,
        y: Int,
        z: Int,
        blockId: String?,
        face: String?,
        autoSelect: Boolean,
        facing: String?,
        sneak: Boolean?,
    ): McpSurvivalActions.PlacementPlan {
        val level = mc.level ?: error("Not in world")
        val player = mc.player ?: error("Not in world")
        val pos = BlockPos(x, y, z)
        val desiredFacing = facing?.takeIf { it.isNotBlank() }?.let(McpSurvivalActions.BlockFace::parse)

        val dist = distanceToBlockBox(player.eyePosition, x, y, z)
        require(dist <= McpSurvivalActions.MAX_VANILLA_REACH) {
            "Target block ($x, $y, $z) is out of reach (${formatDist(dist)}m > ${McpSurvivalActions.MAX_VANILLA_REACH}m)"
        }
        val currentState = level.getBlockState(pos)
        if (!currentState.canBeReplaced()) {
            error("Target ($x, $y, $z) is not replaceable (${BuiltInRegistries.BLOCK.getKey(currentState.block)})")
        }
        val box = player.boundingBox
        if (McpBlueprintBuilder.isSelfIntersectingBlock(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, x, y, z)) {
            error("Cannot place block at ($x, $y, $z): intersects player bounding box")
        }
        val support = resolveSupport(x, y, z, face) { sx, sy, sz ->
            val st = level.getBlockState(BlockPos(sx, sy, sz))
            !st.isAir && st.fluidState.isEmpty && !st.canBeReplaced()
        }
        ensurePlaceBlockHeld(player, blockId, autoSelect)

        val held = player.mainHandItem
        val heldItemBlockId = BuiltInRegistries.BLOCK.getKey(Block.byItem(held.item)).toString()
        val heldItemId = McpInventoryCrafting.itemIdOf(held)
        val effectiveBlockId = blockId?.takeIf { it.isNotBlank() } ?: heldItemBlockId

        val supportPos = BlockPos(support.supportX, support.supportY, support.supportZ)
        val supportBlockId = BuiltInRegistries.BLOCK.getKey(level.getBlockState(supportPos).block).toString()
        val hitVec = faceCenter(support.supportX, support.supportY, support.supportZ, support.clickFace)
        val (targetYaw, targetPitch) = if (desiredFacing != null) {
            computePlacementRotationForFacing(effectiveBlockId, desiredFacing)
        } else {
            computeLookRotation(player.x, player.eyeY, player.z, hitVec.x, hitVec.y, hitVec.z)
        }
        val shouldSneak = sneak ?: isInteractiveBlock(supportBlockId)
        val needsRotationSync = desiredFacing != null ||
            isDirectionalBlock(effectiveBlockId) ||
            isDirectionalBlock(heldItemBlockId) ||
            isDirectionalBlock(heldItemId)

        return McpSurvivalActions.PlacementPlan(
            pos = pos,
            support = support,
            hitResult = BlockHitResult(hitVec, support.clickFace.toDirection(), supportPos, false),
            targetYaw = targetYaw,
            targetPitch = targetPitch,
            heldItemBlockId = heldItemBlockId,
            needsRotationSync = needsRotationSync,
            shouldSneak = shouldSneak,
        )
    }

    internal fun checkPlaceBlockPolicyAfterSync(
        snap: McpPolicySnapshot,
        sameWorld: Boolean,
        selfDestructed: Boolean,
    ): String? = when {
        selfDestructed -> "Client self-destructed during placement sync; placement aborted"
        !sameWorld -> "World changed during placement sync; placement aborted"
        !snap.enabledByLaunchFlag || snap.tier == McpTier.DISABLED -> "MCP disabled during placement sync; placement aborted"
        snap.paused -> "MCP paused during placement sync; placement aborted"
        snap.scopes[McpScope.WORLD_BUILD] != true -> "WORLD_BUILD scope revoked during placement sync; placement aborted"
        else -> null
    }

    private fun verifyPlaceBlockStillPermitted(initialLevel: ClientLevel) {
        val denial = checkPlaceBlockPolicyAfterSync(
            snap = McpAccessPolicy.snapshot(),
            sameWorld = mc.level === initialLevel,
            selfDestructed = SelfDestruct.isDestructed,
        )
        if (denial != null) {
            error(denial)
        }
    }

    fun executePreparedInteraction(plan: McpSurvivalActions.PlacementPlan): InteractionResult? {
        val player = mc.player ?: error("Not in world")
        applyPlayerLook(player, plan.targetYaw, plan.targetPitch)
        if (plan.shouldSneak) player.isShiftKeyDown = true
        return interactBlockLikeVanilla(plan.hitResult)?.result
    }

    private fun readPlacementResult(
        plan: McpSurvivalActions.PlacementPlan,
        interaction: InteractionResult?,
        requestedBlockId: String?,
    ): Map<String, Any?> {
        val level = mc.level ?: error("Not in world")
        val newState = level.getBlockState(plan.pos)
        val placedId = BuiltInRegistries.BLOCK.getKey(newState.block).toString()
        val properties = newState.properties.associate { prop ->
            prop.name to newState.getValue(prop).toString()
        }
        val matchesRequested = requestedBlockId.isNullOrBlank() ||
            placedBlockMatchesRequested(placedId, requestedBlockId, plan.heldItemBlockId)
        return mapOf(
            "placed" to (!newState.isAir && matchesRequested && interaction is InteractionResult.Success),
            "x" to plan.pos.x,
            "y" to plan.pos.y,
            "z" to plan.pos.z,
            "blockId" to placedId,
            "properties" to properties,
            "supportPos" to mapOf("x" to plan.support.supportX, "y" to plan.support.supportY, "z" to plan.support.supportZ),
            "face" to plan.support.clickFace.name,
            "result" to interaction?.toString(),
        )
    }

    private fun ensurePlaceBlockHeld(player: LocalPlayer, blockId: String?, autoSelect: Boolean) {
        if (!blockId.isNullOrBlank()) {
            val itemQuery = resolveItemIdForBlockQuery(blockId)
            if (autoSelect) {
                McpInventoryCrafting.selectHotbarSlot(slot = null, itemId = itemQuery, exactOnly = true)
            } else {
                val heldId = McpInventoryCrafting.itemIdOf(player.mainHandItem)
                if (!McpInventoryCrafting.matchesItemQuery(heldId, itemQuery, exactOnly = true)) {
                    error("Not holding '$itemQuery' (requested '$blockId', holding '$heldId') and autoSelect is false")
                }
            }
        }
        val held = player.mainHandItem
        if (held.isEmpty || held.item !is BlockItem) {
            error("Main hand item '${McpInventoryCrafting.itemIdOf(held)}' is not a placeable block")
        }
    }

    private fun resolveSupport(
        x: Int,
        y: Int,
        z: Int,
        face: String?,
        isSolidSupport: (Int, Int, Int) -> Boolean,
    ): McpSurvivalActions.SupportFaceResult {
        if (face.isNullOrBlank()) {
            return findSupportFace(x, y, z, isSolidSupport)
                ?: error("No solid adjacent support block around ($x, $y, $z)")
        }
        val clickFace = McpSurvivalActions.BlockFace.parse(face)
        val offsetDir = clickFace.opposite
        val sx = x + offsetDir.stepX
        val sy = y + offsetDir.stepY
        val sz = z + offsetDir.stepZ
        if (!isSolidSupport(sx, sy, sz)) {
            error("No solid support block at ($sx, $sy, $sz) for placement face ${clickFace.name}")
        }
        return McpSurvivalActions.SupportFaceResult(sx, sy, sz, clickFace)
    }

    fun parseHand(raw: String): InteractionHand = when (raw.trim().uppercase(Locale.ENGLISH)) {
        "", "MAIN_HAND", "MAIN" -> InteractionHand.MAIN_HAND
        "OFF_HAND", "OFFHAND", "OFF" -> InteractionHand.OFF_HAND
        else -> throw IllegalArgumentException("Invalid hand '$raw' (expected MAIN_HAND or OFF_HAND)")
    }

    fun computeLookRotation(
        fromX: Double,
        fromEyeY: Double,
        fromZ: Double,
        toX: Double,
        toY: Double,
        toZ: Double,
    ): Pair<Float, Float> {
        val dx = toX - fromX
        val dy = toY - fromEyeY
        val dz = toZ - fromZ
        val horiz = hypot(dx, dz).coerceAtLeast(1e-6)
        val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        val pitch = (-Math.toDegrees(atan2(dy, horiz))).toFloat().coerceIn(-90f, 90f)
        return yaw to pitch
    }

    fun applyPlayerLook(player: LocalPlayer, yaw: Float, pitch: Float) {
        RotationManager.reset(preserveServerRotation = true)
        player.yRot = yaw
        player.xRot = pitch
        player.yHeadRot = yaw
        player.yBodyRot = yaw
        player.connection.send(ServerboundMovePlayerPacket.Rot(yaw, pitch, player.onGround(), false))
    }

    fun distanceToBlockBox(eye: Vec3, bx: Int, by: Int, bz: Int): Double {
        val cx = eye.x.coerceIn(bx.toDouble(), bx + 1.0)
        val cy = eye.y.coerceIn(by.toDouble(), by + 1.0)
        val cz = eye.z.coerceIn(bz.toDouble(), bz + 1.0)
        return eye.distanceTo(Vec3(cx, cy, cz))
    }

    fun pickFacingDirection(eye: Vec3, bx: Int, by: Int, bz: Int): McpSurvivalActions.BlockFace {
        val dx = eye.x - (bx + 0.5)
        val dy = eye.y - (by + 0.5)
        val dz = eye.z - (bz + 0.5)
        val ax = abs(dx)
        val ay = abs(dy)
        val az = abs(dz)
        return when {
            ay >= ax && ay >= az -> if (dy >= 0.0) McpSurvivalActions.BlockFace.UP else McpSurvivalActions.BlockFace.DOWN
            ax >= ay && ax >= az -> if (dx >= 0.0) McpSurvivalActions.BlockFace.EAST else McpSurvivalActions.BlockFace.WEST
            else -> if (dz >= 0.0) McpSurvivalActions.BlockFace.SOUTH else McpSurvivalActions.BlockFace.NORTH
        }
    }

    private fun distanceToEntityBox(player: LocalPlayer, entity: Entity): Double {
        val eye = player.eyePosition
        val box: AABB = entity.boundingBox
        val cx = eye.x.coerceIn(box.minX, box.maxX)
        val cy = eye.y.coerceIn(box.minY, box.maxY)
        val cz = eye.z.coerceIn(box.minZ, box.maxZ)
        return eye.distanceTo(Vec3(cx, cy, cz))
    }

    private fun faceCenter(bx: Int, by: Int, bz: Int, face: McpSurvivalActions.BlockFace): Vec3 = Vec3(
        bx + 0.5 + face.stepX * 0.5,
        by + 0.5 + face.stepY * 0.5,
        bz + 0.5 + face.stepZ * 0.5,
    )

    private fun formatDist(dist: Double): String = String.format(Locale.ENGLISH, "%.2f", dist)
}

@Suppress("TooManyFunctions")
private object McpInventoryCrafting {

    private const val HOTBAR_SIZE = 9
    private const val MAIN_INV_SIZE = 36

    fun resolveCraftingPlan(
        targetItemId: String,
        requestedCount: Int,
        isCraftingTableOpen: Boolean,
        inventoryCounts: Map<String, Int>,
    ): McpSurvivalActions.CraftingPlan {
        val gridPlan = CraftingGridDriver.resolvePlan(
            itemId = targetItemId,
            count = requestedCount,
            hasCraftingTable = isCraftingTableOpen,
            inventoryCounts = inventoryCounts,
        )
        return McpSurvivalActions.CraftingPlan(
            canCraft = gridPlan.canCraft,
            outputItemId = gridPlan.outputItemId,
            batches = gridPlan.batches,
            outputCount = gridPlan.outputCount,
            requiresCraftingTable = gridPlan.requiresCraftingTable,
            recipe = gridPlan.recipe,
            missing = gridPlan.missing,
            error = gridPlan.error,
        )
    }

    fun selectHotbarSlot(slot: Int?, itemId: String?, exactOnly: Boolean = false): Map<String, Any?> {
        require(slot != null || !itemId.isNullOrBlank()) { "Must provide either 'slot' (0..8) or 'itemId'" }
        val player = mc.player ?: error("Not in world")
        val gameMode = mc.gameMode ?: error("Not in world")
        if (slot != null) require(slot in 0 until HOTBAR_SIZE) { "Hotbar slot must be between 0 and 8" }

        if (itemId.isNullOrBlank()) {
            val targetSlot = slot!!
            applyHotbarSelection(player, targetSlot)
            val stack = player.inventory.getItem(targetSlot)
            return mapOf("selectedSlot" to targetSlot, "item" to itemIdOf(stack), "count" to stack.count, "swappedFromSlot" to null)
        }
        val query = itemId.trim().lowercase(Locale.ENGLISH)
        return selectItemIntoHotbar(player, gameMode, query, preferredTargetSlot = slot, exactOnly = exactOnly)
            ?: error("Item matching '$itemId' not found in hotbar or inventory")
    }

    fun trySelectHotbarItem(itemId: String, exactOnly: Boolean = true): Boolean {
        val player = mc.player ?: return false
        val gameMode = mc.gameMode ?: return false
        val query = itemId.trim().lowercase(Locale.ENGLISH)
        return query.isNotEmpty() &&
            selectItemIntoHotbar(player, gameMode, query, preferredTargetSlot = null, exactOnly = exactOnly) != null
    }

    fun clickContainerSlot(slotId: Int, button: Int, action: String, containerId: Int?): Map<String, Any?> {
        val inputType = ContainerInput.entries.firstOrNull { it.name.equals(action.trim(), ignoreCase = true) }
            ?: throw IllegalArgumentException("Invalid container action '$action' (expected ${ContainerInput.entries.joinToString()})")
        val player = mc.player ?: error("Not in world")
        val gameMode = mc.gameMode ?: error("Not in world")
        val menu = player.containerMenu
        val cid = containerId ?: menu.containerId
        require(cid == menu.containerId) { "Container id $cid does not match open menu containerId ${menu.containerId}" }
        require(slotId == AbstractContainerMenu.SLOT_CLICKED_OUTSIDE || slotId in 0 until menu.slots.size) {
            "Slot $slotId out of range (valid: 0..${menu.slots.size - 1} or ${AbstractContainerMenu.SLOT_CLICKED_OUTSIDE})"
        }
        gameMode.handleContainerInput(cid, slotId, button, inputType, player)
        val afterStack = if (slotId in 0 until menu.slots.size) menu.slots[slotId].item else ItemStack.EMPTY
        return mapOf(
            "success" to true,
            "containerId" to cid,
            "slotId" to slotId,
            "button" to button,
            "action" to inputType.name,
            "slotItem" to itemIdOf(afterStack),
            "slotCount" to afterStack.count,
            "carriedItem" to itemIdOf(menu.carried),
            "carriedCount" to menu.carried.count,
        )
    }

    fun craftItem(itemId: String, count: Int): Map<String, Any?> {
        require(count > 0) { "Craft count must be positive (got $count)" }
        val player = mc.player ?: error("Not in world")
        val gameMode = mc.gameMode ?: error("Not in world")
        val menu = player.containerMenu
        val canonicalTarget = GoalKnowledgeCatalog.canonicalizeItemId(itemId)
        if (menu !is InventoryMenu && menu !is CraftingMenu) {
            return mapOf(
                "craftedCount" to 0,
                "outputItem" to canonicalTarget,
                "missing" to emptyList<Map<String, Any?>>(),
                "error" to "Cannot craft while non-crafting container '${menu::class.simpleName}' is open",
            )
        }
        val plan = CraftingGridDriver.resolvePlan(
            itemId = itemId,
            count = count,
            hasCraftingTable = menu is CraftingMenu,
            inventoryCounts = CraftingGridDriver.countPlayerInventory(player),
        )
        if (plan.recipe != null) {
            return if (!plan.canCraft) {
                buildMap {
                    put("craftedCount", 0)
                    put("outputItem", plan.outputItemId)
                    put("requiresCraftingTable", plan.requiresCraftingTable)
                    put("missing", plan.missing)
                    plan.error?.let { put("error", it) }
                }
            } else {
                CraftingGridDriver.executeBuiltInCraft(player, gameMode, menu, plan)
            }
        }
        return CraftingGridDriver.tryRecipeBookFallback(
            player = player,
            gameMode = gameMode,
            menu = menu,
            canonicalTarget = canonicalTarget,
            count = count,
        )
    }

    fun applyHotbarSelection(player: LocalPlayer, hotbarSlot: Int) {
        if (player.inventory.selectedSlot != hotbarSlot) {
            player.inventory.selectedSlot = hotbarSlot
            player.connection.send(ServerboundSetCarriedItemPacket(hotbarSlot))
        }
    }

    fun itemIdOf(stack: ItemStack): String = BuiltInRegistries.ITEM.getKey(stack.item).toString()

    fun matchesItemQuery(itemId: String, query: String, exactOnly: Boolean = false): Boolean {
        val normItem = itemId.trim().lowercase(Locale.ENGLISH)
        val normQuery = query.trim().lowercase(Locale.ENGLISH)
        if (normQuery.isEmpty()) return false
        val shortItem = normItem.removePrefix("minecraft:")
        val shortQuery = normQuery.removePrefix("minecraft:")
        if (normItem == normQuery || shortItem == shortQuery) return true
        return !exactOnly && normItem.contains(normQuery)
    }

    fun findBestInventorySlot(
        slotItemIds: List<String?>,
        selectedSlot: Int,
        query: String,
        exactOnly: Boolean = false,
    ): Int? {
        val hotbarLimit = min(HOTBAR_SIZE, slotItemIds.size)
        val hotbarExact = findMatchingSlotInRange(0 until hotbarLimit, slotItemIds, query, selectedSlot, exactOnly = true)
        if (hotbarExact != null) return hotbarExact
        val mainExact = findMatchingSlotInRange(hotbarLimit until slotItemIds.size, slotItemIds, query, null, exactOnly = true)
        if (mainExact != null || exactOnly) return mainExact
        return findMatchingSlotInRange(0 until hotbarLimit, slotItemIds, query, selectedSlot, exactOnly = false)
            ?: findMatchingSlotInRange(hotbarLimit until slotItemIds.size, slotItemIds, query, null, exactOnly = false)
    }

    private fun selectItemIntoHotbar(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        query: String,
        preferredTargetSlot: Int?,
        exactOnly: Boolean,
    ): Map<String, Any?>? {
        val inv = player.inventory
        val slotIds = List(MAIN_INV_SIZE) { idx ->
            val st = inv.getItem(idx)
            if (st.isEmpty) null else itemIdOf(st)
        }
        val prefer = preferredTargetSlot ?: inv.selectedSlot
        val matchedSlot = findBestInventorySlot(slotIds, prefer, query, exactOnly) ?: return null

        if (matchedSlot in 0 until HOTBAR_SIZE && (preferredTargetSlot == null || preferredTargetSlot == matchedSlot)) {
            applyHotbarSelection(player, matchedSlot)
            val stack = inv.getItem(matchedSlot)
            return mapOf("selectedSlot" to matchedSlot, "item" to itemIdOf(stack), "count" to stack.count, "swappedFromSlot" to null)
        }
        val targetHotbar = preferredTargetSlot
            ?: (if (inv.getItem(inv.selectedSlot).isEmpty) inv.selectedSlot else null)
            ?: (0 until HOTBAR_SIZE).firstOrNull { inv.getItem(it).isEmpty }
            ?: inv.selectedSlot
        val menu = player.containerMenu
        val menuSlot = menu.slots.firstOrNull { it.container === inv && it.containerSlot == matchedSlot }
            ?: error("Inventory slot $matchedSlot is inaccessible in current container")
        gameMode.handleContainerInput(menu.containerId, menuSlot.index, targetHotbar, ContainerInput.SWAP, player)
        applyHotbarSelection(player, targetHotbar)
        val movedStack = inv.getItem(targetHotbar)
        return mapOf("selectedSlot" to targetHotbar, "item" to itemIdOf(movedStack), "count" to movedStack.count, "swappedFromSlot" to matchedSlot)
    }

    private fun findMatchingSlotInRange(
        range: IntRange,
        slotItemIds: List<String?>,
        query: String,
        preferSlot: Int?,
        exactOnly: Boolean,
    ): Int? {
        if (range.isEmpty()) return null
        if (preferSlot != null && preferSlot in range) {
            val id = slotItemIds[preferSlot]
            if (id != null && matchesItemQuery(id, query, exactOnly)) return preferSlot
        }
        for (slot in range) {
            val id = slotItemIds[slot] ?: continue
            if (matchesItemQuery(id, query, exactOnly)) return slot
        }
        return null
    }
}
