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
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.inventory.AbstractFurnaceMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3

object WorkstationHelper {

    private const val SCAN_MIN_DY = -3
    private const val SCAN_MAX_DY = 4
    private const val PLACE_RADIUS = 4
    private const val MAX_PLACE_REACH = 4.2
    private val HAZARD_BLOCKS = setOf(
        "minecraft:lava",
        "minecraft:fire",
        "minecraft:soul_fire",
        "minecraft:cactus",
        "minecraft:magma_block",
        "minecraft:campfire",
        "minecraft:soul_campfire",
        "minecraft:sweet_berry_bush",
    )

    fun findNearbyWorkstations(
        level: ClientLevel,
        origin: BlockPos,
        radius: Int = 8,
    ): Map<WorkstationType, BlockPos> {
        val bestPos = HashMap<WorkstationType, BlockPos>(2)
        val bestDistSq = HashMap<WorkstationType, Double>(2)
        val cursor = BlockPos.MutableBlockPos()
        for (dy in SCAN_MIN_DY..SCAN_MAX_DY) {
            for (dx in -radius..radius) {
                for (dz in -radius..radius) {
                    cursor.set(origin.x + dx, origin.y + dy, origin.z + dz)
                    val type = classifyWorkstation(GoalContainerSupport.blockIdAt(level, cursor)) ?: continue
                    val distSq = origin.distSqr(cursor)
                    val prev = bestDistSq[type]
                    if (prev == null || distSq < prev) {
                        bestDistSq[type] = distSq
                        bestPos[type] = cursor.immutable()
                    }
                }
            }
        }
        return bestPos
    }

    fun findValidPlacementPos(level: ClientLevel, playerPos: BlockPos): BlockPos? {
        val eye = Vec3(playerPos.x + 0.5, playerPos.y + 1.62, playerPos.z + 0.5)
        var best: BlockPos? = null
        var bestScore = Double.POSITIVE_INFINITY
        for (dy in -1..1) {
            for (dx in -PLACE_RADIUS..PLACE_RADIUS) {
                for (dz in -PLACE_RADIUS..PLACE_RADIUS) {
                    val candidate = playerPos.offset(dx, dy, dz)
                    val score = placementScore(level, eye, playerPos, candidate) ?: continue
                    if (score < bestScore) {
                        bestScore = score
                        best = candidate
                    }
                }
            }
        }
        return best
    }

    private fun placementScore(
        level: ClientLevel,
        eye: Vec3,
        playerPos: BlockPos,
        candidate: BlockPos,
    ): Double? {
        if (candidate.x == playerPos.x && candidate.z == playerPos.z) return null
        val dist = GoalExecSupport.distanceToBlockBox(eye, candidate)
        if (dist > MAX_PLACE_REACH || !isValidPlacementCell(level, candidate)) return null
        return kotlin.math.abs(dist - 2.4) + kotlin.math.abs(candidate.y - playerPos.y) * 0.5
    }

    fun tickReclaimStation(ctx: GoalExecContext, pos: BlockPos): LeafTickOutcome =
        ReclaimStationDriver.tick(ctx, pos)

    internal fun resetReclaimState() {
        ReclaimStationDriver.reset()
    }

    internal fun classifyWorkstation(blockId: String): WorkstationType? = when {
        blockId == WorkstationType.CRAFTING_TABLE.blockId -> WorkstationType.CRAFTING_TABLE
        GoalContainerSupport.isFurnaceBlockId(blockId) -> WorkstationType.FURNACE
        else -> null
    }

    private fun isValidPlacementCell(level: ClientLevel, candidate: BlockPos): Boolean {
        val state = level.getBlockState(candidate)
        val above = candidate.above()
        val aboveState = level.getBlockState(above)
        val below = candidate.below()
        val belowState = level.getBlockState(below)
        val clearAir = state.canBeReplaced() && state.fluidState.isEmpty &&
            aboveState.canBeReplaced() && aboveState.fluidState.isEmpty
        val solidFloor = !belowState.isAir && belowState.fluidState.isEmpty &&
            belowState.isFaceSturdy(level, below, Direction.UP)
        if (!clearAir || !solidFloor) return false
        return GoalContainerSupport.blockIdAt(level, candidate) !in HAZARD_BLOCKS &&
            GoalContainerSupport.blockIdAt(level, below) !in HAZARD_BLOCKS &&
            GoalContainerSupport.blockIdAt(level, above) !in HAZARD_BLOCKS
    }
}

private object ReclaimStationDriver {

