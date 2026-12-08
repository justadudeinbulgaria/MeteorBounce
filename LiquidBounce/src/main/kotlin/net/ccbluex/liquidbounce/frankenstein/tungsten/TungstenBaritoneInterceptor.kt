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
package net.ccbluex.liquidbounce.frankenstein.tungsten

import baritone.api.BaritoneAPI
import baritone.api.pathing.goals.Goal
import baritone.api.pathing.goals.GoalBlock
import baritone.api.pathing.goals.GoalComposite
import baritone.api.pathing.goals.GoalNear
import baritone.api.pathing.goals.GoalXZ
import baritone.api.pathing.goals.GoalYLevel
import baritone.api.process.PathingCommandType
import baritone.api.utils.input.Input
import baritone.api.utils.interfaces.IGoalRenderPos
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.boat.BoatBaritoneBridge
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.core.BlockPos
import kotlin.math.abs
import kotlin.math.min

enum class InterceptedTargetMode {
    STANDARD,
    STATIONARY_INTERACTION,
    COMPOSITE_PATH_TAIL,
}

data class InterceptedBaritoneTarget(
    val process: BaritoneProcess,
    val kind: MacroGoalKind,
    val x: Int,
    val y: Int,
    val z: Int,
    val radius: Int = 0,
    val mode: InterceptedTargetMode = InterceptedTargetMode.STANDARD,
) {
    val stationaryInteraction: Boolean
        get() = mode == InterceptedTargetMode.STATIONARY_INTERACTION

    val isCompositePathTail: Boolean
        get() = mode == InterceptedTargetMode.COMPOSITE_PATH_TAIL
}

/**
 * Classloader-safe boundary between `IBaritone` (`libs/baritone-fabric.jar`) and `TungstenEngine`.
 *
 * Keeps `IBaritone` as the task-discovery & command/settings host (`.b mine`, `.b build`, `.b farm`,
 * `.b explore`, `waypoints`, `settings.txt`, Meteor/Wurst `BaritoneAPI` callers) while routing path
 * calculation and movement execution through `TungstenEngine` + `TungstenExecutor`.
 */
@Suppress("MagicNumber", "LongMethod", "ReturnCount")
object TungstenBaritoneInterceptor {

    private const val MAX_CURSOR_LOOKAHEAD = 64
    private const val GOAL_HANDOFF_RADIUS = 0.62
    private const val GOAL_HANDOFF_VERT = 0.75
    internal const val MINING_GOAL_REACH_SQ = 3.8 * 3.8
    private const val MAX_GOAL_NEAR_RADIUS_PROBE = 256

    @Volatile
    private var testStationaryOverride: Boolean? = null

    @JvmStatic
    fun isInterceptingInput(): Boolean {
        if (!BaritoneService.available || !TungstenNative.isAvailable) return false
        if (!runCatching { ModuleBaritone.TungstenSettings.enabled }.getOrDefault(false)) return false
        if (ElytraPilot.active || BoatBaritoneBridge.isPilotControllingInput()) return false
        if (isStationaryInteraction()) return false
        if (TungstenEngine.isYieldingNoRouteFallback) return false
        return TungstenEngine.ownsGroundMovement
    }

    fun isStationaryInteraction(): Boolean {
        testStationaryOverride?.let { return it }
        if (!BaritoneService.available) return false
        return runCatching { Api.isStationaryInteraction() }.getOrDefault(false)
    }

    fun pollTarget(): InterceptedBaritoneTarget? {
        if (!BaritoneService.available) return null
        if (ElytraPilot.active || BoatBaritoneBridge.isPilotControllingInput()) return null
        return runCatching { Api.pollTarget() }.getOrNull()
    }

    /**
     * Reads Baritone's active GOTO goal even while a vehicle pilot (`BoatPilot` / [ElytraPilot]) is driving,
     * so [TungstenEngine] can seamlessly complete the final mile on foot if Baritone drops its path during
     * boat dismount/collect.
     */
    fun peekUnderlyingGotoTarget(): InterceptedBaritoneTarget? {
        if (!BaritoneService.available) return null
        val t = runCatching { Api.pollTarget() }.getOrNull() ?: return null
        return t.takeIf { it.process == BaritoneProcess.GOTO && !it.stationaryInteraction }
    }

    /**
     * Cleanly completes Baritone's active `CustomGoalProcess` / `GetToBlockProcess` once
     * `TungstenEngine` has brought the player onto the exact target block/column/radius.
     */
    fun completeGotoGoal() {
        if (!BaritoneService.available) return
        runCatching { Api.completeGotoGoal() }
    }

