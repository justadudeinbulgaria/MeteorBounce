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
import baritone.api.pathing.goals.GoalBlock
import baritone.api.pathing.goals.GoalNear
import baritone.api.pathing.goals.GoalXZ
import baritone.api.pathing.goals.GoalYLevel
import baritone.api.utils.interfaces.IGoalRenderPos
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.core.BlockPos
import kotlin.math.hypot
import kotlin.math.min

data class InterceptedBaritoneTarget(
    val process: BaritoneProcess,
    val kind: MacroGoalKind,
    val x: Int,
    val y: Int,
    val z: Int,
    val radius: Int = 0,
    val stationaryInteraction: Boolean = false,
)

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

    @Volatile
    private var testStationaryOverride: Boolean? = null

    @JvmStatic
    fun isInterceptingInput(): Boolean {
        if (!BaritoneService.available || !TungstenNative.isAvailable) return false
        if (!runCatching { ModuleBaritone.TungstenSettings.enabled }.getOrDefault(false)) return false
        if (ElytraPilot.active || BoatPilot.active) return false
        if (isStationaryInteraction()) return false
        return TungstenEngine.ownsGroundMovement
    }

    fun isStationaryInteraction(): Boolean {
        testStationaryOverride?.let { return it }
        if (!BaritoneService.available) return false
        return runCatching { Api.isStationaryInteraction() }.getOrDefault(false)
    }

    fun pollTarget(): InterceptedBaritoneTarget? {
        if (!BaritoneService.available) return null
        if (ElytraPilot.active || BoatPilot.active) return null
        return runCatching { Api.pollTarget() }.getOrNull()
    }

    /**
     * Reads Baritone's active GOTO goal even while a vehicle pilot ([BoatPilot] / [ElytraPilot]) is driving,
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

    @JvmStatic
    fun overridePathExecutorTick(positions: List<BlockPos>, currentPathPosition: Int): Int {
        if (!isInterceptingInput() || positions.size < 2) return -1
        val player = mc.player ?: return -1
        val lastPos = positions.last()
        val distEndHoriz = hypot((lastPos.x + 0.5) - player.x, (lastPos.z + 0.5) - player.z)
        if (player.blockPosition() == lastPos && distEndHoriz <= GOAL_HANDOFF_RADIUS) {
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
            val buildingOrFarming = baritone.builderProcess.isActive || baritone.farmProcess.isActive
            return buildingOrFarming && !baritone.pathingBehavior.isPathing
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
                    stationaryInteraction = true,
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
                        radius = 2,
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