    private const val MAX_RECLAIM_TICKS = 100
    private const val MAX_FURNACE_OPEN_TICKS = 10
    private const val HOTBAR_SIZE = 9

    private var activePos: BlockPos? = null
    private var ticksSpent: Int = 0
    private var furnaceEmptied: Boolean = false
    private var openClicked: Boolean = false
    private var openWaitTicks: Int = 0
    private var lastClickTick: Long = -100L

    fun reset() {
        NullableBypass.mc()?.gameMode?.stopDestroyBlock()
        activePos = null
        ticksSpent = 0
        furnaceEmptied = false
        openClicked = false
        openWaitTicks = 0
        lastClickTick = -100L
    }

    fun tick(ctx: GoalExecContext, pos: BlockPos): LeafTickOutcome {
        val client = NullableBypass.mc()
        val player = client?.player
        val level = client?.level
        val gameMode = client?.gameMode
        if (player == null || level == null || gameMode == null) return LeafTickOutcome.Blocked("Not in world")

        if (activePos != pos) {
            reset()
            activePos = pos
        }
        val state = level.getBlockState(pos)
        val dist = GoalExecSupport.distanceToBlockBox(player.eyePosition, pos)
        val terminal = when {
            state.isAir -> LeafTickOutcome.Completed("Reclaimed workstation at (${pos.x}, ${pos.y}, ${pos.z})")
            dist > GoalExecSupport.REACH_DISTANCE ->
                LeafTickOutcome.Blocked("Workstation at (${pos.x}, ${pos.y}, ${pos.z}) is out of reach (> 4.5m)")
            ticksSpent >= MAX_RECLAIM_TICKS -> {
                GoalContainerSupport.closeNonInventoryContainer(player, gameMode)
                LeafTickOutcome.Blocked("Timed out reclaiming workstation at (${pos.x}, ${pos.y}, ${pos.z})")
            }
            else -> null
        }
        if (terminal != null) return finishReclaim(terminal)
        ticksSpent++
        return stepReclaim(
            ctx = ctx,
            player = player,
            level = level,
            gameMode = gameMode,
            pos = pos,
            state = state,
        )
    }

    private fun stepReclaim(
        ctx: GoalExecContext,
        player: LocalPlayer,
        level: ClientLevel,
        gameMode: MultiPlayerGameMode,
        pos: BlockPos,
        state: BlockState,
    ): LeafTickOutcome {
        if (!GoalExecSupport.acquireStationaryLeases(
                "reclaim_workstation",
                ConflictMonitor.Resource.ROTATION,
                ConflictMonitor.Resource.HOTBAR,
                ConflictMonitor.Resource.INTERACTION,
            )
        ) {
            return LeafTickOutcome.InProgress("Waiting for leases to reclaim workstation")
        }
        val blockId = GoalContainerSupport.blockIdAt(level, pos)
        if (GoalContainerSupport.isFurnaceBlockId(blockId) && !furnaceEmptied) {
            return stepEmptyFurnace(ctx, player, gameMode, pos)
        }
        GoalContainerSupport.closeNonInventoryContainer(player, gameMode)
        selectBestHotbarTool(player, state)
        val face = GoalExecSupport.pickInteractFace(player.eyePosition, pos)
        val targetVec = GoalExecSupport.faceCenter(pos, face)
        GoalExecSupport.aimAt(ctx, player, targetVec)
        if (!TungstenExecutor.isAntiCheatAdaptEnabled() ||
            GoalExecSupport.aimErrorDegrees(player, targetVec) <= GoalExecSupport.DEFAULT_AIM_TOLERANCE_DEG
        ) {
            gameMode.continueDestroyBlock(pos, face)
            player.swing(InteractionHand.MAIN_HAND)
        }
        return LeafTickOutcome.InProgress("Reclaiming workstation at (${pos.x}, ${pos.y}, ${pos.z})")
    }

