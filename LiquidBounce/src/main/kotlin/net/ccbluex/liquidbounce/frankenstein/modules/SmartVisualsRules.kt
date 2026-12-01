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

import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartVisuals.GameState

/** What a HUD card is, for SmartVisuals' visibility rules; set by the card itself */
enum class SmartRole { TARGET, ELYTRA, TPS, MEMORY, DURABILITY, DEBUG }

/**
 * SmartVisuals' visibility rules, separate from the module so they can be checked without a game.
 * Rules address cards by [SmartRole], so a renamed card keeps its rule.
 */
object SmartVisualsRules {

    class Situation(
        val state: GameState,
        val adaptiveHud: Boolean,
        val combatTargetHudOnly: Boolean,
        val smartElytraHud: Boolean,
        val telemetryAlerts: Boolean,
        val inCombat: Boolean,
        /** Asked only by the target rule: it casts a ray */
        val lookingAtEnemy: () -> Boolean,
        val flying: Boolean,
        val tpsAlert: Boolean,
        val memoryAlert: Boolean,
    )

    fun targetOpacity(role: SmartRole?, s: Situation): Float = when (role) {
        null -> 1f
        SmartRole.TARGET -> target(s)
        SmartRole.ELYTRA -> elytra(s)
        SmartRole.TPS -> telemetry(s, alert = s.tpsAlert, combat = 1f, otherwise = 0.85f)
        SmartRole.MEMORY -> telemetry(s, alert = s.memoryAlert, combat = 0.4f, otherwise = 0.9f)
        SmartRole.DURABILITY -> durability(s)
        // Heavy debug cards step aside in a fight
        SmartRole.DEBUG -> if (s.adaptiveHud) visible(s.state != GameState.COMBAT) else 1f
    }

    private fun target(s: Situation) = when {
        s.combatTargetHudOnly -> visible(s.inCombat || s.lookingAtEnemy())
        s.adaptiveHud -> visible(s.state == GameState.COMBAT || s.lookingAtEnemy())
        else -> 1f
    }

    private fun elytra(s: Situation) = when {
        s.smartElytraHud -> visible(s.flying)
        s.adaptiveHud -> visible(s.state == GameState.FLIGHT || s.flying)
        else -> 1f
    }

    /** An alert brings the card to full opacity; otherwise the adaptive HUD dims it by activity */
    private fun telemetry(s: Situation, alert: Boolean, combat: Float, otherwise: Float) = when {
        s.telemetryAlerts && alert -> 1f
        s.adaptiveHud -> if (s.state == GameState.COMBAT) combat else otherwise
        else -> 1f
    }

    private fun durability(s: Situation) = when {
        s.adaptiveHud -> if (s.state == GameState.COMBAT || s.state == GameState.MINING) 1f else 0.35f
        else -> 1f
    }

    private fun visible(condition: Boolean) = if (condition) 1f else 0f
}
