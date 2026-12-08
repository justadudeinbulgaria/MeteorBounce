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

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneGoal
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.WorkstationType
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenExecutor
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.entity.interactBlock
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.InteractionHand
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.CraftingMenu
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.phys.BlockHitResult

class GoalCraftExecutor : GoalLeafExecutor<GoalNode.CraftNode> {

    private enum class Phase {
        APPROACHING_TABLE,
        OPENING_TABLE,
        CRAFTING,
        WAIT_RECIPE_PLACE,
        SETTLING,
    }

    private companion object {
        const val OPEN_TABLE_TIMEOUT_TICKS = 15L
        const val RECIPE_PLACE_WAIT_TICKS = 2L
        const val CRAFT_SETTLE_TICKS = 2L
    }

    private var activeNodeId: String? = null
    private var phase: Phase = Phase.CRAFTING
    private var tablePos: BlockPos? = null
    private var baselineCount: Int = 0
    private var lastGained: Int = 0
    private var startedTick: Long = 0L
    private var openClickedTick: Long? = null
    private var lastCraftTick: Long = -100L
    private var recipePlaceUntilTick: Long = 0L
    private var settleUntilTick: Long = 0L
    private var startedBaritone: Boolean = false

    override fun tick(ctx: GoalExecContext, node: GoalNode.CraftNode): LeafTickOutcome {
        val client = NullableBypass.mc()
        val player = client?.player
        val level = client?.level
        val gameMode = client?.gameMode
        if (player == null || level == null || gameMode == null) return LeafTickOutcome.Blocked("Not in world")

        val canonicalOut = GoalKnowledgeCatalog.canonicalizeItemId(node.outputItemId)
        if (activeNodeId != node.id) {
            resetState()
            activeNodeId = node.id
            baselineCount = CraftingGridDriver.countPlayerInventory(player)[canonicalOut] ?: 0
            startedTick = ctx.currentTick
            phase = if (node.requiresCraftingTable && player.containerMenu !is CraftingMenu) {
                Phase.APPROACHING_TABLE
            } else {
                Phase.CRAFTING
            }
        }
        if (ctx.currentTick - startedTick > ctx.stallTimeoutTicks) {
            return finish(player, gameMode, LeafTickOutcome.Retry("Timed out crafting ${canonicalOut.substringAfter(':')}"))
        }
        return when (phase) {
            Phase.APPROACHING_TABLE -> stepApproachTable(ctx, node, player, level)
            Phase.OPENING_TABLE -> stepOpenTable(ctx, node, player, level)
            Phase.CRAFTING -> stepCraft(ctx = ctx, node = node, player = player, gameMode = gameMode, canonicalOut = canonicalOut)
            Phase.WAIT_RECIPE_PLACE -> stepWaitRecipePlace(ctx, player, gameMode, canonicalOut)
            Phase.SETTLING -> stepSettle(ctx = ctx, node = node, player = player, gameMode = gameMode, canonicalOut = canonicalOut)
        }
    }

    override fun pauseForSurvival(ctx: GoalExecContext) {
        val client = NullableBypass.mc()
        val player = client?.player
        if (player != null) GoalContainerSupport.closeNonInventoryContainer(player, client.gameMode)
        startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
        GoalExecSupport.releaseGoalLeases()
        resetState()
    }

    override fun abort(ctx: GoalExecContext) {
        pauseForSurvival(ctx)
    }

