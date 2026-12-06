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

import kotlin.math.abs
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AntiCheatPacketHygieneTest {

    private fun newActiveEngine(
        profile: AntiCheatProfile = AntiCheatProfile.GRIM_AC,
        strictness: AdaptStrictness = AdaptStrictness.BALANCED,
        config: HygieneConfig = HygieneConfig()
    ): PacketHygieneEngine = PacketHygieneEngine().apply {
        this.adaptEnabled = true
        this.activeProfile = profile
        this.strictness = strictness
        this.config = config
    }

    // --- Global Gate & Individual Rule Toggles ---

    @Test
    fun `all hygiene rules are strict no-ops when adaptEnabled is false`() {
        val engine = PacketHygieneEngine()
        assertFalse(engine.adaptEnabled)

        assertEquals(SlotDecision.Allow, engine.onOutgoingSlot(2))
        assertEquals(SlotDecision.Allow, engine.onOutgoingSlot(2))
        assertEquals(SlotDecision.Allow, engine.onOutgoingSlot(99))

        val rot = engine.onOutgoingRotation(Float.NaN, 120f, 0.5f)
        assertFalse(rot.modified)

        assertEquals(PacketDecision.ALLOW, engine.onOutgoingStateCommand(StateCommand.START_SPRINTING))
        assertEquals(PacketDecision.ALLOW, engine.onOutgoingStateCommand(StateCommand.START_SPRINTING))

        engine.onRealSetback(4)
        assertFalse(engine.isSettling)
        assertEquals(2.5f, engine.clampTimerSpeed(2.5f))

        assertEquals(0L, engine.snapshotStats().totalSanitized)
    }

    @Test
    fun `disabling an individual rule in HygieneConfig disables only that rule`() {
        val engine = newActiveEngine(
            config = HygieneConfig(
                dedupSlot = false,
                rotationSanitizer = true,
                actionOrderGuard = false,
                setbackSettle = false,
                timerBudgetGuard = true
            )
        )

        // Slot dedup disabled -> duplicate allowed
        assertEquals(SlotDecision.Allow, engine.onOutgoingSlot(1))
        assertEquals(SlotDecision.Allow, engine.onOutgoingSlot(1))
        assertEquals(0L, engine.snapshotStats().dedupSlotCount)

        // Action order disabled -> duplicate sprint allowed
        assertEquals(PacketDecision.ALLOW, engine.onOutgoingStateCommand(StateCommand.START_SPRINTING))
        assertEquals(PacketDecision.ALLOW, engine.onOutgoingStateCommand(StateCommand.START_SPRINTING))
        assertEquals(0L, engine.snapshotStats().actionOrderCount)

        // Setback settle disabled -> does not settle
        engine.onRealSetback(3)
        assertFalse(engine.isSettling)

        // Rotation sanitizer & timer budget remain active
        val rot = engine.onOutgoingRotation(10f, 105f, 0.5f)
        assertTrue(rot.modified)
        assertEquals(90f, rot.pitch)
        assertEquals(1.0f, engine.clampTimerSpeed(1.6f))
        assertEquals(1L, engine.snapshotStats().rotationSanitizedCount)
        assertEquals(1L, engine.snapshotStats().timerClampedCount)
    }

    // --- Rule 1: DEDUP_SLOT ---

    @Test
    fun `DedupSlot cancels duplicate slots, syncs incoming held slot, clamps out-of-range, and resets`() {
        val engine = newActiveEngine()

        assertEquals(SlotDecision.Allow, engine.onOutgoingSlot(2))
        assertEquals(SlotDecision.CancelDuplicate, engine.onOutgoingSlot(2))
        assertEquals(SlotDecision.Allow, engine.onOutgoingSlot(5))
        assertEquals(SlotDecision.CancelDuplicate, engine.onOutgoingSlot(5))

        // Server forces held slot 3 -> outgoing 3 is now redundant, outgoing 5 is new
        engine.onIncomingHeldSlot(3)
        assertEquals(SlotDecision.CancelDuplicate, engine.onOutgoingSlot(3))
        assertEquals(SlotDecision.Allow, engine.onOutgoingSlot(5))

        // Invalid slots outside 0..8 are clamped
        assertEquals(SlotDecision.Clamp(0), engine.onOutgoingSlot(-3))
        // Clamped value 0 now equals lastServerSlot (0) -> CancelDuplicate instead of redundant packet
        assertEquals(SlotDecision.CancelDuplicate, engine.onOutgoingSlot(-1))
        assertEquals(SlotDecision.Clamp(8), engine.onOutgoingSlot(15))

        assertEquals(6L, engine.snapshotStats().dedupSlotCount)

        // Session reset clears tracked slot
        engine.resetSession()
        assertEquals(SlotDecision.Allow, engine.onOutgoingSlot(8))
    }

    // --- Rule 2: ROTATION_SANITIZER ---

    @Test
    fun `RotationSanitizer replaces NaN and Infinity and strictly clamps pitch to -90 to 90`() {
        val nanResult = PacketHygieneEngine.sanitizeRotation(
            yaw = Float.NaN,
            pitch = Float.POSITIVE_INFINITY,
            prevYaw = 45.0f,
            prevPitch = 12.5f,
            mouseSensitivity = 0.5f,
            applyGcd = false
        )
        assertTrue(nanResult.modified)
        assertEquals(45.0f, nanResult.yaw)
        assertEquals(12.5f, nanResult.pitch)

        val bothNan = PacketHygieneEngine.sanitizeRotation(
            yaw = Float.NEGATIVE_INFINITY,
            pitch = Float.NaN,
            prevYaw = Float.NaN,
            prevPitch = Float.POSITIVE_INFINITY,
            mouseSensitivity = Float.NaN,
            applyGcd = true
        )
        assertTrue(bothNan.yaw.isFinite())
        assertTrue(bothNan.pitch.isFinite())
        assertTrue(bothNan.pitch in -90.0f..90.0f)

        val highPitch = PacketHygieneEngine.sanitizeRotation(
            yaw = 10.0f,
            pitch = 135.0f,
            prevYaw = 10.0f,
            prevPitch = 0.0f,
            mouseSensitivity = 0.5f,
            applyGcd = false
        )
        assertEquals(90.0f, highPitch.pitch)
        assertTrue(highPitch.modified)

        val lowPitch = PacketHygieneEngine.sanitizeRotation(
            yaw = 10.0f,
            pitch = -99.5f,
            prevYaw = 10.0f,
            prevPitch = 0.0f,
            mouseSensitivity = 0.5f,
            applyGcd = false
        )
        assertEquals(-90.0f, lowPitch.pitch)
        assertTrue(lowPitch.modified)
    }

    @Test
    fun `RotationSanitizer quantizes deltas to exact Minecraft mouse sensitivity GCD and bounds pitch near poles`() {
        val sens = 0.5f
        val expectedGcd = 0.15 // f = 0.5 * 0.6 + 0.2 = 0.5 -> 0.5^3 * 1.2 = 0.15
        assertEquals(expectedGcd, PacketHygieneEngine.computeRotationGcd(sens), 1e-6)

        val snapped = PacketHygieneEngine.sanitizeRotation(
            yaw = 10.37f,
            pitch = 20.52f,
            prevYaw = 10.0f,
            prevPitch = 20.0f,
            mouseSensitivity = sens,
            applyGcd = true
        )
        assertTrue(snapped.modified)
        val yawSteps = (snapped.yaw - 10.0f) / expectedGcd
        val pitchSteps = (snapped.pitch - 20.0f) / expectedGcd
        assertEquals(round(yawSteps), yawSteps, 1e-3)
        assertEquals(round(pitchSteps), pitchSteps, 1e-3)

        // Near +90 and -90 poles with high sensitivity (large GCD = 0.6144): pitch must NEVER leave [-90, 90]
        val nearNorthPole = PacketHygieneEngine.sanitizeRotation(
            yaw = 12.3f,
            pitch = 89.95f,
            prevYaw = 10.0f,
            prevPitch = 89.75f,
            mouseSensitivity = 1.0f,
            applyGcd = true
        )
        assertTrue(nearNorthPole.pitch.isFinite())
        assertTrue(nearNorthPole.pitch in -90.0f..90.0f)

        val nearSouthPole = PacketHygieneEngine.sanitizeRotation(
            yaw = 12.3f,
            pitch = -89.95f,
            prevYaw = 10.0f,
            prevPitch = -89.75f,
            mouseSensitivity = 1.0f,
            applyGcd = true
        )
        assertTrue(nearSouthPole.pitch.isFinite())
        assertTrue(nearSouthPole.pitch in -90.0f..90.0f)
    }

    @Test
    fun `RotationSanitizer wraps +-180 yaw deltas via shortest arc and prevents sub-GCD Rot duplicate look`() {
        val sens = 0.5f // gcd = 0.15
        // Crossing +180 -> -180 seam: 179.9 -> -179.9 is +0.2 deg, must step +0.15 (NOT -359.8!)
        val crossPlus = PacketHygieneEngine.sanitizeRotation(
            yaw = -179.9f,
            pitch = 10.0f,
            prevYaw = 179.9f,
            prevPitch = 10.0f,
            mouseSensitivity = sens,
            applyGcd = true,
            hasPos = true
        )
        assertEquals(0.15, (crossPlus.yaw - 179.9f).toDouble(), 1e-3)

        // Crossing -180 -> +180 seam: -179.9 -> 179.9 is -0.2 deg, must step -0.15
        val crossMinus = PacketHygieneEngine.sanitizeRotation(
            yaw = 179.9f,
            pitch = 10.0f,
            prevYaw = -179.9f,
            prevPitch = 10.0f,
            mouseSensitivity = sens,
            applyGcd = true,
            hasPos = true
        )
        assertEquals(-0.15, (crossMinus.yaw - (-179.9f)).toDouble(), 1e-3)

        // Sub-GCD movement on Rot-only packet (hasPos = false) MUST step 1 GCD instead of duplicate look
        val subGcdRotYaw = PacketHygieneEngine.sanitizeRotation(
            yaw = 10.04f,
            pitch = 20.01f,
            prevYaw = 10.0f,
            prevPitch = 20.0f,
            mouseSensitivity = sens,
            applyGcd = true,
            hasPos = false
        )
        assertEquals(10.15f, subGcdRotYaw.yaw, 1e-3f)
        assertEquals(20.0f, subGcdRotYaw.pitch, 1e-3f)

        val subGcdRotPitch = PacketHygieneEngine.sanitizeRotation(
            yaw = 10.01f,
            pitch = 19.96f,
            prevYaw = 10.0f,
            prevPitch = 20.0f,
            mouseSensitivity = sens,
            applyGcd = true,
            hasPos = false
        )
        assertEquals(10.0f, subGcdRotPitch.yaw, 1e-3f)
        assertEquals(19.85f, subGcdRotPitch.pitch, 1e-3f)

        // Same sub-GCD movement on PosRot (hasPos = true) is allowed to round to 0 delta
        val subGcdPosRot = PacketHygieneEngine.sanitizeRotation(
            yaw = 10.04f,
            pitch = 20.01f,
            prevYaw = 10.0f,
            prevPitch = 20.0f,
            mouseSensitivity = sens,
            applyGcd = true,
            hasPos = true
        )
        assertEquals(10.0f, subGcdPosRot.yaw, 1e-3f)
        assertEquals(20.0f, subGcdPosRot.pitch, 1e-3f)
    }

    @Test
    fun `RotationSanitizer applies GCD on strict profiles and skips GCD on NCP while still clamping pitch`() {
        val grimEngine = newActiveEngine(profile = AntiCheatProfile.GRIM_AC)
        grimEngine.onOutgoingRotation(0.0f, 0.0f, 0.5f)
        val grimRot = grimEngine.onOutgoingRotation(1.07f, 2.08f, 0.5f)
        assertTrue(grimRot.modified)
        assertEquals(1.05f, grimRot.yaw, 1e-3f)
        assertEquals(2.10f, grimRot.pitch, 1e-3f)
        assertEquals(1L, grimEngine.snapshotStats().rotationSanitizedCount)

        val ncpEngine = newActiveEngine(profile = AntiCheatProfile.NCP)
        ncpEngine.onOutgoingRotation(0.0f, 0.0f, 0.5f)
        val ncpRot = ncpEngine.onOutgoingRotation(1.07f, 2.08f, 0.5f)
        assertFalse(ncpRot.modified)
        assertEquals(1.07f, ncpRot.yaw)
        assertEquals(2.08f, ncpRot.pitch)

        // Pitch clamp still applies on NCP
        val ncpBadPitch = ncpEngine.onOutgoingRotation(1.07f, 95.0f, 0.5f)
        assertTrue(ncpBadPitch.modified)
        assertEquals(90.0f, ncpBadPitch.pitch)
    }

    @Test
    fun `RotationSanitizer preserves exact non-GCD rotation on teleport-confirm PosRot on GrimAC`() {
        val engine = newActiveEngine(profile = AntiCheatProfile.GRIM_AC)
        engine.onOutgoingRotation(0.0f, 0.0f, 0.5f)
        engine.onRealSetback(settleTicks = 3)

        assertEquals(PacketDecision.ALLOW, engine.evaluateSettlePacket(OutgoingPacketKind.TELEPORT_CONFIRM))
        assertEquals(PacketDecision.ALLOW, engine.evaluateSettlePacket(OutgoingPacketKind.MOVE_PLAYER))
        val confirmRot = engine.onOutgoingRotation(12.3456f, 4.5678f, 0.5f, hasPos = true)
        assertFalse(confirmRot.modified, "Teleport confirm must not GCD-mutate exact server-requested rotation")
        assertEquals(12.3456f, confirmRot.yaw)
        assertEquals(4.5678f, confirmRot.pitch)

        // Next ordinary move packet resumes strict GCD quantization on GrimAC
        engine.onGameTick()
        assertEquals(PacketDecision.ALLOW, engine.evaluateSettlePacket(OutgoingPacketKind.MOVE_PLAYER))
        val nextRot = engine.onOutgoingRotation(13.41f, 5.12f, 0.5f, hasPos = true)
        assertTrue(nextRot.modified)
    }

    // --- Rule 3: ACTION_ORDER_GUARD ---

    @Test
    fun `ActionOrderGuard deduplicates consecutive sprint, sneak, and identical input packets`() {
        val engine = newActiveEngine(profile = AntiCheatProfile.GRIM_AC)

        assertEquals(PacketDecision.ALLOW, engine.onOutgoingStateCommand(StateCommand.START_SPRINTING))
        assertEquals(PacketDecision.CANCEL, engine.onOutgoingStateCommand(StateCommand.START_SPRINTING))
        assertEquals(PacketDecision.ALLOW, engine.onOutgoingStateCommand(StateCommand.STOP_SPRINTING))
        assertEquals(PacketDecision.CANCEL, engine.onOutgoingStateCommand(StateCommand.STOP_SPRINTING))

        assertEquals(PacketDecision.ALLOW, engine.onOutgoingStateCommand(StateCommand.START_SNEAKING))
        assertEquals(PacketDecision.CANCEL, engine.onOutgoingStateCommand(StateCommand.START_SNEAKING))
        assertEquals(PacketDecision.ALLOW, engine.onOutgoingStateCommand(StateCommand.STOP_SNEAKING))
        assertEquals(PacketDecision.CANCEL, engine.onOutgoingStateCommand(StateCommand.STOP_SNEAKING))

        // Modern ServerboundPlayerInputPacket dedup must NOT cancel when movement keys change while shift stays true
        val sneakStill = PlayerInputSnapshot(
            forward = false, backward = false, left = false, right = false,
            jump = false, shift = true, sprint = false
        )
        val sneakWalk = sneakStill.copy(forward = true)
        assertEquals(PacketDecision.ALLOW, engine.onOutgoingPlayerInput(sneakStill))
        assertEquals(PacketDecision.CANCEL, engine.onOutgoingPlayerInput(sneakStill))
        assertEquals(PacketDecision.ALLOW, engine.onOutgoingPlayerInput(sneakWalk))

        assertEquals(5L, engine.dedupedStatePackets)
        assertEquals(5L, engine.snapshotStats().actionOrderCount)
    }

    @Test
    fun `ActionOrderGuard reorders swings ONLY on NCP above 1_8 with re-entrancy guard`() {
        // On NCP with > 1.8 protocol: prepends swing safely without recursion, suppresses trailing duplicate swing
        val ncpEngine = newActiveEngine(profile = AntiCheatProfile.NCP)
        assertEquals(
            InteractionDecision.PREPEND_SWING_THEN_ALLOW,
            ncpEngine.onOutgoingInteraction(isOlderThanOrEqual18 = false)
        )
        assertEquals(1L, ncpEngine.fixedSwingOrders)

        // Synthetic swing inside re-entrancy guard MUST be allowed and must NOT clear trailing suppression
        var syntheticDecision: PacketDecision? = null
        ncpEngine.withSyntheticSwingGuard {
            syntheticDecision = ncpEngine.onOutgoingSwing(isOlderThanOrEqual18 = false)
        }
        assertEquals(PacketDecision.ALLOW, syntheticDecision)

        // Trailing vanilla swing after interact MUST be cancelled
        assertEquals(PacketDecision.CANCEL, ncpEngine.onOutgoingSwing(isOlderThanOrEqual18 = false))

        // Back-to-back interaction after synthetic swing without trailing swing still prepends cleanly
        assertEquals(
            InteractionDecision.PREPEND_SWING_THEN_ALLOW,
            ncpEngine.onOutgoingInteraction(isOlderThanOrEqual18 = false)
        )
        ncpEngine.withSyntheticSwingGuard {
            assertEquals(PacketDecision.ALLOW, ncpEngine.onOutgoingSwing(isOlderThanOrEqual18 = false))
        }
        // Game tick clears any stale unconsumed trailing-swing suppression
        ncpEngine.onGameTick()

        // Subsequent independent swing is allowed, and an interaction right after it needs no prepend
        assertEquals(PacketDecision.ALLOW, ncpEngine.onOutgoingSwing(isOlderThanOrEqual18 = false))
        assertEquals(
            InteractionDecision.ALLOW,
            ncpEngine.onOutgoingInteraction(isOlderThanOrEqual18 = false)
        )
        assertEquals(2L, ncpEngine.fixedSwingOrders)

        // On ViaFabricPlus <= 1.8 protocol, NCP must NOT reorder swings
        ncpEngine.onOtherOutgoingPacket()
        assertEquals(
            InteractionDecision.ALLOW,
            ncpEngine.onOutgoingInteraction(isOlderThanOrEqual18 = true)
        )
        assertEquals(2L, ncpEngine.fixedSwingOrders)

        // On modern strict profiles (GrimAC, Polar, Intave, Vulcan, Anarchy Strict), NEVER reorders swings
        for (strictProfile in listOf(
            AntiCheatProfile.GRIM_AC,
            AntiCheatProfile.POLAR,
            AntiCheatProfile.INTAVE,
            AntiCheatProfile.VULCAN,
            AntiCheatProfile.ANARCHY_STRICT
        )) {
            val strictEngine = newActiveEngine(profile = strictProfile)
            assertEquals(
                InteractionDecision.ALLOW,
                strictEngine.onOutgoingInteraction(isOlderThanOrEqual18 = false),
                "Modern profile $strictProfile must never reorder swings"
            )
            assertEquals(0L, strictEngine.fixedSwingOrders)
        }
    }

    // --- Rule 4: SETBACK_SETTLE ---

    @Test
    fun `SetbackSettle opens clamped settle window, forces 1_0 timer, and NEVER cancels confirm or pong or keepalive`() {
        val engine = newActiveEngine(
            profile = AntiCheatProfile.NCP,
            strictness = AdaptStrictness.ANARCHY_LOOSE,
            config = HygieneConfig(timerBudgetGuard = false, setbackSettle = true, settleTicks = 3)
        )
        assertEquals(20.0f, engine.effectiveTimerCeiling())

        engine.onRealSetback(3)
        assertTrue(engine.isSettling)
        assertEquals(3, engine.remainingSettleTicks)
        // Even with TimerBudgetGuard OFF, settle forces timer ceiling to 1.0f
        assertEquals(1.0f, engine.effectiveTimerCeiling())
        assertEquals(1.0f, engine.clampTimerSpeed(1.5f))

        // Critical protocol packets MUST NEVER be cancelled during settle!
        assertEquals(PacketDecision.ALLOW, engine.evaluateSettlePacket(OutgoingPacketKind.TELEPORT_CONFIRM))
        // Post-teleport confirmation MovePlayer immediately following AcceptTeleportation MUST be allowed
        assertEquals(PacketDecision.ALLOW, engine.evaluateSettlePacket(OutgoingPacketKind.MOVE_PLAYER))
        assertEquals(PacketDecision.ALLOW, engine.evaluateSettlePacket(OutgoingPacketKind.PONG))
        assertEquals(PacketDecision.ALLOW, engine.evaluateSettlePacket(OutgoingPacketKind.KEEP_ALIVE))

        // Normal single move packet for the tick is allowed, extra movement bursts are cancelled
        // SPRINT_START must NEVER be cancelled (would desync LocalPlayer.wasSprinting); instead client clears sprint
        assertTrue(engine.shouldSuppressClientSprint())
        assertEquals(PacketDecision.ALLOW, engine.evaluateSettlePacket(OutgoingPacketKind.MOVE_PLAYER))
        assertEquals(PacketDecision.CANCEL, engine.evaluateSettlePacket(OutgoingPacketKind.MOVE_PLAYER))
        assertEquals(PacketDecision.ALLOW, engine.evaluateSettlePacket(OutgoingPacketKind.SPRINT_START))

        // Decrements once per game tick and expires cleanly after 3 ticks
        engine.onGameTick()
        assertTrue(engine.isSettling)
        assertEquals(2, engine.remainingSettleTicks)
        engine.onGameTick()
        assertTrue(engine.isSettling)
        assertEquals(1, engine.remainingSettleTicks)
        engine.onGameTick()
        assertFalse(engine.isSettling)
        assertFalse(engine.shouldSuppressClientSprint())
        assertEquals(0, engine.remainingSettleTicks)
        assertEquals(20.0f, engine.effectiveTimerCeiling())

        // Single-tick settle window (settleTicks = 1) is active before tick 1 decrement and expires after tick 1
        engine.onRealSetback(1)
        assertTrue(engine.isSettling)
        assertEquals(1.0f, engine.currentTimerCeiling())
        engine.onGameTick()
        assertFalse(engine.isSettling)
        assertEquals(null, engine.currentTimerCeiling())

        // Out-of-bounds settleTicks are clamped to 1..8
        engine.onRealSetback(99)
        assertEquals(8, engine.remainingSettleTicks)
        engine.resetSession()
        assertFalse(engine.isSettling)
        assertEquals(0, engine.remainingSettleTicks)
    }

    @Test
    fun `withSyntheticSwingGuard is thread-local and timer ceiling never accelerates slowdowns`() {
        val engine = newActiveEngine(profile = AntiCheatProfile.NCP)
        assertEquals(
            InteractionDecision.PREPEND_SWING_THEN_ALLOW,
            engine.onOutgoingInteraction(isOlderThanOrEqual18 = false)
        )
        // Other thread must NOT observe main thread's ThreadLocal synthetic swing guard
        var otherThreadDecision: PacketDecision? = null
        engine.withSyntheticSwingGuard {
            val worker = Thread {
                otherThreadDecision = engine.onOutgoingSwing(isOlderThanOrEqual18 = false)
            }
            worker.start()
            worker.join()
        }
        assertEquals(PacketDecision.CANCEL, otherThreadDecision)

        // Slowdown (< 1.0f) passes through untouched without incrementing clamp counter
        val grimEngine = newActiveEngine(profile = AntiCheatProfile.GRIM_AC)
        assertEquals(1.0f, grimEngine.currentTimerCeiling())
        assertEquals(0.5f, grimEngine.clampTimerSpeed(0.5f))
        assertEquals(0L, grimEngine.snapshotStats().timerClampedCount)

        // Vanilla returns null ceiling (non-counting hot path)
        val vanillaEngine = newActiveEngine(profile = AntiCheatProfile.VANILLA)
        assertEquals(null, vanillaEngine.currentTimerCeiling())
    }

    // --- Rule 5: TIMER_BUDGET_GUARD ---

    @Test
    fun `TimerBudgetGuard enforces profile and strictness ceilings and tracks stats`() {
        val cases = listOf(
            Triple(AntiCheatProfile.GRIM_AC, AdaptStrictness.ANARCHY_LOOSE, 1.0f),
            Triple(AntiCheatProfile.POLAR, AdaptStrictness.BALANCED, 1.0f),
            Triple(AntiCheatProfile.INTAVE, AdaptStrictness.ANARCHY_LOOSE, 1.0f),
            Triple(AntiCheatProfile.NCP, AdaptStrictness.CONSERVATIVE, 1.0f),
            Triple(AntiCheatProfile.NCP, AdaptStrictness.BALANCED, 1.08f),
            Triple(AntiCheatProfile.NCP, AdaptStrictness.ANARCHY_LOOSE, 1.15f),
            Triple(AntiCheatProfile.ANARCHY_STRICT, AdaptStrictness.CONSERVATIVE, 1.0f),
            Triple(AntiCheatProfile.ANARCHY_STRICT, AdaptStrictness.BALANCED, 1.02f),
            Triple(AntiCheatProfile.ANARCHY_STRICT, AdaptStrictness.ANARCHY_LOOSE, 1.08f),
            Triple(AntiCheatProfile.VANILLA, AdaptStrictness.BALANCED, 20.0f)
        )

        for ((profile, strictness, expectedCeiling) in cases) {
            val engine = newActiveEngine(profile = profile, strictness = strictness)
            assertEquals(
                expectedCeiling,
                engine.effectiveTimerCeiling(),
                1e-4f,
                "Ceiling mismatch for $profile / $strictness"
            )
            if (expectedCeiling < 2.0f) {
                val clamped = engine.clampTimerSpeed(2.0f)
                assertTrue(abs(clamped - expectedCeiling) < 1e-4f)
                assertEquals(1L, engine.snapshotStats().timerClampedCount)
            } else {
                assertEquals(2.0f, engine.clampTimerSpeed(2.0f))
                assertEquals(0L, engine.snapshotStats().timerClampedCount)
            }
        }

        // Non-finite timer speed safely falls back to 1.0f
        val engine = newActiveEngine(profile = AntiCheatProfile.GRIM_AC)
        assertEquals(1.0f, engine.clampTimerSpeed(Float.NaN))
        assertEquals(1.0f, engine.clampTimerSpeed(Float.POSITIVE_INFINITY))
    }

    @Test
    fun `HygieneStats aggregates all counters accurately and resets cleanly`() {
        val engine = newActiveEngine(profile = AntiCheatProfile.GRIM_AC)
        engine.onOutgoingSlot(1)
        engine.onOutgoingSlot(1) // +1 dedupSlot
        engine.onOutgoingRotation(0f, 100f, 0.5f) // +1 rotation
        engine.onOutgoingStateCommand(StateCommand.START_SPRINTING)
        engine.onOutgoingStateCommand(StateCommand.START_SPRINTING) // +1 actionOrder
        engine.onRealSetback(2) // +1 settle
        engine.clampTimerSpeed(1.5f) // +1 timer

        val stats = engine.snapshotStats()
        assertEquals(1L, stats.dedupSlotCount)
        assertEquals(1L, stats.rotationSanitizedCount)
        assertEquals(1L, stats.actionOrderCount)
        assertEquals(1L, stats.setbackSettleCount)
        assertEquals(1L, stats.timerClampedCount)
        assertEquals(5L, stats.totalSanitized)

        engine.resetStats()
        assertEquals(0L, engine.snapshotStats().totalSanitized)
    }
}
