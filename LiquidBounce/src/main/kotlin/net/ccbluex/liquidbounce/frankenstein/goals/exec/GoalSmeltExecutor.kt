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
import net.minecraft.world.inventory.AbstractFurnaceMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.BlockHitResult
import kotlin.math.ceil
import kotlin.math.max

/**
 * Pure fuel requirement calculation for smelting [smeltCount] items using fuel rated at
 * [fuelItemsPerUnit] smelted items per single fuel item.
 */
fun computeRequiredFuelCount(smeltCount: Int, fuelItemsPerUnit: Double): Int {
    if (smeltCount <= 0) return 0
    if (!fuelItemsPerUnit.isFinite() || fuelItemsPerUnit <= 0.0) return Int.MAX_VALUE
    return ceil(smeltCount.toDouble() / fuelItemsPerUnit).toInt().coerceAtLeast(1)
}

class GoalSmeltExecutor : GoalLeafExecutor<GoalNode.SmeltNode> {

    private enum class Phase {
        APPROACHING,
        OPENING,
        LOADING,
        SMELTING,
        DONE,
    }

    private companion object {
        const val OPEN_FURNACE_TIMEOUT_TICKS = 20L
    }

    private var activeNodeId: String? = null
    private var phase: Phase = Phase.APPROACHING
    private var furnacePos: BlockPos? = null
    private var baselineOutputCount: Int = 0
    private var lastObservedGained: Int = 0
    private var lastProgressTick: Long = 0L
    private var openClickedTick: Long? = null
    private var lastClickTick: Long = -100L
    private var startedBaritone: Boolean = false
    private val pendingTransfer = FurnaceSlotTransfer()

    override fun tick(ctx: GoalExecContext, node: GoalNode.SmeltNode): LeafTickOutcome {
        val client = NullableBypass.mc()
        val player = client?.player
        val level = client?.level
        val gameMode = client?.gameMode
        if (player == null || level == null || gameMode == null) return LeafTickOutcome.Blocked("Not in world")

        val canonicalOut = GoalKnowledgeCatalog.canonicalizeItemId(node.outputItemId)
        if (activeNodeId != node.id) {
            resetLocalState()
            activeNodeId = node.id
            baselineOutputCount = CraftingGridDriver.countPlayerInventory(player)[canonicalOut] ?: 0
            lastProgressTick = ctx.currentTick
            phase = if (player.containerMenu is AbstractFurnaceMenu) Phase.LOADING else Phase.APPROACHING
        }
        val targetFurnace = FurnaceNavSupport.resolveFurnacePos(ctx, level, player, furnacePos)
            ?: return finish(ctx, player, gameMode, LeafTickOutcome.Retry("No furnace nearby to smelt ${canonicalOut.substringAfter(':')}"))
        furnacePos = targetFurnace
        ctx.activeFurnacePos = targetFurnace

        if (ctx.currentTick - lastProgressTick > ctx.stallTimeoutTicks) {
            return finish(ctx, player, gameMode, LeafTickOutcome.Retry("Smelting ${canonicalOut.substringAfter(':')} stalled"))
        }
        return when (phase) {
            Phase.APPROACHING -> stepApproach(player)
            Phase.OPENING -> stepOpen(ctx, player)
            Phase.LOADING -> stepLoad(ctx = ctx, node = node, player = player, gameMode = gameMode, canonicalOut = canonicalOut)
            Phase.SMELTING -> stepSmelt(ctx = ctx, node = node, player = player, gameMode = gameMode, canonicalOut = canonicalOut)
            Phase.DONE -> stepDone(ctx = ctx, player = player, gameMode = gameMode, canonicalOut = canonicalOut)
        }
    }

    override fun pauseForSurvival(ctx: GoalExecContext) {
        val client = NullableBypass.mc()
        val player = client?.player
        if (player != null) GoalContainerSupport.closeNonInventoryContainer(player, client.gameMode)
        startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
        GoalExecSupport.releaseGoalLeases()
        // Intentionally preserve ctx.activeFurnacePos so resume returns to collect finished items.
        resetLocalState()
    }

    override fun abort(ctx: GoalExecContext) {
        ctx.activeFurnacePos = null
        pauseForSurvival(ctx)
    }

