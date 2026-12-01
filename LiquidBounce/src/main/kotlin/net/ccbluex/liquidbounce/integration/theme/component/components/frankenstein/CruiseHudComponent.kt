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
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone.CruiseSettings
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseController
import net.ccbluex.liquidbounce.frankenstein.cruise.CruisePhase
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseView
import net.ccbluex.liquidbounce.frankenstein.cruise.TripView
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults

/**
 * The trip while Cruise rides along: who drives, where to, how far and how fast, what happened on
 * the way and how to take the controls back. Hidden while no cruise runs, except to say that
 * FreeCam or FreeLook keeps it off during a task. It only shows what [CruiseController.view] reports.
 */
internal object CruiseHudComponent : CardHudComponent(
    HudDefaults.CRUISE,
    description = "Shows trip time, distance, speed and statistics while Cruise rides along with an automation task.",
) {

    override val isRelevant: Boolean
        get() = CruiseSettings.enabled

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val phase = CruiseController.phase
        val view = CruiseController.view()
        // Idle, or Cruise is not concerned: nothing to show
        val status = view.status ?: return false
        // The status is the card's main content, so it gets a row of its own when titles are off
        if (ModuleHud.NativeCards.showTitles) {
            title("Cruise", status, statusColor(phase))
        } else {
            row("Cruise", status, statusColor(phase))
        }
        val trip = view.trip
        if (phase != CruisePhase.OFF && trip != null) {
            tripRows(view, trip, phase == CruisePhase.PAUSED)
        }
        return true
    }

    /**
     * The rows of [CruiseCardRows], with the thin progress bar under the rows that tell where the trip
     * stands. A low screen gets the compact card, which ends above the hotbar, hearts and armour.
     */
    private fun HudCard.tripRows(view: CruiseView, trip: TripView, paused: Boolean) {
        val now = System.currentTimeMillis()
        val compact = CruiseCardRows.compact(mc.window.guiScaledHeight.toFloat())
        val rows = if (compact) {
            CruiseCardRows.compactRows(view, trip, paused, now)
        } else {
            CruiseCardRows.rows(view, trip, paused, now)
        }
        val aboveBar = if (compact) CruiseCardRows.COMPACT_ROWS_ABOVE_BAR else CruiseCardRows.ROWS_ABOVE_BAR
        for ((index, row) in rows.withIndex()) {
            if (index == aboveBar) {
                trip.progress?.let { bar(it, HudCard.GOOD, CruiseCardRows.BAR_HEIGHT) }
            }
            text(row.text, toneColor(row.tone))
        }
    }

    private fun toneColor(tone: CruiseRowTone): Int = when (tone) {
        CruiseRowTone.VALUE -> HudCard.VALUE
        CruiseRowTone.MUTED -> HudCard.MUTED
        CruiseRowTone.WARN -> HudCard.WARN
    }

    private fun statusColor(phase: CruisePhase): Int = when (phase) {
        CruisePhase.ENGAGED, CruisePhase.HOLDING -> HudCard.GOOD
        CruisePhase.STOPPED -> HudCard.MUTED
        CruisePhase.PAUSED, CruisePhase.LANDING, CruisePhase.OFF -> HudCard.WARN
    }
}
