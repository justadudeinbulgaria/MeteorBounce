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
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.RefreshArrayListEvent
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.goals.GoalTaskManager
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSessionState
import net.ccbluex.liquidbounce.frankenstein.goals.model.PlannerConfig
import java.util.function.Supplier

/**
 * ClickGUI configuration module and panic-cancel switch for Track 3 GoalTask planning and execution.
 *
 * Starts disabled by default; `.mb goal` commands and authorized MCP tools operate via
 * [GoalTaskManager] directly without requiring this module to be toggled on, while toggling
 * this module off immediately cancels any active goal session.
 */
object ModuleGoalPlanner : ClientModule("GoalPlanner", ModuleCategories.PLAYER) {

    val showGoalHud by boolean("ShowGoalHud", true)
        .literalDescription(Supplier { "Display the Goal Progress HUD card while a goal is active or recently finished." })

    val useRememberedChests by boolean("UseRememberedChests", true)
        .literalDescription(Supplier { "Withdraw ingredients from chests you previously opened before gathering from scratch." })

    val allowHostileHunting by boolean("AllowHostileHunting", true)
        .literalDescription(Supplier { "Allow hunting hostile mobs when needed for drops like bones, string, or ender pearls." })

    val preferShearsForWool by boolean("PreferShearsForWool", true)
        .literalDescription(Supplier { "Shear unsheared sheep non-lethally when shears are available instead of killing them." })

    val reclaimWorkstations by boolean("ReclaimWorkstations", true)
        .literalDescription(Supplier { "Mine back temporary crafting tables and furnaces within reach on normal goal completion." })

    val minHuntHealth by float("MinHuntHealth", 12f, 6f..18f)
        .literalDescription(Supplier { "Minimum effective health required before engaging mobs during hunting steps." })

    val maxChestRadius by int("MaxChestRadius", 48, 8..128)
        .literalDescription(Supplier { "Maximum distance in blocks to consider remembered base containers during planning." })

    val huntSearchRadius by int("HuntSearchRadius", 32, 8..64)
        .literalDescription(Supplier { "Maximum horizontal search radius in blocks when locating huntable mobs." })

    val stepStallTimeoutSec by int("StepStallTimeoutSec", 45, 15..180)
        .literalDescription(Supplier { "Seconds a leaf step may run without progress before triggering a retry or replan." })

    init {
        literalDescription(
            Supplier {
                "Hierarchical reactive GoalTask planner (inventory, remembered chests, crafting, smelting, " +
                    "mining, and safe mob hunting) with SurvivalSupervisor preemption. Toggle off to cancel active goals."
            },
        )
    }

    override val tag: String?
        get() {
            val status = GoalTaskManager.statusSnapshot()
            return when (status.state) {
                GoalSessionState.RUNNING -> status.goalLabel.ifBlank { "Running" }
                GoalSessionState.PAUSED_SURVIVAL -> "Survival Pause"
                GoalSessionState.RECLAIMING -> "Reclaiming"
                GoalSessionState.PAUSED_USER -> "Paused"
                else -> null
            }
        }

    override fun onEnabled() {
        EventManager.callEvent(RefreshArrayListEvent)
    }

    override fun onDisabled() {
        val state = GoalTaskManager.statusSnapshot().state
        val hasActiveGoal = state == GoalSessionState.RUNNING ||
            state == GoalSessionState.PAUSED_SURVIVAL ||
            state == GoalSessionState.RECLAIMING ||
            state == GoalSessionState.PAUSED_USER
        if (hasActiveGoal) {
            GoalTaskManager.cancel("ModuleGoalPlanner disabled")
        }
        EventManager.callEvent(RefreshArrayListEvent)
    }

    fun toPlannerConfig(): PlannerConfig = PlannerConfig(
        useRememberedChests = useRememberedChests,
        allowHostileHunting = allowHostileHunting,
        preferShearsForWool = preferShearsForWool,
        reclaimWorkstations = reclaimWorkstations,
        minHuntHealth = minHuntHealth,
        maxChestRadius = maxChestRadius,
        huntSearchRadius = huntSearchRadius,
        stepStallTimeoutSec = stepStallTimeoutSec,
    )
}
