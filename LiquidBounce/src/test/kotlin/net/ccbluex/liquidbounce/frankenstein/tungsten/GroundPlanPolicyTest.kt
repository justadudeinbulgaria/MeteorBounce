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
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GroundPlanPolicyTest {

    private val goal = InterceptedBaritoneTarget(BaritoneProcess.GOTO, MacroGoalKind.EXACT_BLOCK, 100, 64, 0)

    private fun wp(x: Int, place: BlockPos? = null) =
        PlannedMacroWaypoint(x, 64, 0, MacroMoveType.TRAVERSE, false, emptyList(), place, x.toFloat())

    private fun plan(xs: IntRange, reachedGoal: Boolean) =
        MacroPlanData(xs.map { wp(it) }, 10, 1f, 1f, reachedGoal, isPartial = !reachedGoal)

    private fun view(x: Double, index: Int = 0, nearPartialEnd: Boolean = false) =
        ReplanView(goal, index, nearPartialEnd, x + 0.5, 64.0, 0.5)

    @Test
    fun `start Y lifts soul sand and bottom slabs onto the cell above matching native RouteHazards`() {
        // Soul sand is 14/16 high: standing on soul sand at y=63 puts feet at 63.875 -> node y=64
        assertEquals(64, GroundPlanPolicy.plannerFeetY(63.875))
        assertEquals(64, GroundPlanPolicy.plannerFeetY(64.0))
        // Carpet (1/16) and closed bottom trapdoor (3/16) stay inside node y=64
        assertEquals(64, GroundPlanPolicy.plannerFeetY(64.0625))
        assertEquals(64, GroundPlanPolicy.plannerFeetY(64.1875))
        // Bottom slab at y=64 puts feet at 64.5 -> node y=65 so MacroPlanner stands on the slab
        assertEquals(65, GroundPlanPolicy.plannerFeetY(64.5))
    }

    @Test
    fun `a weaker partial replan never replaces a complete route`() {
        val complete = plan(0..100, reachedGoal = true)
        val partial = plan(10..40, reachedGoal = false)
        assertFalse(GroundPlanPolicy.shouldAdoptReplan(complete, partial, view(10.0, index = 10)))
        assertTrue(GroundPlanPolicy.shouldAdoptReplan(complete, plan(10..100, reachedGoal = true), view(10.0, 10)))
    }

    @Test
    fun `a partial replan is adopted when the player left the complete route`() {
        val complete = plan(0..100, reachedGoal = true)
        val partial = plan(10..40, reachedGoal = false)
        // Player knocked 10 blocks sideways from the route
        val strayed = ReplanView(goal, 10, false, 10.5, 64.0, 10.5)
        assertTrue(GroundPlanPolicy.shouldAdoptReplan(complete, partial, strayed))
    }

    @Test
    fun `a partial replan replaces a partial route only when it ends measurably closer to the goal`() {
        val current = plan(0..40, reachedGoal = false)
        assertFalse(GroundPlanPolicy.shouldAdoptReplan(current, plan(5..40, reachedGoal = false), view(5.0, 5)))
        assertTrue(GroundPlanPolicy.shouldAdoptReplan(current, plan(5..60, reachedGoal = false), view(5.0, 5)))
        // Near the end of a partial route any non-empty continuation is taken
        assertTrue(GroundPlanPolicy.shouldAdoptReplan(current, plan(37..39, reachedGoal = false), view(37.0, 37, true)))
        assertFalse(GroundPlanPolicy.shouldAdoptReplan(current, plan(IntRange.EMPTY, reachedGoal = false), view(5.0, 5, true)))
        assertTrue(GroundPlanPolicy.shouldAdoptReplan(null, plan(0..3, reachedGoal = false), view(0.0)))
    }

    @Test
    fun `replans wait for a grounded start and for the active block step to finish`() {
        assertTrue(GroundPlanPolicy.shouldDeferReplan(isInitialPlan = false, stepActive = true, grounded = true))
        assertTrue(GroundPlanPolicy.shouldDeferReplan(isInitialPlan = false, stepActive = false, grounded = false))
        assertTrue(GroundPlanPolicy.shouldDeferReplan(isInitialPlan = true, stepActive = false, grounded = false))
        assertFalse(GroundPlanPolicy.shouldDeferReplan(isInitialPlan = true, stepActive = true, grounded = true))
        assertFalse(GroundPlanPolicy.shouldDeferReplan(isInitialPlan = false, stepActive = false, grounded = true))
    }

    @Test
    fun `a completed step only advances the plan it was built from`() {
        assertEquals(4, GroundPlanPolicy.indexAfterStepCompleted(true, currentIndex = 3, planSize = 10, closestIndex = 1))
        assertEquals(1, GroundPlanPolicy.indexAfterStepCompleted(false, currentIndex = 3, planSize = 10, closestIndex = 1))
        assertEquals(0, GroundPlanPolicy.indexAfterStepCompleted(true, currentIndex = 0, planSize = 0, closestIndex = 0))
        // Completing the final waypoint advances to planSize so waypoints.getOrNull(index) is null (no infinite step loop)
        assertEquals(10, GroundPlanPolicy.indexAfterStepCompleted(true, currentIndex = 9, planSize = 10, closestIndex = 9))
    }

    @Test
    fun `a plan is cut before the placement the hotbar cannot pay for`() {
        val wps = (0..9).map { if (it in 3..7) wp(it, BlockPos(it, 63, 0)) else wp(it) }
        val full = MacroPlanData(wps, 10, 1f, 1f, reachedGoal = true, isPartial = false)
        val clamped = GroundPlanPolicy.clampToPlacementBudget(full, budget = 2)
        // Placements at x=3 and x=4 are paid for; the third placement waypoint (x=5) is cut with everything after
        assertEquals(5, clamped.waypoints.size)
        assertFalse(clamped.reachedGoal)
        assertTrue(clamped.isPartial)
        assertEquals(full, GroundPlanPolicy.clampToPlacementBudget(full, budget = 5))
    }

    @Test
    fun `a kept route the player stopped advancing on gives way to a partial replan`() {
        val complete = plan(0..100, reachedGoal = true)
        val current = plan(0..40, reachedGoal = false)
        // Pressed against something new on the route, still beside it: no waypoint passed for a replan interval
        val stuck = ReplanView(goal, 10, false, 10.5, 64.0, 0.5, stalledTicks = GroundPlanPolicy.STALL_TICKS)
        assertTrue(GroundPlanPolicy.shouldAdoptReplan(complete, plan(10..40, reachedGoal = false), stuck))
        assertTrue(GroundPlanPolicy.shouldAdoptReplan(current, plan(10..40, reachedGoal = false), stuck))
        // Still moving along it: the complete route stays
        val moving = stuck.copy(stalledTicks = GroundPlanPolicy.STALL_TICKS - 1)
        assertFalse(GroundPlanPolicy.shouldAdoptReplan(complete, plan(10..40, reachedGoal = false), moving))
    }

    @Test
    fun `plan progress counts the ticks since the waypoint index or the plan last changed`() {
        val progress = PlanProgress()
        val a = plan(0..10, reachedGoal = true)
        progress.observe(a, 0, tick = 100)
        progress.observe(a, 0, tick = 140)
        assertEquals(40, progress.stalledTicks(140))
        progress.observe(a, 1, tick = 141)
        assertEquals(0, progress.stalledTicks(141))
        progress.observe(plan(0..10, reachedGoal = true), 1, tick = 150)
        assertEquals(0, progress.stalledTicks(150))
    }
}