    private fun stepApproachTable(
        ctx: GoalExecContext,
        node: GoalNode.CraftNode,
        player: LocalPlayer,
        level: ClientLevel,
    ): LeafTickOutcome {
        if (player.containerMenu is CraftingMenu) {
            startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
            phase = Phase.CRAFTING
            return LeafTickOutcome.InProgress("Crafting table open")
        }
        val pos = CraftStepSupport.resolveTablePos(ctx, level, player)
            ?: return finish(
                player,
                NullableBypass.mc()?.gameMode,
                LeafTickOutcome.Retry("No crafting table nearby for ${node.outputItemId}"),
            )
        tablePos = pos
        return if (GoalExecSupport.distanceToBlockBox(player.eyePosition, pos) > GoalExecSupport.INTERACT_DISTANCE) {
            GoalExecSupport.releaseGoalLeases()
            if (!startedBaritone) {
                startedBaritone = BaritoneService.goto(
                    goal = BaritoneGoal.Block(pos.x, pos.y, pos.z),
                    owner = GoalExecSupport.GOAL_OWNER,
                    allowSmartUpgrade = false,
                )
            }
            LeafTickOutcome.InProgress("Moving to crafting table at (${pos.x}, ${pos.y}, ${pos.z})")
        } else {
            startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
            phase = Phase.OPENING_TABLE
            openClickedTick = null
            LeafTickOutcome.InProgress("Opening crafting table")
        }
    }

    private fun stepOpenTable(
        ctx: GoalExecContext,
        node: GoalNode.CraftNode,
        player: LocalPlayer,
        level: ClientLevel,
    ): LeafTickOutcome {
        if (player.containerMenu is CraftingMenu) {
            phase = Phase.CRAFTING
            return LeafTickOutcome.InProgress("Crafting table ready")
        }
        val pos = tablePos ?: CraftStepSupport.resolveTablePos(ctx, level, player)
            ?: return finish(player, NullableBypass.mc()?.gameMode, LeafTickOutcome.Retry("Crafting table disappeared"))
        val clickedAt = openClickedTick
        return when {
            GoalExecSupport.distanceToBlockBox(player.eyePosition, pos) > GoalExecSupport.REACH_DISTANCE -> {
                GoalExecSupport.releaseGoalLeases()
                phase = Phase.APPROACHING_TABLE
                LeafTickOutcome.InProgress("Re-approaching crafting table")
            }
            !GoalExecSupport.acquireStationaryLeases(
                "open_crafting_table",
                ConflictMonitor.Resource.ROTATION,
                ConflictMonitor.Resource.INTERACTION,
            ) -> LeafTickOutcome.InProgress("Waiting for leases to open crafting table")
            clickedAt != null && ctx.currentTick - clickedAt > OPEN_TABLE_TIMEOUT_TICKS -> finish(
                player,
                NullableBypass.mc()?.gameMode,
                LeafTickOutcome.Retry("Crafting table failed to open for ${node.outputItemId}"),
            )
            clickedAt != null -> LeafTickOutcome.InProgress("Waiting for crafting table screen")
            else -> {
                if (CraftStepSupport.tryRightClickTable(ctx, player, pos)) openClickedTick = ctx.currentTick
                LeafTickOutcome.InProgress("Aiming at crafting table")
            }
        }
    }

    private fun stepCraft(
        ctx: GoalExecContext,
        node: GoalNode.CraftNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        canonicalOut: String,
    ): LeafTickOutcome {
        if (node.requiresCraftingTable && player.containerMenu !is CraftingMenu) {
            GoalExecSupport.releaseGoalLeases()
            phase = Phase.APPROACHING_TABLE
            return LeafTickOutcome.InProgress("Re-opening crafting table")
        }
        val waitReason = CraftStepSupport.checkCraftReady(
            ctx = ctx,
            node = node,
            player = player,
            gameMode = gameMode,
            lastCraftTick = lastCraftTick,
        )
        if (waitReason != null) return LeafTickOutcome.InProgress(waitReason)

        val invCounts = CraftingGridDriver.countPlayerInventory(player)
        val gained = ((invCounts[canonicalOut] ?: 0) - baselineCount).coerceAtLeast(0)
        if (gained >= node.outputCount) {
            return finish(player, gameMode, LeafTickOutcome.Completed("Crafted $gained x ${canonicalOut.substringAfter(':')}"))
        }
        val pass = CraftStepSupport.performCraftPass(
            player = player,
            gameMode = gameMode,
            canonicalOut = canonicalOut,
            needed = (node.outputCount - gained).coerceAtLeast(1),
            invCounts = invCounts,
        )
        return when (pass) {
            is CraftPassOutcome.Failed -> finish(player, gameMode, LeafTickOutcome.Retry(pass.reason))
            CraftPassOutcome.BuiltInCrafted -> {
                lastCraftTick = ctx.currentTick
                settleUntilTick = ctx.currentTick + CRAFT_SETTLE_TICKS
                phase = Phase.SETTLING
                LeafTickOutcome.InProgress("Settling crafted ${canonicalOut.substringAfter(':')}")
            }
            CraftPassOutcome.AwaitingRecipeBook -> {
                lastCraftTick = ctx.currentTick
                recipePlaceUntilTick = ctx.currentTick + RECIPE_PLACE_WAIT_TICKS
                phase = Phase.WAIT_RECIPE_PLACE
                LeafTickOutcome.InProgress("Waiting for recipe book placement of ${canonicalOut.substringAfter(':')}")
            }
        }
    }