    private fun stepEmptyFurnace(
        ctx: GoalExecContext,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        pos: BlockPos,
    ): LeafTickOutcome {
        val menu = player.containerMenu
        if (menu is AbstractFurnaceMenu) {
            val nonEmpty = (0..2).firstOrNull { !menu.slots[it].item.isEmpty }
            if (nonEmpty == null) {
                player.closeContainer()
                furnaceEmptied = true
            } else if (ctx.currentTick - lastClickTick >= GoalContainerSupport.clickPacingTicks()) {
                gameMode.handleContainerInput(menu.containerId, nonEmpty, 0, ContainerInput.QUICK_MOVE, player)
                lastClickTick = ctx.currentTick
            }
            return LeafTickOutcome.InProgress("Collecting items from furnace before reclaiming")
        }
        openWaitTicks++
        if (openWaitTicks > MAX_FURNACE_OPEN_TICKS) {
            furnaceEmptied = true
            return LeafTickOutcome.InProgress("Proceeding to mine furnace")
        }
        val face = GoalExecSupport.pickInteractFace(player.eyePosition, pos)
        val hitVec = GoalExecSupport.faceCenter(pos, face)
        GoalExecSupport.aimAt(ctx, player, hitVec)
        if (!openClicked && GoalExecSupport.aimErrorDegrees(player, hitVec) <= GoalExecSupport.DEFAULT_AIM_TOLERANCE_DEG) {
            interactBlock(BlockHitResult(hitVec, face, pos, false), InteractionHand.MAIN_HAND)
            openClicked = true
        }
        return LeafTickOutcome.InProgress("Opening furnace to collect remaining items")
    }

    private fun selectBestHotbarTool(player: LocalPlayer, state: BlockState) {
        var bestSlot = player.inventory.selectedSlot
        var bestSpeed = player.inventory.getItem(bestSlot).getDestroySpeed(state)
        for (slot in 0 until HOTBAR_SIZE) {
            val speed = player.inventory.getItem(slot).getDestroySpeed(state)
            if (speed > bestSpeed) {
                bestSpeed = speed
                bestSlot = slot
            }
        }
        GoalContainerSupport.selectHotbarSlotSafe(player, bestSlot)
    }

    private fun finishReclaim(outcome: LeafTickOutcome): LeafTickOutcome {
        reset()
        GoalExecSupport.releaseGoalLeases()
        return outcome
    }
}

internal class EnsureWorkstationExecutor : GoalLeafExecutor<GoalNode.EnsureWorkstationNode> {

    private companion object {
        const val MAX_PLACE_REACH = 4.2
        const val PLACE_SETTLE_TICKS = 2
        const val MAX_PLACE_ATTEMPTS = 4
    }

    private var activeNodeId: String? = null
    private var targetPos: BlockPos? = null
    private var startedBaritone: Boolean = false
    private var placedAtTick: Long? = null
    private var attempts: Int = 0
    private var startedTick: Long = 0L

    override fun tick(ctx: GoalExecContext, node: GoalNode.EnsureWorkstationNode): LeafTickOutcome {
        val client = NullableBypass.mc()
        val player = client?.player
        val level = client?.level
        val gameMode = client?.gameMode
        if (player == null || level == null || gameMode == null) return LeafTickOutcome.Blocked("Not in world")

        if (activeNodeId != node.id) {
            resetState()
            activeNodeId = node.id
            startedTick = ctx.currentTick
        }
        val placeWait = placedAtTick
        val chosen = targetPos
        if (placeWait != null && chosen != null) {
            return confirmPlacement(ctx = ctx, node = node, level = level, chosen = chosen, placeWait = placeWait)
        }
        val existing = WorkstationHelper.findNearbyWorkstations(level, player.blockPosition(), node.searchRadius)[node.stationType]
        return when {
            existing != null -> {
                if (existing == targetPos) ctx.temporaryWorkstations[node.stationType] = existing
                complete(
                    ctx,
                    node.stationType,
                    existing,
                    "${node.stationType.displayName} ready at (${existing.x}, ${existing.y}, ${existing.z})",
                )
            }
            ctx.currentTick - startedTick > ctx.stallTimeoutTicks ->
                failAndReset(LeafTickOutcome.Retry("Timed out placing ${node.stationType.displayName}"))
            else -> stepPlacement(ctx = ctx, node = node, player = player, level = level, gameMode = gameMode)
        }
    }

    override fun pauseForSurvival(ctx: GoalExecContext) {
        cleanup()
    }

    override fun abort(ctx: GoalExecContext) {
        cleanup()
    }

    private fun stepPlacement(
        ctx: GoalExecContext,
        node: GoalNode.EnsureWorkstationNode,
        player: LocalPlayer,
        level: ClientLevel,
        gameMode: MultiPlayerGameMode,
    ): LeafTickOutcome {
        val invCount = CraftingGridDriver.countPlayerInventory(player)[node.stationType.itemId] ?: 0
        if (invCount <= 0) {
            return failAndReset(LeafTickOutcome.Retry("Missing ${node.stationType.itemId} in inventory"))
        }
        val pos = targetPos ?: WorkstationHelper.findValidPlacementPos(level, player.blockPosition())
            ?.also { targetPos = it }
            ?: return failAndReset(
                LeafTickOutcome.Blocked("No valid clear floor nearby to place ${node.stationType.displayName}"),
            )
        return approachOrPlace(ctx = ctx, node = node, player = player, gameMode = gameMode, pos = pos)
    }

