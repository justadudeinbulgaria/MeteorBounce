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
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.frankenstein.goals.GoalTaskManager
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNode
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalNodeStatus
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSessionState
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalStatusSnapshot
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleGoalPlanner
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.render.engine.type.Color4b

/**
 * Pure presentation logic for [GoalProgressHudComponent], decoupled from Minecraft/ModuleHud
 * initialization so unit tests can assert visibility, badges, and progress cleanly.
 */
internal object GoalProgressCardModel {

    const val FINISHED_DISPLAY_MS = 15_000L
    const val MAX_CHECKLIST_STEPS = 4

    fun shouldDisplay(status: GoalStatusSnapshot, nowMs: Long): Boolean = when (status.state) {
        GoalSessionState.IDLE -> false
        GoalSessionState.RUNNING,
        GoalSessionState.PAUSED_SURVIVAL,
        GoalSessionState.RECLAIMING,
        GoalSessionState.PAUSED_USER -> true
        GoalSessionState.COMPLETED,
        GoalSessionState.FAILED,
        GoalSessionState.CANCELLED -> status.updatedAtMs > 0L && (nowMs - status.updatedAtMs) in 0L..FINISHED_DISPLAY_MS
    }

    fun badgeFor(state: GoalSessionState): Pair<String, Int> = when (state) {
        GoalSessionState.RUNNING -> "Running" to HudCard.GOOD
        GoalSessionState.PAUSED_SURVIVAL -> "Survival Pause" to HudCard.WARN
        GoalSessionState.RECLAIMING -> "Reclaiming" to HudCard.INFO
        GoalSessionState.PAUSED_USER -> "Paused" to HudCard.WARN
        GoalSessionState.COMPLETED -> "Done" to HudCard.GOOD
        GoalSessionState.FAILED -> "Failed" to HudCard.BAD
        GoalSessionState.CANCELLED -> "Cancelled" to HudCard.MUTED
        GoalSessionState.IDLE -> "Idle" to HudCard.MUTED
    }

    fun progressFraction(status: GoalStatusSnapshot): Float {
        if (status.state == GoalSessionState.COMPLETED) return 1f
        val total = status.totalSteps.coerceAtLeast(status.completedSteps)
        if (total <= 0) return 0f
        return (status.completedSteps.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    }

    fun stepStyle(
        step: GoalNode,
        activeId: String?,
        state: GoalSessionState,
        badgeColor: Int,
    ): Triple<String, Int, Int> = when {
        state == GoalSessionState.COMPLETED || step.status == GoalNodeStatus.DONE ->
            Triple("[v]", HudCard.GOOD, HudCard.MUTED)
        step.status == GoalNodeStatus.BLOCKED ->
            Triple("[!]", HudCard.BAD, HudCard.BAD)
        step.id == activeId ->
            Triple("[>]", badgeColor, HudCard.VALUE)
        else ->
            Triple("[ ]", HudCard.MUTED, HudCard.MUTED)
    }
}

/**
 * Displays active or recently finished [GoalTaskManager] progress using the Cosmic Console HUD
 * card palette (obsidian-violet with emerald/amber/rose status accents).
 */
internal object GoalProgressHudComponent : CardHudComponent(
    HudDefaults.GOALS,
    description = "Shows GoalPlanner state, progress, active step, and upcoming checklist while a goal is active.",
) {

    private val doneOutline = Color4b(52, 211, 153, 200)
    private val warnOutline = Color4b(251, 191, 36, 200)
    private val failOutline = Color4b(248, 113, 113, 200)

    override val isRelevant: Boolean
        get() = ModuleGoalPlanner.showGoalHud

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val status = GoalTaskManager.statusSnapshot()
        if (!GoalProgressCardModel.shouldDisplay(status, System.currentTimeMillis())) return false

        val (badge, badgeColor) = GoalProgressCardModel.badgeFor(status.state)
        outline = outlineFor(status.state)

        if (ModuleHud.NativeCards.showTitles) {
            title("Goal", badge, badgeColor)
        } else {
            row("Goal", badge, badgeColor)
        }

        val total = status.totalSteps.coerceAtLeast(status.completedSteps)
        val goalText = status.goalLabel.ifBlank { "Active Goal" }
        row(goalText, "${status.completedSteps}/$total", HudCard.VALUE)
        bar(GoalProgressCardModel.progressFraction(status), badgeColor)

        renderActiveStep(status, badgeColor)
        renderChecklist(status, badgeColor)
        return true
    }

    private fun outlineFor(state: GoalSessionState): Color4b? = when (state) {
        GoalSessionState.COMPLETED -> doneOutline
        GoalSessionState.PAUSED_SURVIVAL, GoalSessionState.PAUSED_USER -> warnOutline
        GoalSessionState.FAILED -> failOutline
        else -> null
    }

    private fun HudCard.renderActiveStep(status: GoalStatusSnapshot, badgeColor: Int) {
        if (status.state == GoalSessionState.FAILED && !status.lastError.isNullOrBlank()) {
            text(status.lastError, HudCard.BAD)
            return
        }
        val activeStep = status.activeStepLabel
        val detail = status.activeStepDetail
        if (!activeStep.isNullOrBlank()) {
            tagged("Now", badgeColor, activeStep, HudCard.VALUE)
            if (!detail.isNullOrBlank() && detail != activeStep) {
                text(detail, HudCard.MUTED)
            }
        } else if (!detail.isNullOrBlank()) {
            text(detail, HudCard.MUTED)
        }
    }

    private fun HudCard.renderChecklist(status: GoalStatusSnapshot, badgeColor: Int) {
        val steps = status.plan?.orderedLeafSteps.orEmpty().take(GoalProgressCardModel.MAX_CHECKLIST_STEPS)
        val activeId = status.plan?.activeLeaf?.id
        for (step in steps) {
            val (marker, markerColor, labelColor) = GoalProgressCardModel.stepStyle(step, activeId, status.state, badgeColor)
            tagged(marker, markerColor, step.label, labelColor)
        }
    }
}
