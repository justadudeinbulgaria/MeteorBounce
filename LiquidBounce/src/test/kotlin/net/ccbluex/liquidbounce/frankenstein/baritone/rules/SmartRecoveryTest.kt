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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SmartRecoveryTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `a pathing rubberband between 0_5 and 32 blocks marks ahead step and replans`() {
        val tracker = LagbackTracker()
        val first = tracker.onTeleport(
            setbackDist = 2.4, activeUnpaused = true, ticksSinceWorldChange = 100,
            aheadX = 12, aheadY = 64, aheadZ = -8, nowMs = 1_000L
        )
        val act1 = assertIs<RecoveryAction.MarkAndReplan>(first)
        assertEquals(12, act1.x)
        assertFalse(act1.suppressRiskyMoves)

        // Second lagback within 15s suppresses risky movement links for 30s
        val second = tracker.onTeleport(
            setbackDist = 1.8, activeUnpaused = true, ticksSinceWorldChange = 120,
            aheadX = 12, aheadY = 64, aheadZ = -8, nowMs = 8_000L
        )
        val act2 = assertIs<RecoveryAction.MarkAndReplan>(second)
        assertTrue(act2.suppressRiskyMoves)
        assertTrue(tracker.isSuppressingLinks(20_000L))
        assertFalse(tracker.isSuppressingLinks(40_000L))
    }

    @Test
    fun `portal teleports world joins tiny nudges and paused states are ignored`() {
        val tracker = LagbackTracker()
        assertEquals(RecoveryAction.None, tracker.onTeleport(120.0, true, 100, 0, 64, 0, 1_000L))
        assertEquals(RecoveryAction.None, tracker.onTeleport(0.2, true, 100, 0, 64, 0, 1_000L))
        assertEquals(RecoveryAction.None, tracker.onTeleport(3.0, false, 100, 0, 64, 0, 1_000L))
        assertEquals(RecoveryAction.None, tracker.onTeleport(3.0, true, 15, 0, 64, 0, 1_000L))
    }

    /** Stands still at (10, 64, 10) with a path ahead for [ticks] ticks from [fromMs]; the last tick's action */
    private fun standStill(tracker: LagbackTracker, ticks: Int, fromMs: Long = 0L): RecoveryAction {
        var last: RecoveryAction = RecoveryAction.None
        for (t in 1..ticks) {
            last = tracker.onTick(
                10.0, 64.0, 10.0,
                activeUnpausedWalk = true,
                hasUpcomingPath = true,
                nowMs = fromMs + t * 50L,
            )
        }
        return last
    }

    @Test
    fun `60 ticks without 0_6m progress replan once, without marking the waypoint ahead`() {
        val tracker = LagbackTracker()
        assertEquals(RecoveryAction.None, standStill(tracker, 59))
        // A stall is not a setback: the next waypoint gets no avoid zone, the route is only planned again
        val act = assertIs<RecoveryAction.Replan>(standStill(tracker, 1, fromMs = 59 * 50L))
        assertFalse(act.suppressRiskyMoves)
        // Next tick resets stall counter instead of spamming every tick
        assertEquals(RecoveryAction.None, standStill(tracker, 1, fromMs = 60 * 50L))
    }

    @Test
    fun `a stall while lagbacks suppress risky moves keeps them suppressed and still marks nothing`() {
        val tracker = LagbackTracker()
        tracker.onTeleport(2.0, true, 100, 12, 64, -8, 0L)
        assertIs<RecoveryAction.MarkAndReplan>(tracker.onTeleport(2.0, true, 100, 12, 64, -8, 1_000L))
        val act = assertIs<RecoveryAction.Replan>(standStill(tracker, 60, fromMs = 1_000L))
        assertTrue(act.suppressRiskyMoves)
    }

    @Test
    fun `disabling SmartRecovery clears recovery overrides and AwarenessService suppressedLinks`() {
        try {
            SmartRecovery.enabled = true
            RuleOverrides.setLayer("recovery", mapOf("allowParkour" to { "false" }))
            AwarenessService.suppressedLinks = setOf("step", "waterWalk")
            assertEquals(setOf("step", "waterWalk"), AwarenessService.suppressedLinks)
            assertTrue(RuleOverrides.layerSettings["recovery"].orEmpty().isNotEmpty())

            SmartRecovery.enabled = false

            assertTrue(AwarenessService.suppressedLinks.isEmpty())
            assertTrue(RuleOverrides.layerSettings["recovery"].orEmpty().isEmpty())
        } finally {
            SmartRecovery.enabled = true
            SmartRecovery.reset()
        }
    }

    @Test
    fun `disabling RuleEngine releases active rule pauses in BaritonePauseArbiter`() {
        try {
            RuleEngine.enabled = true
            RuleEngine.holdPauseForTest("Danger pause")
            assertTrue(BaritonePauseArbiter.isHeldBy(RuleHold.OWNER_PREFIX + "Danger pause"))

            RuleEngine.enabled = false

            assertFalse(BaritonePauseArbiter.isHeldBy(RuleHold.OWNER_PREFIX + "Danger pause"))
        } finally {
            RuleEngine.releaseAllPauses()
            RuleEngine.enabled = true
        }
    }

    @Test
    fun `RulesService pathHitsZones detects Tungsten route entering a danger zone while ignoring player start zone`() {
        val zone = Zone.box(
            id = "z1",
            name = "Lava",
            dimension = "minecraft:overworld",
            x1 = 10,
            y1 = 60,
            z1 = 10,
            x2 = 15,
            y2 = 70,
            z2 = 15,
            mode = ZoneMode.FORBID,
        )
        val path = listOf(BlockPos(5, 64, 5), BlockPos(12, 64, 12), BlockPos(20, 64, 20))

        assertTrue(
            RulesService.pathHitsZones(
                path = path,
                zones = listOf(zone),
                dimension = "minecraft:overworld",
                playerPos = BlockPos(0, 64, 0),
            ),
        )
        // Starting inside the zone must not trigger an infinite replan loop while walking out
        assertFalse(
            RulesService.pathHitsZones(
                path = path,
                zones = listOf(zone),
                dimension = "minecraft:overworld",
                playerPos = BlockPos(12, 64, 12),
            ),
        )
        // Wrong dimension is ignored
        assertFalse(
            RulesService.pathHitsZones(
                path = path,
                zones = listOf(zone),
                dimension = "minecraft:the_nether",
                playerPos = BlockPos(0, 64, 0),
            ),
        )
    }
}
