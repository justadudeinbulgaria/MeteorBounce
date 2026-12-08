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

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalKnowledgeCatalog
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos

class GoalMineExecutor : GoalLeafExecutor<GoalNode.MineNode> {

    private companion object {
        const val STARTUP_GRACE_TICKS = 10L
        const val PRODUCTIVE_MOVE_DIST_SQ = 4.0
        const val MAX_NO_GAIN_MULTIPLIER = 3
    }

    private var activeNodeId: String? = null
    private var baselineCount: Int = 0
    private var lastObservedCount: Int = 0
    private var startedTick: Long = 0L
    private var lastProgressTick: Long = 0L
    private var lastGainTick: Long = 0L
    private var lastPlayerPos: BlockPos = BlockPos.ZERO
    private var startedBaritone: Boolean = false

    override fun tick(ctx: GoalExecContext, node: GoalNode.MineNode): LeafTickOutcome {
        val player = NullableBypass.mc()?.player ?: return LeafTickOutcome.Blocked("Not in world")
        val invCounts = CraftingGridDriver.countPlayerInventory(player)
        val bestTier = GoalKnowledgeCatalog.bestPickaxeTier(invCounts)
        if (bestTier.rank < node.requiredPickaxeTier.rank) {
            return finish(
                LeafTickOutcome.Retry(
                    "Required pickaxe broke or missing (need ${node.requiredPickaxeTier}, have $bestTier)",
                ),
            )
        }

        val canonicalTarget = GoalKnowledgeCatalog.canonicalizeItemId(node.targetItemId)
        val currentCount = invCounts[canonicalTarget] ?: 0
        if (activeNodeId != node.id) {
            val startOutcome = beginMine(ctx, node, player, currentCount)
            if (startOutcome != null) return startOutcome
        }
        return monitorProgress(
            ctx = ctx,
            node = node,
            player = player,
            canonicalTarget = canonicalTarget,
            currentCount = currentCount,
        )
    }

    override fun pauseForSurvival(ctx: GoalExecContext) {
        cleanup()
    }

    override fun abort(ctx: GoalExecContext) {
        cleanup()
    }

    private fun beginMine(
        ctx: GoalExecContext,
        node: GoalNode.MineNode,
        player: LocalPlayer,
        currentCount: Int,
    ): LeafTickOutcome? {
        cleanup()
        activeNodeId = node.id
        baselineCount = currentCount
        lastObservedCount = currentCount
        startedTick = ctx.currentTick
        lastProgressTick = ctx.currentTick
        lastGainTick = ctx.currentTick
        lastPlayerPos = player.blockPosition()
        // Never hold competing "goal" MOVEMENT/ROTATION/HOTBAR leases while Baritone/Tungsten drives.
        GoalExecSupport.releaseGoalLeases()

        val started = BaritoneService.mine(node.candidateBlocks, count = 0, owner = GoalExecSupport.GOAL_OWNER)
        if (!started) {
            val err = BaritoneService.lastActionError ?: "Baritone unavailable"
            return finish(LeafTickOutcome.Blocked("Could not start mining ${node.targetItemId}: $err"))
        }
        startedBaritone = true
        return null
    }

    private fun monitorProgress(
        ctx: GoalExecContext,
        node: GoalNode.MineNode,
        player: LocalPlayer,
        canonicalTarget: String,
        currentCount: Int,
    ): LeafTickOutcome {
        val gained = (currentCount - baselineCount).coerceAtLeast(0)
        val shortName = canonicalTarget.substringAfter(':')
        if (gained >= node.targetCount) {
            return finish(LeafTickOutcome.Completed("Mined $gained x $shortName"))
        }
        updateActivityTimestamps(ctx, player, currentCount)

        val status = BaritoneService.status
        val pastGrace = ctx.currentTick - startedTick >= STARTUP_GRACE_TICKS
        val failure = when {
            pastGrace && status.process == BaritoneProcess.IDLE -> {
                val reason = status.lastFailure ?: "Baritone stopped unexpectedly"
                LeafTickOutcome.Retry("Mining $shortName interrupted: $reason")
            }
            ctx.currentTick - lastProgressTick > ctx.stallTimeoutTicks ->
                LeafTickOutcome.Retry("Mining $shortName stalled (${ctx.config.stepStallTimeoutSec}s)")
            ctx.currentTick - lastGainTick > ctx.stallTimeoutTicks.toLong() * MAX_NO_GAIN_MULTIPLIER ->
                LeafTickOutcome.Blocked("No $shortName found after prolonged mining")
            else -> null
        }
        return if (failure != null) {
            finish(failure)
        } else {
            LeafTickOutcome.InProgress("Mining $shortName ($gained/${node.targetCount})")
        }
    }

    private fun updateActivityTimestamps(ctx: GoalExecContext, player: LocalPlayer, currentCount: Int) {
        if (currentCount > lastObservedCount) {
            lastObservedCount = currentCount
            lastProgressTick = ctx.currentTick
            lastGainTick = ctx.currentTick
        }
        if (NullableBypass.mc()?.gameMode?.isDestroying == true) {
            lastProgressTick = ctx.currentTick
        }
        val pos = player.blockPosition()
        if (pos.distSqr(lastPlayerPos) >= PRODUCTIVE_MOVE_DIST_SQ) {
            lastPlayerPos = pos
            lastProgressTick = ctx.currentTick
        }
    }

    private fun finish(outcome: LeafTickOutcome): LeafTickOutcome {
        cleanup()
        return outcome
    }

    private fun cleanup() {
        startedBaritone = GoalExecSupport.stopGoalBaritone(startedBaritone)
        GoalExecSupport.releaseGoalLeases()
        activeNodeId = null
        baselineCount = 0
        lastObservedCount = 0
        startedTick = 0L
        lastProgressTick = 0L
        lastGainTick = 0L
        lastPlayerPos = BlockPos.ZERO
    }
}
