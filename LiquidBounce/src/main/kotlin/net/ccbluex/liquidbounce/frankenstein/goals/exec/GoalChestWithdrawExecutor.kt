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
import net.ccbluex.liquidbounce.frankenstein.goals.planner.ChestMemoryStore
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenExecutor
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.interactBlock
import net.ccbluex.liquidbounce.utils.inventory.typeOrNull
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.InteractionHand
import net.minecraft.world.inventory.AbstractContainerMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.MenuType
import net.minecraft.world.item.ItemStack
import net.minecraft.world.level.block.BarrelBlock
import net.minecraft.world.level.block.ChestBlock
import net.minecraft.world.level.block.EnderChestBlock
import net.minecraft.world.level.block.ShulkerBoxBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.ChestType
import net.minecraft.world.phys.BlockHitResult

class GoalChestWithdrawExecutor : GoalLeafExecutor<GoalNode.WithdrawChestNode> {

    private enum class Phase {
        APPROACHING,
        OPENING,
        WAIT_SYNC,
        WITHDRAWING,
    }

    private companion object {
        const val OPEN_TIMEOUT_TICKS = 20L
        const val SYNC_SETTLE_TICKS = 2L
    }

    private var activeNodeId: String? = null
    private var phase: Phase = Phase.APPROACHING
    private var baselineCount: Int = 0
    private var startedTick: Long = 0L
    private var openClickedTick: Long? = null
    private var syncUntilTick: Long = 0L
    private var lastClickTick: Long = -100L
    private var startedBaritone: Boolean = false
    private val splitTransfer = ChestSplitTransfer()