class InitialPlanBackoffTest {

    @Test
    fun `a failed initial plan retries after a growing delay and reports the failure`() {
        val backoff = InitialPlanBackoff()
        assertTrue(backoff.firstAttempt)
        assertTrue(backoff.ready(100))
        assertEquals(null, backoff.statusLabel)
        backoff.recordFailure(100)
        assertFalse(backoff.firstAttempt)
        assertEquals("NO_ROUTE", backoff.statusLabel)
        assertFalse(backoff.ready(101))
        assertTrue(backoff.ready(105))
        backoff.recordFailure(105)
        assertFalse(backoff.ready(114))
        assertTrue(backoff.ready(115))
    }

    @Test
    fun `the retry delay is bounded and resets for a new goal`() {
        val backoff = InitialPlanBackoff()
        var tick = 0
        repeat(20) {
            backoff.recordFailure(tick)
            while (!backoff.ready(tick)) tick++
        }
        val before = tick
        backoff.recordFailure(tick)
        while (!backoff.ready(tick)) tick++
        assertEquals(InitialPlanBackoff.MAX_DELAY_TICKS, tick - before)
        backoff.reset()
        assertTrue(backoff.firstAttempt)
        assertTrue(backoff.ready(tick))
    }

    @Test
    fun `NO_ROUTE fallback yields to Baritone only when Tungsten has no route or step for a Baritone task`() {
        assertTrue(
            TungstenEngine.shouldYieldForNoRouteFallback(
                hasStandaloneTarget = false,
                hasCurrentPlan = false,
                hasActiveStep = false,
                initialFailures = 1,
            ),
        )
        assertFalse(
            TungstenEngine.shouldYieldForNoRouteFallback(
                hasStandaloneTarget = false,
                hasCurrentPlan = false,
                hasActiveStep = false,
                initialFailures = 0,
            ),
        )
        assertFalse(
            TungstenEngine.shouldYieldForNoRouteFallback(
                hasStandaloneTarget = false,
                hasCurrentPlan = true,
                hasActiveStep = false,
                initialFailures = 2,
            ),
        )
        assertFalse(
            TungstenEngine.shouldYieldForNoRouteFallback(
                hasStandaloneTarget = false,
                hasCurrentPlan = false,
                hasActiveStep = true,
                initialFailures = 2,
            ),
        )
        assertFalse(
            TungstenEngine.shouldYieldForNoRouteFallback(
                hasStandaloneTarget = true,
                hasCurrentPlan = false,
                hasActiveStep = false,
                initialFailures = 2,
            ),
        )
    }
}