    private fun confirmPlacement(
        ctx: GoalExecContext,
        node: GoalNode.EnsureWorkstationNode,
        level: ClientLevel,
        chosen: BlockPos,
        placeWait: Long,
    ): LeafTickOutcome {
        val blockId = GoalContainerSupport.blockIdAt(level, chosen)
        if (WorkstationHelper.classifyWorkstation(blockId) == node.stationType) {
            ctx.temporaryWorkstations[node.stationType] = chosen
            return complete(
                ctx,
                node.stationType,
                chosen,
                "Placed ${node.stationType.displayName} at (${chosen.x}, ${chosen.y}, ${chosen.z})",
            )
        }
        if (ctx.currentTick - placeWait >= PLACE_SETTLE_TICKS) {
            placedAtTick = null
            targetPos = null
            if (++attempts >= MAX_PLACE_ATTEMPTS) {
                return failAndReset(LeafTickOutcome.Retry("Failed to place ${node.stationType.displayName}"))
            }
        }
        return LeafTickOutcome.InProgress("Confirming ${node.stationType.displayName} placement")
    }

    private fun approachOrPlace(
        ctx: GoalExecContext,
        node: GoalNode.EnsureWorkstationNode,
        player: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        pos: BlockPos,
    ): LeafTickOutcome {
        val dist = GoalExecSupport.distanceToBlockBox(player.eyePosition, pos)
        if (dist > MAX_PLACE_REACH) {
            GoalExecSupport.releaseGoalLeases()
            if (!startedBaritone) {
                startedBaritone = BaritoneService.goto(
                    goal = BaritoneGoal.Block(pos.x, pos.y, pos.z),
                    owner = GoalExecSupport.GOAL_OWNER,
                    allowSmartUpgrade = false,
                )
            }
            return LeafTickOutcome.InProgress("Moving closer to place ${node.stationType.displayName}")
        }
        startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
        GoalContainerSupport.closeNonInventoryContainer(player, gameMode)
        if (!GoalExecSupport.acquireStationaryLeases(
                "place_workstation",
                ConflictMonitor.Resource.ROTATION,
                ConflictMonitor.Resource.HOTBAR,
                ConflictMonitor.Resource.INTERACTION,
            )
        ) {
            return LeafTickOutcome.InProgress("Waiting for leases to place ${node.stationType.displayName}")
        }
        if (!GoalContainerSupport.selectItemIntoHotbar(player, gameMode, node.stationType.itemId)) {
            return failAndReset(LeafTickOutcome.Retry("Could not select ${node.stationType.itemId} into hotbar"))
        }
        val supportPos = pos.below()
        val hitVec = GoalExecSupport.faceCenter(supportPos, Direction.UP)
        GoalExecSupport.aimAt(ctx, player, hitVec)
        if (!TungstenExecutor.isAntiCheatAdaptEnabled() ||
            GoalExecSupport.aimErrorDegrees(player, hitVec) <= GoalExecSupport.DEFAULT_AIM_TOLERANCE_DEG
        ) {
            interactBlock(BlockHitResult(hitVec, Direction.UP, supportPos, false), InteractionHand.MAIN_HAND)
            placedAtTick = ctx.currentTick
        }
        return LeafTickOutcome.InProgress("Placing ${node.stationType.displayName} at (${pos.x}, ${pos.y}, ${pos.z})")
    }

    private fun complete(
        ctx: GoalExecContext,
        type: WorkstationType,
        pos: BlockPos,
        summary: String,
    ): LeafTickOutcome {
        if (type == WorkstationType.FURNACE && ctx.activeFurnacePos == null) {
            ctx.activeFurnacePos = pos
        }
        cleanup()
        return LeafTickOutcome.Completed(summary)
    }

    private fun failAndReset(outcome: LeafTickOutcome): LeafTickOutcome {
        cleanup()
        return outcome
    }

    private fun cleanup() {
        startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
        GoalExecSupport.releaseGoalLeases()
        resetState()
    }

    private fun resetState() {
        activeNodeId = null
        targetPos = null
        startedBaritone = false
        placedAtTick = null
        attempts = 0
        startedTick = 0L
    }
}