    private fun stepApproach(player: LocalPlayer): LeafTickOutcome {
        val pos = furnacePos ?: return LeafTickOutcome.Retry("No furnace selected")
        if (player.containerMenu is AbstractFurnaceMenu) {
            startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
            phase = Phase.LOADING
            return LeafTickOutcome.InProgress("Furnace already open")
        }
        return if (GoalExecSupport.distanceToBlockBox(player.eyePosition, pos) > GoalExecSupport.INTERACT_DISTANCE) {
            GoalExecSupport.releaseGoalLeases()
            if (!startedBaritone) {
                startedBaritone = BaritoneService.goto(
                    goal = BaritoneGoal.Block(pos.x, pos.y, pos.z),
                    owner = GoalExecSupport.GOAL_OWNER,
                    allowSmartUpgrade = false,
                )
            }
            LeafTickOutcome.InProgress("Moving to furnace at (${pos.x}, ${pos.y}, ${pos.z})")
        } else {
            startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
            openClickedTick = null
            phase = Phase.OPENING
            LeafTickOutcome.InProgress("Opening furnace")
        }
    }

    private fun stepOpen(ctx: GoalExecContext, player: LocalPlayer): LeafTickOutcome {
        val pos = furnacePos ?: return LeafTickOutcome.Retry("No furnace selected")
        if (player.containerMenu is AbstractFurnaceMenu) {
            phase = Phase.LOADING
            lastProgressTick = ctx.currentTick
            return LeafTickOutcome.InProgress("Furnace opened")
        }
        val clickedAt = openClickedTick
        return when {
            GoalExecSupport.distanceToBlockBox(player.eyePosition, pos) > GoalExecSupport.REACH_DISTANCE -> {
                GoalExecSupport.releaseGoalLeases()
                openClickedTick = null
                phase = Phase.APPROACHING
                LeafTickOutcome.InProgress("Re-approaching furnace")
            }
            !GoalExecSupport.acquireStationaryLeases(
                "open_furnace",
                ConflictMonitor.Resource.ROTATION,
                ConflictMonitor.Resource.INTERACTION,
            ) -> LeafTickOutcome.InProgress("Waiting for leases to open furnace")
            clickedAt != null && ctx.currentTick - clickedAt > OPEN_FURNACE_TIMEOUT_TICKS -> {
                ctx.activeFurnacePos = null
                finish(ctx, player, NullableBypass.mc()?.gameMode, LeafTickOutcome.Retry("Furnace failed to open"))
            }
            clickedAt != null -> LeafTickOutcome.InProgress("Waiting for furnace screen")
            else -> {
                if (FurnaceNavSupport.tryRightClickFurnace(ctx, player, pos)) openClickedTick = ctx.currentTick
                LeafTickOutcome.InProgress("Aiming at furnace")
            }
        }
    }

    private fun stepLoad(
        ctx: GoalExecContext,
        node: GoalNode.SmeltNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        canonicalOut: String,
    ): LeafTickOutcome {
        val menu = player.containerMenu as? AbstractFurnaceMenu
        val waiting = when {
            menu == null -> {
                GoalExecSupport.releaseGoalLeases()
                phase = Phase.APPROACHING
                pendingTransfer.clear()
                LeafTickOutcome.InProgress("Re-opening furnace")
            }
            !GoalExecSupport.acquireStationaryLeases(
                "smelt_load",
                ConflictMonitor.Resource.INTERACTION,
                ConflictMonitor.Resource.HOTBAR,
            ) -> LeafTickOutcome.InProgress("Waiting for leases to load furnace")
            ctx.currentTick - lastClickTick < GoalContainerSupport.clickPacingTicks() ->
                LeafTickOutcome.InProgress("Pacing furnace load")
            else -> null
        }
        if (waiting != null) return waiting
        val gained = FurnaceNavSupport.countGained(player, canonicalOut, baselineOutputCount)
        val action = FurnaceLoadHelper.performNextLoadAction(
            node = node,
            player = player,
            gameMode = gameMode,
            menu = menu!!,
            transfer = pendingTransfer,
            remainingOutput = (node.outputCount - gained).coerceAtLeast(0),
        )
        return when (action) {
            is LoadAction.Clicked -> {
                lastClickTick = ctx.currentTick
                lastProgressTick = ctx.currentTick
                LeafTickOutcome.InProgress(action.detail)
            }
            LoadAction.ReadyToSmelt -> {
                phase = Phase.SMELTING
                lastProgressTick = ctx.currentTick
                LeafTickOutcome.InProgress("Smelting ${canonicalOut.substringAfter(':')}")
            }
            is LoadAction.NeedRetry -> finish(ctx, player, gameMode, LeafTickOutcome.Retry(action.reason))
        }
    }

