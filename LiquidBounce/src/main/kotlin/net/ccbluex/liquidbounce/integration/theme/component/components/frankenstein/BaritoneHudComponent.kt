/*
 * This file is part of MeteorBounce / Frankenstein.
 * Baritone status card: what Baritone is doing, why it is paused or why it failed.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.event.events.BaritoneTaskEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneStatus
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneTransition
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.EvaluationService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleEngine
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleHold
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesService
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.render.engine.type.Color4b

object BaritoneHudComponent : CardHudComponent(
    HudDefaults.BARITONE,
    description = "Shows what Baritone is doing: task, goal, distance, ETA, progress, and why it is paused or failed.",
) {

    private const val FINISHED_SHOWN_MS = 4_000L
    private const val SAFE_RATING = 75
    private const val RISKY_RATING = 40

    private val runningColour = Color4b(16, 185, 129, 200)
    private val pausedColour = Color4b(245, 158, 11, 200)
    private val failedColour = Color4b(239, 68, 68, 200)

    /** Last finished task, shown briefly after Baritone goes idle */
    private var finishedText: String? = null
    private var finishedSuccess = false
    private var finishedAt = 0L

    /** Distance when the current goto started, for its progress bar */
    private var startDistance: Double? = null

    override val isRelevant: Boolean
        get() = ModuleBaritone.enabled

    init {
        registerComponentListen(this)
    }

    @Suppress("unused")
    private val taskHandler = handler<BaritoneTaskEvent> { event ->
        when (event.transition) {
            BaritoneTransition.STARTED -> {
                finishedText = null
                startDistance = null
            }
            BaritoneTransition.GOAL_REACHED, BaritoneTransition.FAILED, BaritoneTransition.CANCELLED -> {
                finishedSuccess = event.transition == BaritoneTransition.GOAL_REACHED
                finishedText = when (event.transition) {
                    BaritoneTransition.GOAL_REACHED -> "Goal reached"
                    BaritoneTransition.FAILED -> event.status.detail() ?: "Task failed"
                    else -> RuleEngine.stoppedBy?.let { "Stopped by rule: $it" } ?: "Stopped"
                }
                finishedAt = System.currentTimeMillis()
            }
            else -> {}
        }
    }

    override fun HudCard.content(): Boolean {
        val status = BaritoneService.status
        val showFinished = !status.isActive && finishedText != null &&
            System.currentTimeMillis() - finishedAt < FINISHED_SHOWN_MS
        if (!status.isActive && !showFinished) return false

        val accent = when {
            showFinished -> if (finishedSuccess) runningColour else failedColour
            status.pausedBy.isNotEmpty() -> pausedColour
            else -> runningColour
        }
        outline = accent
        val accentText = accent.argb or 0xFF000000.toInt()

        title("Baritone", status.owner?.takeIf { status.isActive }?.let { "by $it" })
        text(if (showFinished) finishedText!! else status.headline(), accentText)
        if (!showFinished) {
            status.detail()?.let { text(it, HudCard.MUTED) }
            RuleHold.text(status.pausedBy, null)?.let { text(it, HudCard.WARN) }
        }
        progressOf(status)?.let { bar(it, accentText) }
        rulesRows()
        return true
    }

    /** The rules profile and the last safety rating, coloured by how safe the area is */
    private fun HudCard.rulesRows() {
        row("Profile", RulesService.activeProfile.name)
        val rating = EvaluationService.latest?.rating ?: return
        val colour = when {
            rating >= SAFE_RATING -> HudCard.GOOD
            rating >= RISKY_RATING -> HudCard.WARN
            else -> HudCard.BAD
        }
        row("Safety", "$rating/100", colour)
    }

    private fun progressOf(status: BaritoneStatus): Float? {
        if (!status.isActive) return null
        val total = status.progress?.total
        if (total != null) return (status.progress.done.toFloat() / total).coerceIn(0f, 1f)
        return gotoProgress(status)
    }

    /** Share of the starting distance covered on a goto */
    private fun gotoProgress(status: BaritoneStatus): Float? {
        val distance = status.distance?.takeIf { status.process == BaritoneProcess.GOTO } ?: return null
        val start = startDistance ?: distance.also { startDistance = it }
        return if (start > 0.0) (1.0 - distance / start).toFloat().coerceIn(0f, 1f) else null
    }
}
