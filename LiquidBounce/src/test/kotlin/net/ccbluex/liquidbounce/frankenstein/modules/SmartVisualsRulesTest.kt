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
import kotlin.test.Test
import kotlin.test.assertEquals

class SmartVisualsRulesTest {

    private fun situation(
        state: GameState = GameState.IDLE,
        adaptiveHud: Boolean = true,
        combatTargetHudOnly: Boolean = true,
        smartElytraHud: Boolean = true,
        telemetryAlerts: Boolean = true,
        inCombat: Boolean = false,
        lookingAtEnemy: Boolean = false,
        flying: Boolean = false,
        tpsAlert: Boolean = false,
        memoryAlert: Boolean = false,
    ) = SmartVisualsRules.Situation(
        state, adaptiveHud, combatTargetHudOnly, smartElytraHud, telemetryAlerts,
        inCombat, { lookingAtEnemy }, flying, tpsAlert, memoryAlert,
    )

    @Test
    fun `debug cards hide in combat`() {
        val combat = situation(state = GameState.COMBAT)
        assertEquals(0f, SmartVisualsRules.targetOpacity(SmartRole.DEBUG, combat))
        assertEquals(1f, SmartVisualsRules.targetOpacity(SmartRole.DEBUG, situation()))
    }

    @Test
    fun `durability dims outside combat and mining`() {
        assertEquals(0.35f, SmartVisualsRules.targetOpacity(SmartRole.DURABILITY, situation()))
        assertEquals(1f, SmartVisualsRules.targetOpacity(SmartRole.DURABILITY, situation(state = GameState.MINING)))
    }

    @Test
    fun `the target card shows in combat or when looking at an enemy`() {
        assertEquals(0f, SmartVisualsRules.targetOpacity(SmartRole.TARGET, situation()))
        assertEquals(1f, SmartVisualsRules.targetOpacity(SmartRole.TARGET, situation(inCombat = true)))
        assertEquals(1f, SmartVisualsRules.targetOpacity(SmartRole.TARGET, situation(lookingAtEnemy = true)))
    }

    @Test
    fun `the elytra card shows while flying`() {
        assertEquals(0f, SmartVisualsRules.targetOpacity(SmartRole.ELYTRA, situation()))
        assertEquals(1f, SmartVisualsRules.targetOpacity(SmartRole.ELYTRA, situation(flying = true)))
    }

    @Test
    fun `an alert brings telemetry cards to full opacity`() {
        val combat = situation(state = GameState.COMBAT)
        assertEquals(0.4f, SmartVisualsRules.targetOpacity(SmartRole.MEMORY, combat))
        assertEquals(1f, SmartVisualsRules.targetOpacity(SmartRole.MEMORY, situation(state = GameState.COMBAT, memoryAlert = true)))
        assertEquals(0.85f, SmartVisualsRules.targetOpacity(SmartRole.TPS, situation()))
        assertEquals(1f, SmartVisualsRules.targetOpacity(SmartRole.TPS, situation(tpsAlert = true)))
    }

    @Test
    fun `cards without a role and the adaptive HUD off stay fully visible`() {
        assertEquals(1f, SmartVisualsRules.targetOpacity(null, situation(state = GameState.COMBAT)))
        assertEquals(1f, SmartVisualsRules.targetOpacity(SmartRole.DEBUG, situation(state = GameState.COMBAT, adaptiveHud = false)))
    }
}