    private fun stepSmelt(
        ctx: GoalExecContext,
        node: GoalNode.SmeltNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        canonicalOut: String,
    ): LeafTickOutcome {
        val menu = player.containerMenu as? AbstractFurnaceMenu
        if (menu == null) {
            GoalExecSupport.releaseGoalLeases()
            phase = Phase.APPROACHING
            return LeafTickOutcome.InProgress("Re-opening furnace to collect output")
        }
        if (!GoalExecSupport.acquireStationaryLeases("smelt_watch", ConflictMonitor.Resource.INTERACTION)) {
            return LeafTickOutcome.InProgress("Waiting for lease while smelting")
        }
        val gained = FurnaceNavSupport.countGained(player, canonicalOut, baselineOutputCount)
        if (gained > lastObservedGained || menu.isLit || menu.burnProgress > 0f) {
            lastObservedGained = max(lastObservedGained, gained)
            lastProgressTick = ctx.currentTick
        }
        val resultStack = menu.slots[AbstractFurnaceMenu.RESULT_SLOT].item
        val canClick = ctx.currentTick - lastClickTick >= GoalContainerSupport.clickPacingTicks()
        if (!resultStack.isEmpty && canClick) {
            gameMode.handleContainerInput(menu.containerId, AbstractFurnaceMenu.RESULT_SLOT, 0, ContainerInput.QUICK_MOVE, player)
            lastClickTick = ctx.currentTick
            lastProgressTick = ctx.currentTick
            return LeafTickOutcome.InProgress("Collecting smelted ${canonicalOut.substringAfter(':')}")
        }
        val postGain = FurnaceNavSupport.countGained(player, canonicalOut, baselineOutputCount)
        val inputEmpty = menu.slots[AbstractFurnaceMenu.INGREDIENT_SLOT].item.isEmpty
        val fuelEmpty = menu.slots[AbstractFurnaceMenu.FUEL_SLOT].item.isEmpty
        if (postGain >= node.outputCount) {
            phase = Phase.DONE
        } else if ((!menu.isLit && fuelEmpty && !inputEmpty) || (inputEmpty && resultStack.isEmpty)) {
            phase = Phase.LOADING
        }
        return LeafTickOutcome.InProgress("Smelting ${canonicalOut.substringAfter(':')} ($postGain/${node.outputCount})")
    }

    private fun stepDone(
        ctx: GoalExecContext,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        canonicalOut: String,
    ): LeafTickOutcome {
        val menu = player.containerMenu
        if (menu is AbstractFurnaceMenu && !menu.slots[AbstractFurnaceMenu.RESULT_SLOT].item.isEmpty) {
            if (ctx.currentTick - lastClickTick >= GoalContainerSupport.clickPacingTicks()) {
                gameMode.handleContainerInput(menu.containerId, AbstractFurnaceMenu.RESULT_SLOT, 0, ContainerInput.QUICK_MOVE, player)
                lastClickTick = ctx.currentTick
            }
            return LeafTickOutcome.InProgress("Collecting final smelted output")
        }
        val gained = FurnaceNavSupport.countGained(player, canonicalOut, baselineOutputCount)
        ctx.activeFurnacePos = null
        return finish(
            ctx,
            player,
            gameMode,
            LeafTickOutcome.Completed("Smelted $gained x ${canonicalOut.substringAfter(':')}"),
        )
    }

    private fun finish(
        ctx: GoalExecContext,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode?,
        outcome: LeafTickOutcome,
    ): LeafTickOutcome {
        GoalContainerSupport.closeNonInventoryContainer(player, gameMode)
        startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
        GoalExecSupport.releaseGoalLeases()
        if (outcome !is LeafTickOutcome.InProgress) ctx.activeFurnacePos = null
        resetLocalState()
        return outcome
    }

    private fun resetLocalState() {
        activeNodeId = null
        phase = Phase.APPROACHING
        furnacePos = null
        baselineOutputCount = 0
        lastObservedGained = 0
        lastProgressTick = 0L
        openClickedTick = null
        lastClickTick = -100L
        startedBaritone = false
        pendingTransfer.clear()
    }
}

private sealed interface LoadAction {
    data class Clicked(val detail: String) : LoadAction
    data object ReadyToSmelt : LoadAction
    data class NeedRetry(val reason: String) : LoadAction
}

private class FurnaceSlotTransfer {
    private var sourceSlot: Int = -1
    private var destSlot: Int = -1
    private var remaining: Int = 0
    private var label: String = ""

    fun isActive(): Boolean = destSlot >= 0

    fun clear() {
        sourceSlot = -1
        destSlot = -1
        remaining = 0
        label = ""
    }

    fun start(fromSlot: Int, toSlot: Int, amount: Int, desc: String) {
        sourceSlot = fromSlot
        destSlot = toSlot
        remaining = amount.coerceAtLeast(1)
        label = desc
    }

