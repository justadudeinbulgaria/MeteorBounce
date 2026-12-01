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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SmartTravelTest {

    private val readyCtx = TravelContext(
        horizontalDistance = 450.0,
        elytraMinDistance = 200,
        elytraNativeAvailable = true,
        baritoneModuleEnabled = true,
        wornElytraPercent = 85,
        bestSpareElytraPercent = 0,
        autoEquipElytra = true,
        hotbarFireworks = 16,
        totalFireworks = 16,
        canReachTakeoff = true,
        criticalDanger = false,
    )

    @Test
    fun `long trip with elytra fireworks and takeoff clearance picks ElytraThenWalk`() {
        val dec = SmartTravel.decide(readyCtx)
        val fly = assertIs<TravelDecision.ElytraThenWalk>(dec)
        assertFalse(fly.needEquipElytra)
        assertFalse(fly.needHotbarFireworks)
        assertTrue(fly.estimatedRockets >= 10)
    }

    @Test
    fun `spare elytra and inventory fireworks are staged when autoEquipElytra is enabled`() {
        val staged = SmartTravel.decide(
            readyCtx.copy(wornElytraPercent = 0, bestSpareElytraPercent = 90, hotbarFireworks = 0, totalFireworks = 32)
        )
        val fly = assertIs<TravelDecision.ElytraThenWalk>(staged)
        assertTrue(fly.needEquipElytra)
        assertTrue(fly.needHotbarFireworks)

        val disabled = SmartTravel.decide(
            readyCtx.copy(wornElytraPercent = 0, bestSpareElytraPercent = 90, autoEquipElytra = false)
        )
        assertIs<TravelDecision.GroundOrBoat>(disabled)
    }

    @Test
    fun `short distance low rockets critical danger or blocked ceiling falls back to GroundOrBoat`() {
        assertIs<TravelDecision.GroundOrBoat>(SmartTravel.decide(readyCtx.copy(horizontalDistance = 120.0)))
        assertIs<TravelDecision.GroundOrBoat>(SmartTravel.decide(readyCtx.copy(totalFireworks = 2, hotbarFireworks = 2)))
        assertIs<TravelDecision.GroundOrBoat>(SmartTravel.decide(readyCtx.copy(criticalDanger = true)))
        assertIs<TravelDecision.GroundOrBoat>(SmartTravel.decide(readyCtx.copy(canReachTakeoff = false)))
    }

    @Test
    fun `final-mile walk chains until standing on exact goal block including early safe landings`() {
        // Landed 14m away -> chains walk
        assertTrue(
            SmartTravel.shouldChainFinalWalk(
                reachedFlight = true,
                landedEarly = false,
                cancelledOrHardFailed = false,
                atGoalBlock = false,
                distToGoalHoriz = 14.0,
            )
        )
        // Landed 1.1m..3.4m away on an adjacent block -> MUST still chain walk onto exact target block
        assertTrue(
            SmartTravel.shouldChainFinalWalk(
                reachedFlight = true,
                landedEarly = false,
                cancelledOrHardFailed = false,
                atGoalBlock = false,
                distToGoalHoriz = 1.13,
            )
        )
        // Already centered on the exact target block -> no extra walk needed
        assertFalse(
            SmartTravel.shouldChainFinalWalk(
                reachedFlight = true,
                landedEarly = false,
                cancelledOrHardFailed = false,
                atGoalBlock = true,
                distToGoalHoriz = 0.25,
            )
        )
        // Landed early due to reserve rockets 90m out -> chains ground walk to finish trip
        assertTrue(
            SmartTravel.shouldChainFinalWalk(
                reachedFlight = false,
                landedEarly = true,
                cancelledOrHardFailed = false,
                atGoalBlock = false,
                distToGoalHoriz = 90.0,
            )
        )
        // User cancel or fatal failure -> never chains walk
        assertFalse(
            SmartTravel.shouldChainFinalWalk(
                reachedFlight = false,
                landedEarly = false,
                cancelledOrHardFailed = true,
                atGoalBlock = false,
                distToGoalHoriz = 12.0,
            )
        )
        // Way beyond ground final-mile handoff radius -> does not chain
        assertFalse(
            SmartTravel.shouldChainFinalWalk(
                reachedFlight = false,
                landedEarly = true,
                cancelledOrHardFailed = false,
                atGoalBlock = false,
                distToGoalHoriz = 260.0,
            )
        )
    }

    @Test
    fun `a landing far below or above the goal is not handed to a ground walk`() {
        // Down under a raised goal pad: a 133-block tower is no final walk
        assertFalse(
            SmartTravel.shouldChainFinalWalk(
                reachedFlight = true,
                cancelledOrHardFailed = false,
                distToGoalHoriz = 1.2,
                goalAbove = 133.0,
            )
        )
        assertFalse(
            SmartTravel.shouldChainFinalWalk(
                reachedFlight = false,
                landedEarly = true,
                cancelledOrHardFailed = false,
                distToGoalHoriz = 60.0,
                goalAbove = 40.0,
            )
        )
        // A few blocks of climb is still a walk
        assertTrue(
            SmartTravel.shouldChainFinalWalk(
                reachedFlight = true,
                cancelledOrHardFailed = false,
                distToGoalHoriz = 3.0,
                goalAbove = 4.0,
            )
        )
    }

    @Test
    fun `a goal far below the landing still gets the final walk, which can dig down to it`() {
        // A base at y 12 under a surface landing at y 72: the walk digs down, so it is chained
        val below = SmartTravel.goalAbove(BaritoneGoal.Block(0, 12, 0), playerY = 72.0)
        assertEquals(-60.0, below)
        assertTrue(
            SmartTravel.shouldChainFinalWalk(
                reachedFlight = true,
                cancelledOrHardFailed = false,
                distToGoalHoriz = 1.0,
                goalAbove = below,
            )
        )
        // Far above it is a tower, not a walk; a column goal has no height to miss
        assertFalse(
            SmartTravel.shouldChainFinalWalk(
                reachedFlight = true,
                cancelledOrHardFailed = false,
                distToGoalHoriz = 1.0,
                goalAbove = SmartTravel.goalAbove(BaritoneGoal.Block(0, 200, 0), playerY = 67.0),
            )
        )
        assertEquals(0.0, SmartTravel.goalAbove(BaritoneGoal.XZ(0, 0), playerY = 67.0))
    }

    @Test
    fun `the feed line names what was staged`() {
        assertEquals("Elytra equipped, 6 rockets staged", travelActionText(equipped = true, stagedRockets = 6))
        assertEquals("Elytra equipped", travelActionText(equipped = true, stagedRockets = 0))
        assertEquals("6 rockets staged", travelActionText(equipped = false, stagedRockets = 6))
        assertEquals("Elytra flight started", travelActionText(equipped = false, stagedRockets = 0))
    }

    @Test
    fun `the final walk counts as pending for three seconds after the hand-off, and not without one`() {
        assertFalse(finalWalkHandoffRecent(handoffAtMs = 0L, nowMs = 1_000L))
        assertTrue(finalWalkHandoffRecent(handoffAtMs = 10_000L, nowMs = 10_000L))
        assertTrue(finalWalkHandoffRecent(handoffAtMs = 10_000L, nowMs = 12_999L))
        assertFalse(finalWalkHandoffRecent(handoffAtMs = 10_000L, nowMs = 13_000L))
    }
}