    private fun stepWaitRecipePlace(
        ctx: GoalExecContext,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        canonicalOut: String,
    ): LeafTickOutcome {
        val menu = player.containerMenu
        if (menu !is InventoryMenu && menu !is CraftingMenu) {
            return finish(player, gameMode, LeafTickOutcome.Retry("Crafting screen closed during recipe placement"))
        }
        val resultStack = menu.slots[0].item
        if (!resultStack.isEmpty && GoalContainerSupport.itemIdOf(resultStack) == canonicalOut) {
            gameMode.handleContainerInput(menu.containerId, 0, 0, ContainerInput.QUICK_MOVE, player)
            lastCraftTick = ctx.currentTick
            settleUntilTick = ctx.currentTick + CRAFT_SETTLE_TICKS
            phase = Phase.SETTLING
            return LeafTickOutcome.InProgress("Collecting recipe-book ${canonicalOut.substringAfter(':')}")
        }
        if (ctx.currentTick >= recipePlaceUntilTick) {
            return finish(
                player,
                gameMode,
                LeafTickOutcome.Retry("Recipe-book placement yielded no result for ${canonicalOut.substringAfter(':')}"),
            )
        }
        return LeafTickOutcome.InProgress("Waiting for server recipe placement")
    }

    private fun stepSettle(
        ctx: GoalExecContext,
        node: GoalNode.CraftNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        canonicalOut: String,
    ): LeafTickOutcome {
        if (ctx.currentTick < settleUntilTick) {
            return LeafTickOutcome.InProgress("Confirming crafted ${canonicalOut.substringAfter(':')}")
        }
        val current = CraftingGridDriver.countPlayerInventory(player)[canonicalOut] ?: 0
        val gained = (current - baselineCount).coerceAtLeast(0)
        return when {
            gained >= node.outputCount -> finish(
                player,
                gameMode,
                LeafTickOutcome.Completed("Crafted $gained x ${canonicalOut.substringAfter(':')}"),
            )
            gained > lastGained -> {
                lastGained = gained
                startedTick = ctx.currentTick
                phase = Phase.CRAFTING
                LeafTickOutcome.InProgress("Crafted $gained/${node.outputCount} ${canonicalOut.substringAfter(':')}")
            }
            else -> finish(
                player,
                gameMode,
                LeafTickOutcome.Retry("Craft produced no inventory gain for ${canonicalOut.substringAfter(':')}"),
            )
        }
    }

    private fun finish(player: LocalPlayer, gameMode: MultiPlayerGameMode?, outcome: LeafTickOutcome): LeafTickOutcome {
        GoalContainerSupport.closeNonInventoryContainer(player, gameMode)
        startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
        GoalExecSupport.releaseGoalLeases()
        resetState()
        return outcome
    }

    private fun resetState() {
        activeNodeId = null
        phase = Phase.CRAFTING
        tablePos = null
        baselineCount = 0
        lastGained = 0
        startedTick = 0L
        openClickedTick = null
        lastCraftTick = -100L
        recipePlaceUntilTick = 0L
        settleUntilTick = 0L
        startedBaritone = false
    }
}