    fun step(player: LocalPlayer, gameMode: MultiPlayerGameMode, menu: AbstractFurnaceMenu): LoadAction = when {
        menu.carried.isEmpty -> pickUpFromSource(player, gameMode, menu)
        remaining <= 0 -> {
            GoalContainerSupport.returnCarriedItem(player, gameMode, menu, sourceSlot)
            clear()
            LoadAction.Clicked("Returning leftover $label")
        }
        menu.carried.count <= remaining -> {
            val placed = menu.carried.count
            gameMode.handleContainerInput(menu.containerId, destSlot, 0, ContainerInput.PICKUP, player)
            remaining -= placed
            if (menu.carried.isEmpty) clear()
            LoadAction.Clicked("Placing $label")
        }
        else -> {
            gameMode.handleContainerInput(menu.containerId, destSlot, 1, ContainerInput.PICKUP, player)
            remaining -= 1
            LoadAction.Clicked("Placing $label")
        }
    }

    private fun pickUpFromSource(
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractFurnaceMenu,
    ): LoadAction {
        val validSource = remaining > 0 && sourceSlot in 0 until menu.slots.size && !menu.slots[sourceSlot].item.isEmpty
        if (!validSource) {
            clear()
            return LoadAction.Clicked("Finished $label")
        }
        gameMode.handleContainerInput(menu.containerId, sourceSlot, 0, ContainerInput.PICKUP, player)
        return LoadAction.Clicked("Picking up $label")
    }
}

private object FurnaceNavSupport {

    fun countGained(player: LocalPlayer, canonicalOut: String, baseline: Int): Int =
        ((CraftingGridDriver.countPlayerInventory(player)[canonicalOut] ?: 0) - baseline).coerceAtLeast(0)

    fun resolveFurnacePos(
        ctx: GoalExecContext,
        level: ClientLevel,
        player: LocalPlayer,
        current: BlockPos?,
    ): BlockPos? {
        val candidates = listOfNotNull(
            ctx.activeFurnacePos,
            current,
            WorkstationHelper.findNearbyWorkstations(level, player.blockPosition())[WorkstationType.FURNACE],
            ctx.temporaryWorkstations[WorkstationType.FURNACE],
        )
        return candidates.firstOrNull { GoalContainerSupport.isFurnaceBlockId(GoalContainerSupport.blockIdAt(level, it)) }
    }

    fun tryRightClickFurnace(ctx: GoalExecContext, player: LocalPlayer, pos: BlockPos): Boolean {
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
}

private object FurnaceLoadHelper {

    @Suppress("LongParameterList")
    fun performNextLoadAction(
        node: GoalNode.SmeltNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractFurnaceMenu,
        transfer: FurnaceSlotTransfer,
        remainingOutput: Int,
    ): LoadAction = when {
        transfer.isActive() -> transfer.step(player, gameMode, menu)
        !menu.carried.isEmpty -> {
            GoalContainerSupport.returnCarriedItem(player, gameMode, menu)
            LoadAction.Clicked("Clearing cursor in furnace")
        }
        !menu.slots[AbstractFurnaceMenu.RESULT_SLOT].item.isEmpty -> {
            gameMode.handleContainerInput(menu.containerId, AbstractFurnaceMenu.RESULT_SLOT, 0, ContainerInput.QUICK_MOVE, player)
            LoadAction.Clicked("Collecting furnace output")
        }
        else -> tryLoadInput(
            node = node,
            player = player,
            gameMode = gameMode,
            menu = menu,
            transfer = transfer,
            remainingOutput = remainingOutput,
        ) ?: tryLoadFuel(
            node = node,
            player = player,
            gameMode = gameMode,
            menu = menu,
            transfer = transfer,
            remainingOutput = remainingOutput,
        )
    }

    @Suppress("LongParameterList")
    private fun tryLoadInput(
        node: GoalNode.SmeltNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractFurnaceMenu,
        transfer: FurnaceSlotTransfer,
        remainingOutput: Int,
    ): LoadAction? {
        val accepted = acceptedInputIds(node)
        val slotStack = menu.slots[AbstractFurnaceMenu.INGREDIENT_SLOT].item
        if (!slotStack.isEmpty && GoalContainerSupport.itemIdOf(slotStack) !in accepted) {
            gameMode.handleContainerInput(menu.containerId, AbstractFurnaceMenu.INGREDIENT_SLOT, 0, ContainerInput.QUICK_MOVE, player)
            return LoadAction.Clicked("Clearing foreign item from furnace input")
        }
        val inFurnace = if (slotStack.isEmpty) 0 else slotStack.count
        val toLoad = (remainingOutput - inFurnace).coerceAtLeast(0)
        val sourceSlot = if (toLoad > 0) findPlayerMenuSlot(player, menu) { it in accepted } else null
        return when {
            toLoad <= 0 -> null
            sourceSlot != null -> {
                transfer.start(sourceSlot, AbstractFurnaceMenu.INGREDIENT_SLOT, toLoad, node.inputItemId.substringAfter(':'))
                transfer.step(player, gameMode, menu)
            }
            inFurnace == 0 && !menu.isLit -> LoadAction.NeedRetry("Missing smelting input '${node.inputItemId}'")
            else -> null
        }
    }