    /**
     * Pure stationary-interaction handoff classifier: yields movement, rotation, and left-click
     * back to Baritone when `builder`/`farm` pauses to interact, or when `mine` pauses / clicks /
     * stands within direct mining reach of its ore goal. Keeps Tungsten driving ground movement
     * while `mine` is actively pathing toward a distant ore.
     */
    internal fun isStationaryInteractionState(
        builderActive: Boolean,
        farmActive: Boolean,
        mineActive: Boolean,
        isPathing: Boolean,
        clickLeftForced: Boolean,
        requestPauseActive: Boolean,
        withinMiningGoalReach: Boolean,
    ): Boolean {
        if ((builderActive || farmActive) && !isPathing) return true
        return mineActive && (!isPathing || clickLeftForced || requestPauseActive || withinMiningGoalReach)
    }

    /** True when the block center at [pos] lies within realistic direct mining reach of [eyeX]/[eyeY]/[eyeZ]. */
    internal fun isWithinMiningGoalReachSq(eyeX: Double, eyeY: Double, eyeZ: Double, pos: BlockPos): Boolean {
        val dx = (pos.x + 0.5) - eyeX
        val dy = (pos.y + 0.5) - eyeY
        val dz = (pos.z + 0.5) - eyeZ
        return dx * dx + dy * dy + dz * dz <= MINING_GOAL_REACH_SQ
    }