    override fun tick(ctx: GoalExecContext, node: GoalNode.WithdrawChestNode): LeafTickOutcome {
        val client = NullableBypass.mc()
        val player = client?.player
        val level = client?.level
        val gameMode = client?.gameMode
        if (player == null || level == null || gameMode == null) return LeafTickOutcome.Blocked("Not in world")

        val canonicalItem = GoalKnowledgeCatalog.canonicalizeItemId(node.itemId)
        if (activeNodeId != node.id) {
            resetState()
            activeNodeId = node.id
            baselineCount = CraftingGridDriver.countPlayerInventory(player)[canonicalItem] ?: 0
            startedTick = ctx.currentTick
            phase = Phase.APPROACHING
            GoalContainerSupport.closeNonInventoryContainer(player, gameMode)
        }
        val precheck = ChestScreenSupport.validateTarget(level, node, ctx, startedTick)
        if (precheck != null) return finish(player, gameMode, precheck)

        return when (phase) {
            Phase.APPROACHING -> stepApproach(node, player, gameMode)
            Phase.OPENING -> stepOpen(ctx, node, player, gameMode)
            Phase.WAIT_SYNC -> stepWaitSync(ctx, node, player, level)
            Phase.WITHDRAWING -> stepWithdraw(
                ctx = ctx,
                node = node,
                player = player,
                level = level,
                gameMode = gameMode,
                canonicalItem = canonicalItem,
            )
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

    private fun stepApproach(
        node: GoalNode.WithdrawChestNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
    ): LeafTickOutcome {
        GoalContainerSupport.closeNonInventoryContainer(player, gameMode)
        val dist = GoalExecSupport.distanceToBlockBox(player.eyePosition, node.chestPos)
        if (dist <= GoalExecSupport.INTERACT_DISTANCE) {
            startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
            openClickedTick = null
            phase = Phase.OPENING
            return LeafTickOutcome.InProgress("Opening remembered chest")
        }
        if (startedBaritone && BaritoneService.didCalcFailRecently()) {
            return finish(
                player,
                gameMode,
                LeafTickOutcome.Retry(
                    "Chest unreachable at (${node.chestPos.x}, ${node.chestPos.y}, ${node.chestPos.z})",
                    blacklistChest = node.chestKey,
                ),
            )
        }
        GoalExecSupport.releaseGoalLeases()
        if (!startedBaritone) {
            startedBaritone = BaritoneService.goto(
                goal = BaritoneGoal.Block(node.chestPos.x, node.chestPos.y, node.chestPos.z),
                owner = GoalExecSupport.GOAL_OWNER,
                allowSmartUpgrade = false,
            )
        }
        return LeafTickOutcome.InProgress(
            "Walking to remembered chest at (${node.chestPos.x}, ${node.chestPos.y}, ${node.chestPos.z})",
        )
    }

    private fun stepOpen(
        ctx: GoalExecContext,
        node: GoalNode.WithdrawChestNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
    ): LeafTickOutcome {
        val clickedAt = openClickedTick
        val trackableOpen = ChestScreenSupport.extractTrackableScreen(mc.gui.screen()) != null
        if (clickedAt != null && trackableOpen) {
            syncUntilTick = ctx.currentTick + SYNC_SETTLE_TICKS
            phase = Phase.WAIT_SYNC
            return LeafTickOutcome.InProgress("Waiting for chest contents")
        }
        return when {
            clickedAt == null && trackableOpen -> {
                GoalContainerSupport.closeNonInventoryContainer(player, gameMode)
                LeafTickOutcome.InProgress("Closing unrelated open container")
            }
            GoalExecSupport.distanceToBlockBox(player.eyePosition, node.chestPos) > GoalExecSupport.REACH_DISTANCE -> {
                GoalExecSupport.releaseGoalLeases()
                openClickedTick = null
                phase = Phase.APPROACHING
                LeafTickOutcome.InProgress("Re-approaching chest")
            }
            !GoalExecSupport.acquireStationaryLeases(
                "open_chest",
                ConflictMonitor.Resource.ROTATION,
                ConflictMonitor.Resource.INTERACTION,
            ) -> LeafTickOutcome.InProgress("Waiting for leases to open chest")
            clickedAt != null && ctx.currentTick - clickedAt > OPEN_TIMEOUT_TICKS -> finish(
                player,
                gameMode,
                LeafTickOutcome.Retry("Chest inaccessible", blacklistChest = node.chestKey),
            )
            clickedAt != null -> LeafTickOutcome.InProgress("Waiting for chest screen")
            else -> {
                if (ChestScreenSupport.tryRightClickChest(ctx, player, node.chestPos)) openClickedTick = ctx.currentTick
                LeafTickOutcome.InProgress("Aiming at remembered chest")
            }
        }
    }

    private fun stepWaitSync(
        ctx: GoalExecContext,
        node: GoalNode.WithdrawChestNode,
        player: LocalPlayer,
        level: ClientLevel,
    ): LeafTickOutcome {
        val screen = ChestScreenSupport.extractTrackableScreen(mc.gui.screen())
            ?: return finish(
                player,
                mc.gameMode,
                LeafTickOutcome.Retry("Chest closed before sync", blacklistChest = node.chestKey),
            )
        if (ctx.currentTick < syncUntilTick) {
            return LeafTickOutcome.InProgress("Syncing chest slots")
        }
        ChestScreenSupport.syncLiveMenuToMemory(level, node, player, screen.menu)
        phase = Phase.WITHDRAWING
        return LeafTickOutcome.InProgress("Withdrawing ${node.itemId.substringAfter(':')}")
    }

    @Suppress("LongParameterList")
    private fun stepWithdraw(
        ctx: GoalExecContext,
        node: GoalNode.WithdrawChestNode,
        player: LocalPlayer,
        level: ClientLevel,
        gameMode: MultiPlayerGameMode,
        canonicalItem: String,
    ): LeafTickOutcome {
        val screen = ChestScreenSupport.extractTrackableScreen(mc.gui.screen())
            ?: return finish(
                player,
                gameMode,
                LeafTickOutcome.Retry("Chest closed mid-withdrawal", blacklistChest = node.chestKey),
            )
        val menu = screen.menu
        val gained = ((CraftingGridDriver.countPlayerInventory(player)[canonicalItem] ?: 0) - baselineCount).coerceAtLeast(0)
        val remaining = (node.count - gained).coerceAtLeast(0)
        val waiting = when {
            !GoalExecSupport.acquireStationaryLeases("chest_withdraw", ConflictMonitor.Resource.INTERACTION) ->
                LeafTickOutcome.InProgress("Waiting for lease to withdraw")
            remaining <= 0 && !splitTransfer.isActive() && menu.carried.isEmpty -> {
                ChestScreenSupport.syncLiveMenuToMemory(level, node, player, menu)
                finish(
                    player,
                    gameMode,
                    LeafTickOutcome.Completed("Withdrew $gained x ${canonicalItem.substringAfter(':')}"),
                )
            }
            ctx.currentTick - lastClickTick < GoalContainerSupport.clickPacingTicks() ->
                LeafTickOutcome.InProgress("Pacing chest withdrawal")
            else -> null
        }
        if (waiting != null) return waiting
        val stepOutcome = splitTransfer.executeStep(
            player = player,
            gameMode = gameMode,
            menu = menu,
            canonicalItem = canonicalItem,
            remainingNeeded = remaining,
        )
        return handleWithdrawStep(
            ctx = ctx,
            node = node,
            player = player,
            level = level,
            gameMode = gameMode,
            menu = menu,
            canonicalItem = canonicalItem,
            gained = gained,
            stepOutcome = stepOutcome,
        )
    }

    @Suppress("LongParameterList")
    private fun handleWithdrawStep(
        ctx: GoalExecContext,
        node: GoalNode.WithdrawChestNode,
        player: LocalPlayer,
        level: ClientLevel,
        gameMode: MultiPlayerGameMode,
        menu: AbstractContainerMenu,
        canonicalItem: String,
        gained: Int,
        stepOutcome: WithdrawStepResult,
    ): LeafTickOutcome = when (stepOutcome) {
        is WithdrawStepResult.Clicked -> {
            lastClickTick = ctx.currentTick
            LeafTickOutcome.InProgress(stepOutcome.detail)
        }
        WithdrawStepResult.EmptyInChest -> {
            ChestScreenSupport.syncLiveMenuToMemory(level, node, player, menu)
            val shortName = canonicalItem.substringAfter(':')
            finish(
                player,
                gameMode,
                LeafTickOutcome.Retry("Chest had $gained/${node.count} x $shortName", blacklistChest = node.chestKey),
            )
        }
        WithdrawStepResult.InventoryFull -> {
            ChestScreenSupport.syncLiveMenuToMemory(level, node, player, menu)
            finish(
                player,
                gameMode,
                LeafTickOutcome.Blocked("Inventory full while withdrawing ${canonicalItem.substringAfter(':')}"),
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
        phase = Phase.APPROACHING
        baselineCount = 0
        startedTick = 0L
        openClickedTick = null
        syncUntilTick = 0L
        lastClickTick = -100L
        startedBaritone = false
        splitTransfer.clear()
    }
}

private sealed interface WithdrawStepResult {
    data class Clicked(val detail: String) : WithdrawStepResult
    data object EmptyInChest : WithdrawStepResult
    data object InventoryFull : WithdrawStepResult
}

private class ChestSplitTransfer {
    private var sourceChestSlot: Int = -1
    private var destPlayerSlot: Int = -1
    private var remainingToPlace: Int = 0

    fun isActive(): Boolean = sourceChestSlot >= 0

    fun clear() {
        sourceChestSlot = -1
        destPlayerSlot = -1
        remainingToPlace = 0
    }

    @Suppress("LongParameterList")
    fun executeStep(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractContainerMenu,
        canonicalItem: String,
        remainingNeeded: Int,
    ): WithdrawStepResult {
        if (isActive()) return continueSplit(player, gameMode, menu)
        if (!menu.carried.isEmpty) {
            GoalContainerSupport.returnCarriedItem(player, gameMode, menu)
            return WithdrawStepResult.Clicked("Clearing cursor in chest")
        }
        val chestSlot = menu.slots.firstOrNull { slot ->
            slot.container !== player.inventory &&
                !slot.item.isEmpty &&
                GoalContainerSupport.itemIdOf(slot.item) == canonicalItem
        }
        val targetPlayerSlot = chestSlot?.let { findPlayerDestinationSlot(player, menu, it.item) }
        return when {
            chestSlot == null -> WithdrawStepResult.EmptyInChest
            targetPlayerSlot == null -> WithdrawStepResult.InventoryFull
            chestSlot.item.count <= remainingNeeded -> {
                gameMode.handleContainerInput(menu.containerId, chestSlot.index, 0, ContainerInput.QUICK_MOVE, player)
                WithdrawStepResult.Clicked("Withdrawing ${canonicalItem.substringAfter(':')}")
            }
            else -> {
                sourceChestSlot = chestSlot.index
                destPlayerSlot = targetPlayerSlot
                remainingToPlace = remainingNeeded
                gameMode.handleContainerInput(menu.containerId, sourceChestSlot, 0, ContainerInput.PICKUP, player)
                WithdrawStepResult.Clicked("Splitting ${canonicalItem.substringAfter(':')} stack")
            }
        }
    }

    private fun continueSplit(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractContainerMenu,
    ): WithdrawStepResult {
        if (menu.carried.isEmpty) {
            clear()
            return WithdrawStepResult.Clicked("Finished chest stack split")
        }
        if (remainingToPlace <= 0) {
            gameMode.handleContainerInput(menu.containerId, sourceChestSlot, 0, ContainerInput.PICKUP, player)
            if (!menu.carried.isEmpty) GoalContainerSupport.returnCarriedItem(player, gameMode, menu)
            clear()
            return WithdrawStepResult.Clicked("Returning unused chest stack")
        }
        val destSlot = resolveActiveDestSlot(player, menu)
        if (destSlot == null) {
            gameMode.handleContainerInput(menu.containerId, sourceChestSlot, 0, ContainerInput.PICKUP, player)
            if (!menu.carried.isEmpty) GoalContainerSupport.returnCarriedItem(player, gameMode, menu)
            clear()
            return WithdrawStepResult.InventoryFull
        }
        destPlayerSlot = destSlot
        gameMode.handleContainerInput(menu.containerId, destPlayerSlot, 1, ContainerInput.PICKUP, player)
        remainingToPlace -= 1
        return WithdrawStepResult.Clicked("Taking item from chest")
    }

    private fun resolveActiveDestSlot(player: LocalPlayer, menu: AbstractContainerMenu): Int? {
        val current = menu.slots.getOrNull(destPlayerSlot)?.item
        val canReuse = current != null && (
            current.isEmpty ||
                (ItemStack.isSameItemSameComponents(current, menu.carried) && current.count < current.maxStackSize)
            )
        return if (canReuse) destPlayerSlot else findPlayerDestinationSlot(player, menu, menu.carried)
    }

    private fun findPlayerDestinationSlot(
        player: LocalPlayer,
        menu: AbstractContainerMenu,
        stack: ItemStack,
    ): Int? {
        val mergeable = menu.slots.firstOrNull { slot ->
            slot.container === player.inventory &&
                !slot.item.isEmpty &&
                ItemStack.isSameItemSameComponents(slot.item, stack) &&
                slot.item.count < slot.item.maxStackSize
        }
        if (mergeable != null) return mergeable.index
        return menu.slots.firstOrNull { slot ->
            slot.container === player.inventory && slot.item.isEmpty
        }?.index
    }
}

private object ChestScreenSupport {

    fun validateTarget(
        level: ClientLevel,
        node: GoalNode.WithdrawChestNode,
        ctx: GoalExecContext,
        startedTick: Long,
    ): LeafTickOutcome? {
        val currentDim = level.dimension().identifier().toString()
        if (currentDim != node.dimensionId) {
            return LeafTickOutcome.Retry(
                "Chest is in ${node.dimensionId} (currently in $currentDim)",
                blacklistChest = node.chestKey,
            )
        }
        if (ctx.currentTick - startedTick > ctx.stallTimeoutTicks) {
            return LeafTickOutcome.Retry("Timed out withdrawing from chest", blacklistChest = node.chestKey)
        }
        if (level.hasChunkAt(node.chestPos)) {
            val state = level.getBlockState(node.chestPos)
            if (!isTrackableContainerState(state)) {
                ChestMemoryStore.evictAt(node.dimensionId, node.chestPos.x, node.chestPos.y, node.chestPos.z)
                return LeafTickOutcome.Retry("Remembered container is missing", blacklistChest = node.chestKey)
            }
        }
        return null
    }

    fun extractTrackableScreen(screen: Screen?): AbstractContainerScreen<*>? = when (screen) {
        is ShulkerBoxScreen -> screen
        is ContainerScreen -> if (isEnderChestScreen(screen)) null else screen
        else -> null
    }

    fun tryRightClickChest(ctx: GoalExecContext, player: LocalPlayer, pos: BlockPos): Boolean {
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

    fun syncLiveMenuToMemory(
        level: ClientLevel,
        node: GoalNode.WithdrawChestNode,
        player: LocalPlayer,
        menu: AbstractContainerMenu,
    ) {
        val counts = LinkedHashMap<String, Int>()
        for (slot in menu.slots) {
            if (slot.container === player.inventory) continue
            val stack = slot.item
            if (stack.isEmpty) continue
            val id = GoalContainerSupport.itemIdOf(stack)
            counts[id] = (counts[id] ?: 0) + stack.count
        }
        val state = level.getBlockState(node.chestPos)
        val blockId = GoalContainerSupport.blockIdAt(level, node.chestPos)
        val partner = findDoubleChestPartner(level, node.chestPos, state)
        ChestMemoryStore.syncContents(
            key = node.chestKey,
            blockId = blockId,
            itemCounts = counts,
            nowMs = System.currentTimeMillis(),
            secondaryPos = partner,
        )
    }

    private fun isEnderChestScreen(screen: ContainerScreen): Boolean =
        screen.menu.typeOrNull === MenuType.GENERIC_9x3 &&
            screen.title.string == Component.translatable("container.enderchest").string

    private fun isTrackableContainerState(state: BlockState): Boolean {
        val block = state.block
        if (block is EnderChestBlock) return false
        return block is ChestBlock || block is BarrelBlock || block is ShulkerBoxBlock
    }

    private fun findDoubleChestPartner(
        level: ClientLevel,
        pos: BlockPos,
        state: BlockState,
    ): Triple<Int, Int, Int>? {
        if (state.block !is ChestBlock || state.getValue(ChestBlock.TYPE) == ChestType.SINGLE) return null
        val partner = ChestBlock.getConnectedBlockPos(pos, state)
        if (level.getBlockState(partner).block !is ChestBlock) return null
        return Triple(partner.x, partner.y, partner.z)
    }
}