    @Suppress("LongParameterList")
    private fun tryLoadFuel(
        node: GoalNode.SmeltNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        menu: AbstractFurnaceMenu,
        transfer: FurnaceSlotTransfer,
        remainingOutput: Int,
    ): LoadAction {
        val fuelStack = menu.slots[AbstractFurnaceMenu.FUEL_SLOT].item
        if (!fuelStack.isEmpty && GoalKnowledgeCatalog.fuelItemsPerUnit(GoalContainerSupport.itemIdOf(fuelStack)) <= 0.0) {
            gameMode.handleContainerInput(menu.containerId, AbstractFurnaceMenu.FUEL_SLOT, 0, ContainerInput.QUICK_MOVE, player)
            return LoadAction.Clicked("Clearing non-fuel from furnace fuel slot")
        }
        val inFurnaceInput = menu.slots[AbstractFurnaceMenu.INGREDIENT_SLOT].item.count
        val itemsToBurn = max(inFurnaceInput, remainingOutput).coerceAtLeast(1)
        val existingCoverage = existingFuelCoverage(menu, fuelStack)
        if (existingCoverage >= itemsToBurn) return LoadAction.ReadyToSmelt

        val found = findBestFuelSlot(player, menu, node.fuelItemId)
        val rate = found?.second?.let(GoalKnowledgeCatalog::fuelItemsPerUnit) ?: 0.0
        val neededUnits = if (found != null) computeRequiredFuelCount(itemsToBurn - existingCoverage, rate) else 0
        return when {
            found == null && menu.isLit -> LoadAction.ReadyToSmelt
            found == null -> LoadAction.NeedRetry("Out of furnace fuel (needed ${node.fuelItemId})")
            neededUnits <= 0 || neededUnits == Int.MAX_VALUE -> LoadAction.NeedRetry("Invalid fuel '${found.second}'")
            else -> {
                transfer.start(found.first, AbstractFurnaceMenu.FUEL_SLOT, neededUnits, found.second.substringAfter(':'))
                transfer.step(player, gameMode, menu)
            }
        }
    }

    private fun acceptedInputIds(node: GoalNode.SmeltNode): Set<String> {
        val canonicalInput = GoalKnowledgeCatalog.canonicalizeItemId(node.inputItemId)
        val recipe = GoalKnowledgeCatalog.findSmeltByOutput(node.outputItemId)
        return if (recipe != null && canonicalInput in recipe.acceptedInputs) {
            recipe.acceptedInputs
        } else {
            setOf(canonicalInput)
        }
    }

    private fun existingFuelCoverage(menu: AbstractFurnaceMenu, fuelStack: ItemStack): Int {
        var covered = if (menu.isLit) 1 else 0
        if (!fuelStack.isEmpty) {
            val rate = GoalKnowledgeCatalog.fuelItemsPerUnit(GoalContainerSupport.itemIdOf(fuelStack))
            if (rate > 0.0) covered += (fuelStack.count * rate).toInt()
        }
        return covered
    }

    private fun findBestFuelSlot(
        player: LocalPlayer,
        menu: AbstractFurnaceMenu,
        preferredFuelId: String,
    ): Pair<Int, String>? {
        val preferred = GoalKnowledgeCatalog.canonicalizeItemId(preferredFuelId)
        findPlayerMenuSlot(player, menu) { it == preferred }?.let { return it to preferred }
        for (fuelId in GoalKnowledgeCatalog.preferredFuelOrder) {
            findPlayerMenuSlot(player, menu) { it == fuelId }?.let { return it to fuelId }
        }
        return null
    }

    private fun findPlayerMenuSlot(
        player: LocalPlayer,
        menu: AbstractFurnaceMenu,
        predicate: (String) -> Boolean,
    ): Int? = menu.slots.firstOrNull { slot ->
        slot.container === player.inventory && !slot.item.isEmpty && predicate(GoalContainerSupport.itemIdOf(slot.item))
    }?.index
}
