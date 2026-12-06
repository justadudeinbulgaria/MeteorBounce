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

package net.ccbluex.liquidbounce.frankenstein.anticheat

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SetbackWatchdogTest {

    private fun candidate(
        name: String,
        isMovementCategory: Boolean = true,
        isHighRisk: Boolean = true,
        isFlaggable: Boolean = true,
        lastEnabledMs: Long = 0L
    ): ActiveModuleCandidate = ActiveModuleCandidate(
        name = name,
        isMovementCategory = isMovementCategory,
        isHighRisk = isHighRisk,
        isFlaggable = isFlaggable,
        lastEnabledMs = lastEnabledMs
    )

    private fun runConcurrencyWorker(
        worker: Int,
        iterations: Int,
        filter: TeleportContextFilter,
        tracker: SetbackCulpritTracker,
        candidates: List<ActiveModuleCandidate>
    ) {
        for (i in 1..iterations) {
            val now = 100_000L + (worker * iterations + i) * 10L
            if (i % 10 == 0) filter.onEnderPearlUsed(now)
            if (i % 25 == 0) filter.onRespawn(now)
            filter.evaluate(nowMs = now, playerTickCount = 100, distance = 1.5)
            tracker.onModuleEnabled("Speed", nowMs = now)
            tracker.setExempt("Step", i % 2 == 0)
            tracker.rankCulprit(candidates, nowMs = now)
            tracker.onRealSetback(nowMs = now, deltaDistance = 1.2, activeCandidates = candidates, autoResumeCooldownMs = 1_000L)
            tracker.pollDueResumes(nowMs = now + 2_000L)
            tracker.getFlagRatePerMinute(nowMs = now)
            tracker.getRecentEvents()
        }
    }

    // --- TeleportContextFilter ---

    @Test
    fun `ignores login tick grace and respawn or world-change time grace`() {
        val filter = TeleportContextFilter()
        val tick30 = filter.evaluate(nowMs = 10_000L, playerTickCount = 30, distance = 1.5)
        assertFalse(tick30.isRealSetback)
        assertEquals(TeleportIgnoreReason.LOGIN_OR_RESPAWN_GRACE, tick30.ignoreReason)
        assertTrue(filter.evaluate(nowMs = 10_050L, playerTickCount = 31, distance = 1.5).isRealSetback)

        filter.onLoginOrWorldChange(nowMs = 20_000L)
        assertEquals(TeleportIgnoreReason.LOGIN_OR_RESPAWN_GRACE, filter.evaluate(nowMs = 21_000L, playerTickCount = 100, distance = 2.0).ignoreReason)
        assertEquals(TeleportIgnoreReason.LOGIN_OR_RESPAWN_GRACE, filter.evaluate(nowMs = 22_500L, playerTickCount = 120, distance = 2.0).ignoreReason)
        assertTrue(filter.evaluate(nowMs = 22_501L, playerTickCount = 121, distance = 2.0).isRealSetback)

        filter.onRespawn(nowMs = 30_000L)
        assertEquals(TeleportIgnoreReason.LOGIN_OR_RESPAWN_GRACE, filter.evaluate(nowMs = 32_000L, playerTickCount = 200, distance = 0.8).ignoreReason)
        assertTrue(filter.evaluate(nowMs = 32_501L, playerTickCount = 201, distance = 0.8).isRealSetback)
        assertEquals(4, filter.ignoredTeleportsCount)
    }

    @Test
    fun `ender pearl, chorus fruit, and bed wake windows consume once and expire`() {
        val filter = TeleportContextFilter()

        filter.onEnderPearlUsed(nowMs = 10_000L)
        assertEquals(TeleportIgnoreReason.ENDER_PEARL, filter.evaluate(nowMs = 11_200L, playerTickCount = 100, distance = 28.0).ignoreReason)
        assertTrue(filter.evaluate(nowMs = 11_300L, playerTickCount = 102, distance = 1.4).isRealSetback)
        filter.onEnderPearlUsed(nowMs = 20_000L)
        assertTrue(filter.evaluate(nowMs = 23_501L, playerTickCount = 200, distance = 2.0).isRealSetback)

        filter.onChorusFruitConsumed(nowMs = 30_000L)
        assertEquals(TeleportIgnoreReason.CHORUS_FRUIT, filter.evaluate(nowMs = 30_800L, playerTickCount = 300, distance = 6.5).ignoreReason)
        assertTrue(filter.evaluate(nowMs = 30_900L, playerTickCount = 302, distance = 1.2).isRealSetback)
        filter.onChorusFruitConsumed(nowMs = 35_000L)
        assertTrue(filter.evaluate(nowMs = 36_501L, playerTickCount = 350, distance = 1.2).isRealSetback)

        filter.onBedWake(nowMs = 40_000L)
        assertEquals(TeleportIgnoreReason.BED_WAKE, filter.evaluate(nowMs = 40_500L, playerTickCount = 400, distance = 1.0).ignoreReason)
        assertTrue(filter.evaluate(nowMs = 40_600L, playerTickCount = 402, distance = 1.0).isRealSetback)
        filter.onBedWake(nowMs = 45_000L)
        assertTrue(filter.evaluate(nowMs = 46_001L, playerTickCount = 450, distance = 1.0).isRealSetback)
        assertEquals(3, filter.ignoredTeleportsCount)
    }

    @Test
    fun `large teleports, forced-rotation gating, dead or spectator, and reset classify accurately`() {
        val filter = TeleportContextFilter()
        assertEquals(TeleportIgnoreReason.LARGE_TELEPORT, filter.evaluate(nowMs = 10_000L, playerTickCount = 100, distance = 16.01).ignoreReason)
        assertTrue(filter.evaluate(nowMs = 10_100L, playerTickCount = 102, distance = 16.0).isRealSetback)
        assertTrue(filter.evaluate(nowMs = 10_200L, playerTickCount = 104, distance = 0.15, forcedRotationOnly = true).isRealSetback)
        assertEquals(
            TeleportIgnoreReason.LARGE_TELEPORT,
            filter.evaluate(nowMs = 10_300L, playerTickCount = 106, distance = 32.0, forcedRotationOnly = true).ignoreReason
        )
        assertTrue(
            TeleportContextFilter(largeTeleportDistance = 0.1)
                .evaluate(nowMs = 10_200L, playerTickCount = 104, distance = 0.25, forcedRotationOnly = true).isRealSetback
        )

        // Dead/spectator does not consume pending pearl window; world change clears stale pearl; reset clears count
        filter.onEnderPearlUsed(nowMs = 20_000L)
        assertEquals(
            TeleportIgnoreReason.DEAD_OR_SPECTATOR,
            filter.evaluate(nowMs = 20_200L, playerTickCount = 200, distance = 3.0, isDeadOrSpectator = true).ignoreReason
        )
        assertEquals(TeleportIgnoreReason.ENDER_PEARL, filter.evaluate(nowMs = 20_400L, playerTickCount = 204, distance = 3.0).ignoreReason)
        assertEquals(4, filter.ignoredTeleportsCount)

        filter.onEnderPearlUsed(nowMs = 30_000L)
        filter.onLoginOrWorldChange(nowMs = 30_100L)
        assertTrue(filter.evaluate(nowMs = 32_700L, playerTickCount = 300, distance = 2.0).isRealSetback)

        filter.reset()
        assertEquals(0, filter.ignoredTeleportsCount)
        assertTrue(filter.evaluate(nowMs = 30_200L, playerTickCount = 300, distance = 2.0).isRealSetback)
    }

    @Test
    fun `filter handles backward clock skew and does not consume pearl or chorus on in-place forced rotation`() {
        val filter = TeleportContextFilter()

        // Minor negative jitter (-200ms) keeps grace active; expiry clears grace so rollback cannot resurrect it
        filter.onRespawn(nowMs = 10_000L)
        assertEquals(TeleportIgnoreReason.LOGIN_OR_RESPAWN_GRACE, filter.evaluate(nowMs = 9_800L, playerTickCount = 100, distance = 1.0).ignoreReason)
        assertTrue(filter.evaluate(nowMs = 13_000L, playerTickCount = 100, distance = 1.0).isRealSetback)
        assertTrue(filter.evaluate(nowMs = 10_500L, playerTickCount = 100, distance = 1.0).isRealSetback)

        // Large backward jump (<-500ms) purges respawn, pearl, chorus, and bed windows
        filter.onRespawn(nowMs = 20_000L)
        filter.onEnderPearlUsed(nowMs = 20_000L)
        filter.onChorusFruitConsumed(nowMs = 20_000L)
        filter.onBedWake(nowMs = 20_000L)
        assertTrue(filter.evaluate(nowMs = 19_000L, playerTickCount = 100, distance = 1.0).isRealSetback)
        assertTrue(filter.evaluate(nowMs = 20_500L, playerTickCount = 100, distance = 1.0).isRealSetback)

        // In-place forced rotation does NOT swallow/consume pearl or chorus, but STILL honors bed wake
        filter.onEnderPearlUsed(nowMs = 30_000L)
        assertTrue(filter.evaluate(nowMs = 30_300L, playerTickCount = 100, distance = 0.05, forcedRotationOnly = true).isRealSetback)
        assertEquals(TeleportIgnoreReason.ENDER_PEARL, filter.evaluate(nowMs = 31_000L, playerTickCount = 110, distance = 22.0).ignoreReason)

        filter.onChorusFruitConsumed(nowMs = 40_000L)
        assertTrue(filter.evaluate(nowMs = 40_200L, playerTickCount = 200, distance = 0.1, forcedRotationOnly = true).isRealSetback)
        assertEquals(TeleportIgnoreReason.CHORUS_FRUIT, filter.evaluate(nowMs = 40_400L, playerTickCount = 205, distance = 6.0).ignoreReason)

        filter.onBedWake(nowMs = 50_000L)
        assertEquals(
            TeleportIgnoreReason.BED_WAKE,
            filter.evaluate(nowMs = 50_200L, playerTickCount = 300, distance = 0.1, forcedRotationOnly = true).ignoreReason
        )
    }

    @Test
    fun `sanitizes non-finite and negative distances, constructor params, and cooldown overflow`() {
        val filter = TeleportContextFilter(
            loginGraceTicks = -5,
            respawnGraceMs = -100L,
            enderPearlWindowMs = -100L,
            chorusFruitWindowMs = -100L,
            bedWakeWindowMs = -100L,
            largeTeleportDistance = Double.NaN
        )
        assertTrue(filter.evaluate(nowMs = 10_000L, playerTickCount = 1, distance = Double.NaN).isRealSetback)
        assertTrue(filter.evaluate(nowMs = 10_100L, playerTickCount = 1, distance = Double.POSITIVE_INFINITY).isRealSetback)
        assertTrue(filter.evaluate(nowMs = 10_200L, playerTickCount = 1, distance = Double.NEGATIVE_INFINITY).isRealSetback)
        assertTrue(filter.evaluate(nowMs = 10_300L, playerTickCount = 1, distance = -2.0).isRealSetback)
        assertEquals(TeleportIgnoreReason.LARGE_TELEPORT, filter.evaluate(nowMs = 10_400L, playerTickCount = 1, distance = -20.0).ignoreReason)

        val tracker = SetbackCulpritTracker(timeWindowMs = 5_000L, flagThreshold = 1)
        val overflowDecision = tracker.onRealSetback(
            nowMs = Long.MAX_VALUE - 10L,
            deltaDistance = Double.NaN,
            activeCandidates = listOf(candidate(name = "Speed")),
            autoResumeCooldownMs = 5_000L
        )
        assertEquals(0.0, overflowDecision.record.distance)
        assertEquals(Long.MAX_VALUE, tracker.getPausedModules().single().resumeAtMs)
        assertEquals(0.0, tracker.recordIgnoredTeleport(10_000L, TeleportIgnoreReason.LARGE_TELEPORT, Double.POSITIVE_INFINITY).distance)
        assertEquals(3.5, tracker.recordIgnoredTeleport(10_100L, TeleportIgnoreReason.ENDER_PEARL, -3.5).distance)
    }

    // --- SetbackCulpritTracker: Scoring & Determinism ---

    @Test
    fun `culprit ranking applies scoring weights, tracks onModuleEnabled, and breaks ties deterministically`() {
        val tracker = SetbackCulpritTracker()
        val now = 100_000L

        // Recently enabled movement module (40+15+10=65) beats older high-risk (30+15+10=55)
        tracker.onModuleEnabled("Strafe", nowMs = 95_000L)
        assertEquals(
            "Strafe",
            tracker.rankCulprit(
                listOf(candidate(name = "Fly", lastEnabledMs = 10_000L), candidate(name = "Strafe", isHighRisk = false)),
                nowMs = now
            )
        )
        assertEquals(
            "Speed",
            tracker.rankCulprit(
                listOf(
                    candidate(name = "Velocity", isMovementCategory = false, isHighRisk = false),
                    candidate(name = "AutoWalk", isHighRisk = false),
                    candidate(name = "Speed")
                ),
                nowMs = now
            )
        )
        // Non-risk module ignored even if toggled 500ms ago; unset 0L must not get false <10s boost
        assertEquals(
            "Velocity",
            tracker.rankCulprit(
                listOf(
                    candidate(name = "ESP", isMovementCategory = false, isHighRisk = false, isFlaggable = false, lastEnabledMs = now - 500L),
                    candidate(name = "Velocity", isMovementCategory = false, isHighRisk = false, lastEnabledMs = 10_000L)
                ),
                nowMs = now
            )
        )
        assertEquals(
            "Fly",
            SetbackCulpritTracker().rankCulprit(
                listOf(candidate(name = "AutoWalk", isHighRisk = false), candidate(name = "Fly")),
                nowMs = 3_000L
            )
        )
        // Tie-break by most recently enabled, then deterministic alphabetical
        assertEquals(
            "Speed",
            tracker.rankCulprit(
                listOf(candidate(name = "Blink", lastEnabledMs = 20_000L), candidate(name = "Speed", lastEnabledMs = 40_000L)),
                nowMs = now
            )
        )
        val orderA = listOf(candidate(name = "Timer", lastEnabledMs = 20_000L), candidate(name = "Fly", lastEnabledMs = 20_000L))
        assertEquals("Fly", tracker.rankCulprit(orderA, nowMs = now))
        assertEquals("Fly", tracker.rankCulprit(orderA.reversed(), nowMs = now))
    }

    @Test
    fun `isHighRiskModule classifies canonical movement and packet modules`() {
        val expected = listOf(
            "Fly", "Speed", "Timer", "LongJump", "Step", "Jesus",
            "LiquidWalk", "Scaffold", "Phase", "Blink", "NoSlow", "PacketFly",
            "Speed - Meteor", "Liquid Walk"
        )
        for (name in expected) {
            assertTrue(SetbackCulpritTracker.isHighRiskModule(name), "Expected high risk: $name")
        }
        assertFalse(SetbackCulpritTracker.isHighRiskModule("ESP"))
        assertFalse(SetbackCulpritTracker.isHighRiskModule("HUD"))
        assertFalse(SetbackCulpritTracker.isHighRiskModule("   "))
    }

    // --- Escalation, Single-Culprit Non-Cascading Pause, Thresholds & Clock Skew ---

    @Test
    fun `escalates SETTLE_ONLY to STEP_DOWN to PAUSE_CULPRIT without cascading and preserves ratePerMinute`() {
        val tracker = SetbackCulpritTracker(timeWindowMs = 5_000L, flagThreshold = 3)
        tracker.onModuleEnabled("Speed", nowMs = 9_000L)
        val candidates = listOf(candidate(name = "Speed", lastEnabledMs = 9_000L), candidate(name = "Fly", lastEnabledMs = 1_000L))

        val s1 = tracker.onRealSetback(nowMs = 10_000L, deltaDistance = 1.2, activeCandidates = candidates, autoResumeCooldownMs = 8_000L)
        assertEquals(WatchdogStage.SETTLE_ONLY, s1.stage)
        assertEquals("Speed", s1.culpritModule)
        assertTrue(s1.shouldSettle && !s1.shouldRequestStepDown && !s1.shouldPauseCulprit)
        assertEquals(12.0f, s1.ratePerMinute, 0.01f)
        assertEquals("Rubberband setback", s1.record.reason)

        val s2 = tracker.onRealSetback(
            nowMs = 11_000L,
            deltaDistance = 0.3,
            forcedRotation = true,
            activeCandidates = candidates,
            autoResumeCooldownMs = 8_000L
        )
        assertEquals(WatchdogStage.STEP_DOWN, s2.stage)
        assertTrue(s2.shouldRequestStepDown && !s2.shouldPauseCulprit)
        assertEquals("Forced-rotation setback", s2.record.reason)

        val s3 = tracker.onRealSetback(nowMs = 12_000L, deltaDistance = 2.4, activeCandidates = candidates, autoResumeCooldownMs = 8_000L)
        assertEquals(WatchdogStage.PAUSE_CULPRIT, s3.stage)
        assertEquals("Speed", s3.culpritModule)
        assertTrue(s3.shouldPauseCulprit && !s3.shouldRequestStepDown)
        assertEquals(3, s3.windowCount)
        assertEquals(36.0f, s3.ratePerMinute, 0.01f)
        assertEquals(36.0f, tracker.getFlagRatePerMinute(nowMs = 12_000L), 0.01f)

        // Immediate next-tick setback must not cascade-disable Fly (burst cleared, Speed excluded)
        val s4 = tracker.onRealSetback(nowMs = 12_050L, deltaDistance = 1.5, activeCandidates = candidates, autoResumeCooldownMs = 8_000L)
        assertEquals(WatchdogStage.SETTLE_ONLY, s4.stage)
        assertEquals("Fly", s4.culpritModule)
        assertFalse(s4.shouldPauseCulprit)
        assertEquals(1, s4.windowCount)
        assertEquals(48.0f, s4.ratePerMinute, 0.01f)
        assertEquals(listOf("Speed"), tracker.getPausedModules().map { it.moduleName })
        assertEquals(0.0f, tracker.getFlagRatePerMinute(nowMs = 17_051L), 0.01f)
    }

    @Test
    fun `post-pause grace suppresses in-flight tail rubberbands without cascading onto innocent modules`() {
        val tracker = SetbackCulpritTracker(timeWindowMs = 5_000L, flagThreshold = 3)
        val candidates = listOf(
            candidate(name = "Fly", isHighRisk = true, lastEnabledMs = 9_500L),
            candidate(name = "NoSlow", isHighRisk = false, lastEnabledMs = 1_000L)
        )

        // 3 setbacks pause Fly at t=10_200ms
        tracker.onRealSetback(nowMs = 10_000L, deltaDistance = 1.0, activeCandidates = candidates)
        tracker.onRealSetback(nowMs = 10_100L, deltaDistance = 1.0, activeCandidates = candidates)
        val pause = tracker.onRealSetback(nowMs = 10_200L, deltaDistance = 1.0, activeCandidates = candidates)
        assertEquals(WatchdogStage.PAUSE_CULPRIT, pause.stage)
        assertEquals("Fly", pause.culpritModule)

        // 4 rapid in-flight GrimAC tail rubberbands within 250ms MUST NOT cascade-pause innocent NoSlow!
        for (offset in listOf(50L, 100L, 150L, 250L)) {
            val tail = tracker.onRealSetback(nowMs = 10_200L + offset, deltaDistance = 0.5, activeCandidates = candidates)
            assertEquals(WatchdogStage.SETTLE_ONLY, tail.stage)
            assertFalse(tail.shouldPauseCulprit)
        }
        assertEquals(listOf("Fly"), tracker.getPausedModules().map { it.moduleName })

        // After the 1200ms grace expires, burst starts fresh and genuine new setbacks escalate cleanly
        val post1 = tracker.onRealSetback(nowMs = 11_500L, deltaDistance = 1.0, activeCandidates = candidates)
        val post2 = tracker.onRealSetback(nowMs = 11_600L, deltaDistance = 1.0, activeCandidates = candidates)
        val post3 = tracker.onRealSetback(nowMs = 11_700L, deltaDistance = 1.0, activeCandidates = candidates)
        assertEquals(WatchdogStage.SETTLE_ONLY, post1.stage)
        assertEquals(WatchdogStage.STEP_DOWN, post2.stage)
        assertEquals(WatchdogStage.PAUSE_CULPRIT, post3.stage)
        assertEquals("NoSlow", post3.culpritModule)
    }

    @Test
    fun `flagThreshold 2 steps down on first setback and culprit null stays SETTLE_ONLY before threshold`() {
        val threshold2 = SetbackCulpritTracker(timeWindowMs = 5_000L, flagThreshold = 2)
        val candidates = listOf(candidate(name = "Speed"))

        val first = threshold2.onRealSetback(nowMs = 10_000L, deltaDistance = 1.0, activeCandidates = candidates)
        assertEquals(WatchdogStage.STEP_DOWN, first.stage)
        assertTrue(first.shouldRequestStepDown && !first.shouldPauseCulprit)

        val second = threshold2.onRealSetback(nowMs = 10_500L, deltaDistance = 1.0, activeCandidates = candidates)
        assertEquals(WatchdogStage.PAUSE_CULPRIT, second.stage)
        assertTrue(second.shouldPauseCulprit)

        val noCulprit = SetbackCulpritTracker(timeWindowMs = 5_000L, flagThreshold = 3)
        val n1 = noCulprit.onRealSetback(nowMs = 20_000L, deltaDistance = 1.0, activeCandidates = emptyList())
        val n2 = noCulprit.onRealSetback(nowMs = 20_500L, deltaDistance = 1.0, activeCandidates = emptyList())
        val n3 = noCulprit.onRealSetback(nowMs = 21_000L, deltaDistance = 1.0, activeCandidates = emptyList())
        assertEquals(WatchdogStage.SETTLE_ONLY, n1.stage)
        assertEquals(WatchdogStage.SETTLE_ONLY, n2.stage)
        assertFalse(n2.shouldRequestStepDown)
        assertEquals(WatchdogStage.ALERT_ONLY, n3.stage)
    }

    @Test
    fun `respects sliding window expiry, threshold clamping, autoDisableMovement false, and clock skew`() {
        val tracker = SetbackCulpritTracker(timeWindowMs = 5_000L, flagThreshold = 3)
        val candidates = listOf(candidate(name = "Speed"))

        // Window expiry & minor negative skew (-200ms) preservation + monotonic clamping
        tracker.onRealSetback(nowMs = 10_000L, deltaDistance = 1.0, activeCandidates = candidates)
        assertEquals(12.0f, tracker.getFlagRatePerMinute(nowMs = 9_800L), 0.01f)
        val skewed = tracker.onRealSetback(nowMs = 9_800L, deltaDistance = 1.0, activeCandidates = candidates)
        assertEquals(2, skewed.windowCount)
        assertEquals(0.0f, tracker.getFlagRatePerMinute(nowMs = 15_001L), 0.01f)

        // Large backward jump purges future timestamps rather than trapping them
        tracker.onRealSetback(nowMs = 30_000L, deltaDistance = 1.0, activeCandidates = candidates)
        assertEquals(0.0f, tracker.getFlagRatePerMinute(nowMs = 25_000L), 0.01f)
        assertEquals(1, tracker.onRealSetback(nowMs = 25_100L, deltaDistance = 1.0, activeCandidates = candidates).windowCount)

        // autoDisableMovement = false emits ALERT_ONLY without pausing; threshold clamps 1..10
        tracker.resetSession()
        tracker.flagThreshold = 2
        tracker.onRealSetback(nowMs = 40_000L, deltaDistance = 1.0, activeCandidates = candidates, autoDisableMovement = false)
        val alert = tracker.onRealSetback(nowMs = 40_500L, deltaDistance = 1.0, activeCandidates = candidates, autoDisableMovement = false)
        assertEquals(WatchdogStage.ALERT_ONLY, alert.stage)
        assertEquals("Speed", alert.culpritModule)
        assertFalse(alert.shouldPauseCulprit)

        tracker.flagThreshold = 0
        assertEquals(1, tracker.flagThreshold)
        tracker.flagThreshold = 42
        assertEquals(10, tracker.flagThreshold)
    }

    // --- Exempt Pins, Auto-Resume & Re-Enable Races ---

    @Test
    fun `exempt pins match exact case-insensitive names, respect engine suffixes, and replace atomically`() {
        val tracker = SetbackCulpritTracker(timeWindowMs = 5_000L, flagThreshold = 2, initialExemptModules = setOf("Speed"))
        assertTrue(tracker.isExempt("speed") && tracker.isExempt("SPEED") && tracker.isExempt(" Speed "))
        assertFalse(tracker.isExempt("Speed - Meteor"))

        val candidates = listOf(candidate(name = "Speed", lastEnabledMs = 9_500L), candidate(name = "Speed - Meteor", lastEnabledMs = 9_000L))
        assertEquals("Speed - Meteor", tracker.rankCulprit(candidates, nowMs = 10_000L))

        tracker.setExempt("speed - meteor", true)
        assertNull(tracker.rankCulprit(candidates, nowMs = 10_000L))
        assertEquals(WatchdogStage.SETTLE_ONLY, tracker.onRealSetback(nowMs = 10_000L, deltaDistance = 1.0, activeCandidates = candidates).stage)
        val atThreshold = tracker.onRealSetback(nowMs = 10_500L, deltaDistance = 1.0, activeCandidates = candidates)
        assertEquals(WatchdogStage.ALERT_ONLY, atThreshold.stage)
        assertNull(atThreshold.culpritModule)

        tracker.setExemptModules(setOf("Fly", "Timer", "fly", "   "))
        assertFalse(tracker.isExempt("Speed"))
        assertFalse(tracker.isExempt("Speed - Meteor"))
        assertEquals(listOf("fly", "Timer"), tracker.getExemptModules())
    }

    @Test
    fun `auto-resume polls once, honors manual cancel, and avoids stale re-enable races`() {
        val tracker = SetbackCulpritTracker(timeWindowMs = 5_000L, flagThreshold = 1)
        tracker.onRealSetback(nowMs = 10_000L, deltaDistance = 1.5, activeCandidates = listOf(candidate(name = "Speed")), autoResumeCooldownMs = 8_000L)
        tracker.onRealSetback(nowMs = 11_500L, deltaDistance = 1.5, activeCandidates = listOf(candidate(name = "Fly")), autoResumeCooldownMs = 0L)

        val pausedFly = tracker.getPausedModules().firstOrNull { it.moduleName == "Fly" }
        assertNotNull(pausedFly)
        assertNull(pausedFly.resumeAtMs)
        assertTrue(tracker.pollDueResumes(nowMs = 17_999L).isEmpty())
        assertEquals(listOf("Speed"), tracker.pollDueResumes(nowMs = 18_000L))
        assertTrue(tracker.pollDueResumes(nowMs = 18_500L).isEmpty())

        // Stale onModuleEnabled (< pausedAtMs) must not clear pause; fresh enable cancels timed auto-resume
        tracker.onModuleEnabled("Timer", nowMs = 19_500L)
        tracker.onRealSetback(nowMs = 20_000L, deltaDistance = 1.0, activeCandidates = listOf(candidate(name = "Timer")), autoResumeCooldownMs = 5_000L)
        tracker.onModuleEnabled("Timer", nowMs = 15_000L)
        assertEquals(2, tracker.getPausedModules().size)
        tracker.onModuleEnabled("Timer", nowMs = 21_000L)
        assertTrue(tracker.pollDueResumes(nowMs = 26_000L).isEmpty())

        // Stale older onModuleEnabled must not regress enabledTimestamps
        tracker.onModuleEnabled("NoSlow", nowMs = 21_000L)
        tracker.onModuleEnabled("NoSlow", nowMs = 1_000L)
        assertEquals(
            "NoSlow",
            tracker.rankCulprit(listOf(candidate(name = "NoSlow", isHighRisk = false), candidate(name = "Step", lastEnabledMs = 1_000L)), nowMs = 22_000L)
        )

        // rankCulprit prunes stale pause when candidate.lastEnabledMs > pausedAtMs; cancelAutoResume works case-insensitively
        assertNull(tracker.rankCulprit(listOf(candidate(name = "Fly", lastEnabledMs = 11_500L)), nowMs = 22_000L))
        assertEquals("Fly", tracker.rankCulprit(listOf(candidate(name = "Fly", lastEnabledMs = 12_000L)), nowMs = 22_000L))
        assertTrue(tracker.getPausedModules().isEmpty())

        tracker.onRealSetback(nowMs = 30_000L, deltaDistance = 1.0, activeCandidates = listOf(candidate(name = "Blink")), autoResumeCooldownMs = 5_000L)
        tracker.cancelAutoResume("BLINK")
        assertTrue(tracker.pollDueResumes(nowMs = 36_000L).isEmpty())
    }

    // --- Ring Buffer History, resetSession vs clear & Multi-Threaded Smoke ---

    @Test
    fun `caps recent events at 30 and contrasts resetSession with full clear`() {
        val tracker = SetbackCulpritTracker(timeWindowMs = 5_000L, flagThreshold = 3)
        tracker.setExempt("Step", true)

        val ignored = tracker.recordIgnoredTeleport(nowMs = 1_000L, reason = TeleportIgnoreReason.ENDER_PEARL, distance = 22.5)
        assertTrue(ignored.ignored)
        assertEquals(0, tracker.getRealFlagsTotal())

        for (i in 1..34) {
            tracker.onRealSetback(
                nowMs = 2_000L + i * 100L,
                deltaDistance = i.toDouble(),
                activeCandidates = listOf(candidate(name = "Speed")),
                autoDisableMovement = false
            )
        }
        val events = tracker.getRecentEvents()
        assertEquals(SetbackCulpritTracker.MAX_RECENT_EVENTS, events.size)
        assertEquals(2_500L, events.first().timestampMs)
        assertEquals(5_400L, events.last().timestampMs)

        tracker.flagThreshold = 1
        tracker.onRealSetback(nowMs = 6_000L, deltaDistance = 1.0, activeCandidates = listOf(candidate(name = "Speed")), autoResumeCooldownMs = 8_000L)

        tracker.resetSession()
        assertEquals(0, tracker.getRealFlagsTotal())
        assertTrue(tracker.getRecentEvents().isEmpty() && tracker.getPausedModules().isEmpty())
        assertTrue(tracker.isExempt("Step"))

        tracker.clear()
        assertFalse(tracker.isExempt("Step"))
        assertTrue(tracker.getExemptModules().isEmpty())
    }

    @Test
    fun `concurrent multi-threaded access to filter and tracker stays exception-free and consistent`() {
        val filter = TeleportContextFilter()
        val tracker = SetbackCulpritTracker(timeWindowMs = 5_000L, flagThreshold = 3)
        val threads = 4
        val iterations = 100
        val executor = Executors.newFixedThreadPool(threads)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threads)
        val failure = AtomicReference<Throwable?>(null)
        val candidates = listOf(candidate(name = "Speed"), candidate(name = "Fly"))

        val tasks = List(threads) { worker ->
            Runnable {
                try {
                    startGate.await()
                    runConcurrencyWorker(
                        worker = worker,
                        iterations = iterations,
                        filter = filter,
                        tracker = tracker,
                        candidates = candidates
                    )
                } catch (t: Throwable) {
                    failure.compareAndSet(null, t)
                } finally {
                    doneGate.countDown()
                }
            }
        }
        try {
            tasks.forEach(executor::execute)
            startGate.countDown()
            assertTrue(doneGate.await(10, TimeUnit.SECONDS))
            assertNull(failure.get())
            assertEquals(threads * iterations, tracker.getRealFlagsTotal())
            assertTrue(tracker.getRecentEvents().size <= SetbackCulpritTracker.MAX_RECENT_EVENTS)
        } finally {
            executor.shutdownNow()
        }
    }
}
