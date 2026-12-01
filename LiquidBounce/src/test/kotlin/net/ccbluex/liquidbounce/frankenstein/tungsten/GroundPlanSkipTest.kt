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

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GroundPlanSkipTest {

    private val goal = InterceptedBaritoneTarget(BaritoneProcess.GOTO, MacroGoalKind.EXACT_BLOCK, 100, 64, 0)

    private fun plan(xs: IntRange, reachedGoal: Boolean) = MacroPlanData(
        xs.map { PlannedMacroWaypoint(it, 64, 0, MacroMoveType.TRAVERSE, false, emptyList(), null, it.toFloat()) },
        10, 1f, 1f, reachedGoal, isPartial = !reachedGoal,
    )

    private fun view(z: Double = 0.5, stalledTicks: Int = 0) =
        ReplanView(goal, 10, false, 10.5, 64.0, z, stalledTicks)

    @Test
    fun `a complete route that is still progressing is kept without a planner call`() {
        val complete = plan(0..100, reachedGoal = true)
        assertTrue(GroundPlanPolicy.shouldSkipPeriodicReplan(complete, view()))
        assertTrue(GroundPlanPolicy.shouldSkipPeriodicReplan(complete, view(stalledTicks = GroundPlanPolicy.STALL_TICKS - 1)))
        assertFalse(GroundPlanPolicy.shouldSkipPeriodicReplan(complete, view(stalledTicks = GroundPlanPolicy.STALL_TICKS)))
        // Knocked 5 blocks sideways off the route
        assertFalse(GroundPlanPolicy.shouldSkipPeriodicReplan(complete, view(z = 5.5)))
        assertFalse(GroundPlanPolicy.shouldSkipPeriodicReplan(plan(0..40, reachedGoal = false), view()))
        assertFalse(GroundPlanPolicy.shouldSkipPeriodicReplan(null, view()))
        assertFalse(GroundPlanPolicy.shouldSkipPeriodicReplan(plan(IntRange.EMPTY, reachedGoal = true), view()))
    }
}
