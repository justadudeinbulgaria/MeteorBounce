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
package net.ccbluex.liquidbounce.frankenstein.baritone

import net.ccbluex.liquidbounce.frankenstein.elytra.PilotMachine
import kotlin.test.Test
import kotlin.test.assertEquals

class SmartTravelFallbackTest {

    @Test
    fun `takeoff failures degrade cleanly to ground or boat even beyond 192 blocks`() {
        val takeoffFailures = listOf(
            "no take-off spot within 32 blocks",
            "could not reach a take-off spot",
            "could not walk to a take-off spot",
            "could not take off again",
            "could not take off",
            "no fireworks",
            PilotMachine.KEPT_TOUCHING,
        )
        for (reason in takeoffFailures) {
            assertEquals(
                ElytraEndAction.DEGRADE_TO_GROUND_OR_BOAT,
                SmartTravel.decidePostElytraAction(
                    reached = false,
                    failure = reason,
                    atGoalBlock = false,
                    distToGoalHoriz = 650.0,
                    goalAbove = 10.0,
                    totalFireworks = 16,
                    inWater = true,
                ),
                "Expected ground/boat fallback for takeoff failure '$reason'",
            )
        }
    }

    @Test
    fun `exhausted fireworks or worn elytra beyond 192m degrade to ground or boat instead of aborting`() {
        assertEquals(
            ElytraEndAction.DEGRADE_TO_GROUND_OR_BOAT,
            SmartTravel.decidePostElytraAction(
                reached = false,
                failure = "landed early: few fireworks",
                atGoalBlock = false,
                distToGoalHoriz = 520.0,
                goalAbove = 0.0,
                totalFireworks = 0,
                inWater = false,
            ),
        )
        assertEquals(
            ElytraEndAction.DEGRADE_TO_GROUND_OR_BOAT,
            SmartTravel.decidePostElytraAction(
                reached = false,
                failure = "landed early: few fireworks",
                atGoalBlock = false,
                distToGoalHoriz = 400.0,
                goalAbove = 0.0,
                totalFireworks = 2,
                inWater = false,
            ),
        )
        assertEquals(
            ElytraEndAction.DEGRADE_TO_GROUND_OR_BOAT,
            SmartTravel.decidePostElytraAction(
                reached = false,
                failure = "landed early: elytra worn",
                atGoalBlock = false,
                distToGoalHoriz = 450.0,
                goalAbove = 0.0,
                totalFireworks = 32,
                inWater = false,
            ),
        )
    }

    @Test
    fun `normal arrival and near early landing preserve final-mile walk handoff`() {
        assertEquals(
            ElytraEndAction.FINAL_WALK,
            SmartTravel.decidePostElytraAction(
                reached = true,
                failure = null,
                atGoalBlock = false,
                distToGoalHoriz = 18.0,
                goalAbove = 2.0,
                totalFireworks = 12,
                inWater = false,
            ),
        )
        assertEquals(
            ElytraEndAction.FINAL_WALK,
            SmartTravel.decidePostElytraAction(
                reached = false,
                failure = "landed early: few fireworks",
                atGoalBlock = false,
                distToGoalHoriz = 120.0,
                goalAbove = 0.0,
                totalFireworks = 0,
                inWater = false,
            ),
        )
    }

    @Test
    fun `user cancel death world change already-at-goal and sky-pad tower do not degrade`() {
        // User stopped (reached=false, failure=null)
        assertEquals(
            ElytraEndAction.NONE,
            SmartTravel.decidePostElytraAction(
                reached = false,
                failure = null,
                atGoalBlock = false,
                distToGoalHoriz = 400.0,
                totalFireworks = 0,
            ),
        )
        // Fatal failures
        for (fatal in listOf("died", "left the world", "the world changed", "the Baritone module was switched off")) {
            assertEquals(
                ElytraEndAction.NONE,
                SmartTravel.decidePostElytraAction(
                    reached = false,
                    failure = fatal,
                    atGoalBlock = false,
                    distToGoalHoriz = 400.0,
                    totalFireworks = 0,
                ),
            )
        }
        // Already at goal block
        assertEquals(
            ElytraEndAction.NONE,
            SmartTravel.decidePostElytraAction(
                reached = true,
                failure = null,
                atGoalBlock = true,
                distToGoalHoriz = 0.2,
                totalFireworks = 0,
            ),
        )
        // Directly underneath a raised sky-pad (impossible tower)
        assertEquals(
            ElytraEndAction.NONE,
            SmartTravel.decidePostElytraAction(
                reached = false,
                failure = "landed early: away from the goal",
                atGoalBlock = false,
                distToGoalHoriz = 2.0,
                goalAbove = 120.0,
                totalFireworks = 0,
            ),
        )
    }
}