    /**
     * Recovers the exact integer radius of a Baritone `GoalNear` without private field reflection
     * by probing `isInGoalAtOffset(r)` via exponential + binary search.
     */
    internal fun resolveGoalNearRadius(
        maxProbe: Int = MAX_GOAL_NEAR_RADIUS_PROBE,
        isInGoalAtOffset: (Int) -> Boolean,
    ): Int {
        if (!isInGoalAtOffset(1)) return 0
        var lo = 1
        var hi = 2
        while (hi < maxProbe && isInGoalAtOffset(hi)) {
            lo = hi
            hi = (hi * 2).coerceAtMost(maxProbe)
        }
        if (isInGoalAtOffset(hi)) return hi
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (isInGoalAtOffset(mid)) lo = mid else hi = mid
        }
        return lo
    }

    /**
     * True when player feet are within the goal handoff envelope around [lastPos], tolerant of
     * soul sand / mud / slabs where `player.y` sits up to `0.5` below `lastPos.y`.
     */
    internal fun isAtGoalHandoff(px: Double, py: Double, pz: Double, lastPos: BlockPos): Boolean =
        abs(px - (lastPos.x + 0.5)) <= GOAL_HANDOFF_RADIUS &&
            abs(pz - (lastPos.z + 0.5)) <= GOAL_HANDOFF_RADIUS &&
            abs(py - lastPos.y) <= GOAL_HANDOFF_VERT

    @JvmStatic
    fun overridePathExecutorTick(positions: List<BlockPos>, currentPathPosition: Int): Int {
        if (!isInterceptingInput() || positions.size < 2) return -1
        val player = mc.player ?: return -1
        val lastPos = positions.last()
        if (isAtGoalHandoff(player.x, player.y, player.z, lastPos)) {
            // Let Baritone's PathExecutor run 1 tick at the goal block so it emits PathEvent.AT_GOAL!
            return -1
        }
        val maxIdx = positions.size - 2
        val startIdx = currentPathPosition.coerceIn(0, maxIdx)
        val endIdx = min(maxIdx, startIdx + MAX_CURSOR_LOOKAHEAD)
        var bestIdx = startIdx
        var bestDistSq = Double.MAX_VALUE
        for (i in startIdx..endIdx) {
            val p = positions[i]
            val dx = (p.x + 0.5) - player.x
            val dy = p.y - player.y
            val dz = (p.z + 0.5) - player.z
            val dSq = dx * dx + dy * dy + dz * dz
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                bestIdx = i
            }
        }
        return bestIdx
    }

    private object Api {
        fun isStationaryInteraction(): Boolean {
            val baritone = BaritoneAPI.getProvider().primaryBaritone
            val behavior = baritone.pathingBehavior
            val isPathing = behavior.isPathing
            val mineActive = baritone.mineProcess.isActive
            val clickLeftForced = mineActive &&
                runCatching { baritone.inputOverrideHandler.isInputForcedDown(Input.CLICK_LEFT) }.getOrDefault(false)
            val requestPause = mineActive &&
                runCatching {
                    baritone.pathingControlManager.mostRecentCommand()
                        .map { it.commandType == PathingCommandType.REQUEST_PAUSE }
                        .orElse(false)
                }.getOrDefault(false)
            val withinMineReach = mineActive && isPlayerWithinMiningGoalReach(behavior.goal)
            return isStationaryInteractionState(
                builderActive = baritone.builderProcess.isActive,
                farmActive = baritone.farmProcess.isActive,
                mineActive = mineActive,
                isPathing = isPathing,
                clickLeftForced = clickLeftForced,
                requestPauseActive = requestPause,
                withinMiningGoalReach = withinMineReach,
            )
        }

        private fun isPlayerWithinMiningGoalReach(goal: Goal?): Boolean {
            val player = mc.player ?: return false
            val level = mc.level ?: return false
            if (goal == null) return false
            if (goal.isInGoal(player.blockX, GroundPlanPolicy.plannerFeetY(player.y), player.blockZ)) return true
            val eye = player.eyePosition
            val subGoals = if (goal is GoalComposite) goal.goals() else arrayOf(goal)
            for (g in subGoals) {
                val pos = (g as? IGoalRenderPos)?.goalPos
                if (pos == null || level.getBlockState(pos).isAir) continue
                if (isWithinMiningGoalReachSq(eye.x, eye.y, eye.z, pos)) return true
            }
            return false
        }

        fun pollTarget(): InterceptedBaritoneTarget? {
            val baritone = BaritoneAPI.getProvider().primaryBaritone
            val rawProc = BaritoneService.rawProcess
            if (rawProc == BaritoneProcess.IDLE || rawProc == BaritoneProcess.ELYTRA) {
                return null
            }
            if (isStationaryInteraction()) {
                val p = mc.player?.blockPosition() ?: BlockPos.ZERO
                return InterceptedBaritoneTarget(
                    process = rawProc,
                    kind = MacroGoalKind.EXACT_BLOCK,
                    x = p.x,
                    y = p.y,
                    z = p.z,
                    mode = InterceptedTargetMode.STATIONARY_INTERACTION,
                )
            }
            val behavior = baritone.pathingBehavior
            val goal = behavior.goal ?: baritone.customGoalProcess.goal
            when (goal) {
                is GoalBlock -> return InterceptedBaritoneTarget(
                    process = rawProc,
                    kind = MacroGoalKind.EXACT_BLOCK,
                    x = goal.x,
                    y = goal.y,
                    z = goal.z,
                )
                is GoalXZ -> return InterceptedBaritoneTarget(
                    process = rawProc,
                    kind = MacroGoalKind.XZ_COLUMN,
                    x = goal.x,
                    y = mc.player?.blockY ?: 64,
                    z = goal.z,
                )
                is GoalYLevel -> return InterceptedBaritoneTarget(
                    process = rawProc,
                    kind = MacroGoalKind.Y_LEVEL,
                    x = mc.player?.blockX ?: 0,
                    y = goal.level,
                    z = mc.player?.blockZ ?: 0,
                )
                is GoalNear -> {
                    val gp = goal.goalPos
                    return InterceptedBaritoneTarget(
                        process = rawProc,
                        kind = MacroGoalKind.NEAR_RADIUS,
                        x = gp.x,
                        y = gp.y,
                        z = gp.z,
                        radius = resolveGoalNearRadius { offset -> goal.isInGoal(gp.x + offset, gp.y, gp.z) },
                    )
                }
                is IGoalRenderPos -> {
                    val gp = goal.goalPos
                    return InterceptedBaritoneTarget(
                        process = rawProc,
                        kind = MacroGoalKind.EXACT_BLOCK,
                        x = gp.x,
                        y = gp.y,
                        z = gp.z,
                    )
                }
            }
            // Composite goals (MineProcess multiple ores, ExploreProcess, FollowProcess): target Baritone's path end
            val pathEnd = behavior.current?.path?.positions()?.lastOrNull() ?: return null
            return InterceptedBaritoneTarget(
                process = rawProc,
                kind = MacroGoalKind.EXACT_BLOCK,
                x = pathEnd.x,
                y = pathEnd.y,
                z = pathEnd.z,
                mode = InterceptedTargetMode.COMPOSITE_PATH_TAIL,
            )
        }

        fun completeGotoGoal() {
            val baritone = BaritoneAPI.getProvider().primaryBaritone
            if (baritone.mineProcess.isActive ||
                baritone.farmProcess.isActive ||
                baritone.builderProcess.isActive ||
                baritone.exploreProcess.isActive ||
                baritone.followProcess.isActive
            ) {
                return
            }
            BaritoneService.onAtGoal()
            val behavior = baritone.pathingBehavior
            if (behavior is baritone.behavior.PathingBehavior) {
                behavior.forceCancel()
            } else {
                behavior.cancelEverything()
            }
        }
    }
}