private sealed interface CraftPassOutcome {
    data object BuiltInCrafted : CraftPassOutcome
    data object AwaitingRecipeBook : CraftPassOutcome
    data class Failed(val reason: String) : CraftPassOutcome
}

private object CraftStepSupport {

    fun resolveTablePos(ctx: GoalExecContext, level: ClientLevel, player: LocalPlayer): BlockPos? {
        val nearby = WorkstationHelper.findNearbyWorkstations(level, player.blockPosition())[WorkstationType.CRAFTING_TABLE]
        if (nearby != null) return nearby
        val recorded = ctx.temporaryWorkstations[WorkstationType.CRAFTING_TABLE] ?: return null
        return recorded.takeIf { GoalContainerSupport.blockIdAt(level, it) == WorkstationType.CRAFTING_TABLE.blockId }
    }

    fun tryRightClickTable(ctx: GoalExecContext, player: LocalPlayer, pos: BlockPos): Boolean {
        val face = GoalExecSupport.pickInteractFace(player.eyePosition, pos)
        val hitVec = GoalExecSupport.faceCenter(pos, face)
        GoalExecSupport.aimAt(ctx, player, hitVec)
        val aligned = !TungstenExecutor.isAntiCheatAdaptEnabled() ||
            GoalExecSupport.aimErrorDegrees(player, hitVec) <= GoalExecSupport.DEFAULT_AIM_TOLERANCE_DEG
        if (aligned) {
            interactBlock(BlockHitResult(hitVec, face, pos, false), InteractionHand.MAIN_HAND)
        }
        return aligned
    }

    fun checkCraftReady(
        ctx: GoalExecContext,
        node: GoalNode.CraftNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        lastCraftTick: Long,
    ): String? {
        val menu = player.containerMenu
        return when {
            !node.requiresCraftingTable && menu !is InventoryMenu && menu !is CraftingMenu -> {
                GoalContainerSupport.closeNonInventoryContainer(player, gameMode)
                "Closing container before 2x2 craft"
            }
            !GoalExecSupport.acquireStationaryLeases(
                "craft_item",
                ConflictMonitor.Resource.INTERACTION,
                ConflictMonitor.Resource.HOTBAR,
            ) -> "Waiting for leases to craft"
            ctx.currentTick - lastCraftTick < GoalContainerSupport.clickPacingTicks() -> "Pacing craft click"
            else -> null
        }
    }

    fun performCraftPass(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        canonicalOut: String,
        needed: Int,
        invCounts: Map<String, Int>,
    ): CraftPassOutcome {
        val menu = player.containerMenu
        val plan = CraftingGridDriver.resolvePlan(
            itemId = canonicalOut,
            count = needed,
            hasCraftingTable = menu is CraftingMenu,
            inventoryCounts = invCounts,
        )
        if (plan.recipe != null) {
            if (!plan.canCraft) return CraftPassOutcome.Failed(plan.error ?: "Missing ingredients for $canonicalOut")
            val result = CraftingGridDriver.executeBuiltInCraft(player, gameMode, menu, plan)
            val crafted = (result["craftedCount"] as? Number)?.toInt() ?: 0
            return if (crafted > 0) {
                CraftPassOutcome.BuiltInCrafted
            } else {
                CraftPassOutcome.Failed(result["error"]?.toString() ?: "Failed to craft $canonicalOut")
            }
        }
        return when (
            val placed = CraftingGridDriver.requestRecipeBookPlacement(
                player = player,
                gameMode = gameMode,
                menu = menu,
                canonicalTarget = canonicalOut,
                count = needed,
            )
        ) {
            is CraftingGridDriver.RecipeBookPlaceOutcome.Placed -> CraftPassOutcome.AwaitingRecipeBook
            is CraftingGridDriver.RecipeBookPlaceOutcome.Failed -> CraftPassOutcome.Failed(placed.error)
        }
    }
}
