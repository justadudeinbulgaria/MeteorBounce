/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartActions
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomation
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartCardModel
import net.ccbluex.liquidbounce.frankenstein.smart.automation.actionParts
import net.ccbluex.liquidbounce.frankenstein.smart.automation.smartCardModel
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.Throttled

/**
 * Smart Automation at a glance: master, Unsafe and pause state, the situation and what smart
 * features did lately. Hidden while the master is off and nothing happened in the last minute.
 * It only shows state; what to show is decided in [smartCardModel].
 */
internal object SmartAutomationHudComponent : CardHudComponent(
    HudDefaults.SMART,
    description = "Shows Smart Automation: master, Unsafe and pause state, your situation and recent automatic actions.",
) {

    /** Holds a model that may be null: [Throttled] recomputes every frame while its value is null. */
    private class Frame(val model: SmartCardModel?)

    private val frame = Throttled {
        Frame(smartCardModel(SmartAutomation.view(), SmartActions.feed.snapshot(), System.currentTimeMillis()))
    }

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val model = frame.get().model ?: return false
        // The status is the card's main content, so it gets a row of its own when titles are off
        if (ModuleHud.NativeCards.showTitles) {
            title("Smart", model.status, statusColor(model.status))
        } else {
            row("Smart", model.status, statusColor(model.status))
        }
        row("Situation", "${model.activity} · ${model.danger}", dangerColor(model.danger))
        if (model.unsafe) row("Unsafe", "allowed", HudCard.WARN)
        // A row fits its value first and cuts the label, so a long action text never hides its age
        model.actions.forEach {
            val (text, age) = actionParts(it)
            row(text, age, HudCard.MUTED)
        }
        return true
    }

    private fun statusColor(status: String): Int = when (status) {
        "On" -> HudCard.GOOD
        "Off" -> HudCard.MUTED
        else -> HudCard.WARN
    }

    private fun dangerColor(danger: String): Int = when (danger) {
        "CRITICAL" -> HudCard.BAD
        "ELEVATED" -> HudCard.WARN
        else -> HudCard.VALUE
    }
}
