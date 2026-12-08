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

import net.ccbluex.liquidbounce.features.module.modules.misc.ModuleFlagCheck
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.LagbackTracker
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RecoveryAction
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.entity.PositionMoveRotation
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AntiCheatPilotCoordinationTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @BeforeEach
    fun setUp() {
        AntiCheatService.resetForTesting()
    }

    @AfterEach
    fun tearDown() {
        AntiCheatService.resetForTesting()
    }

    private fun packet(id: Int): ClientboundPlayerPositionPacket = ClientboundPlayerPositionPacket(
        id,
        PositionMoveRotation(Vec3(1.0, 0.0, 0.0), Vec3.ZERO, 0f, 0f),
        emptySet(),
    )

    private fun snapshot(nowMs: Long, tickCount: Int = 100, distance: Double = 2.0): PositionSnapshot =
        PositionSnapshot(
            nowMs = nowMs,
            tickCount = tickCount,
            deltaPos = Vec3(distance, 0.0, 0.0),
            distance = distance,
            targetYaw = 0f,
            targetPitch = 0f,
            deltaYaw = 0f,
            deltaPitch = 0f,
            forcedRotation = false,
            forcedRotationOnly = false,
            isDeadOrSpectator = false,
        )

    @Test
    fun `confirmed setback triggers Tungsten rubberband reset hook while legitimate teleports do not`() {
        val resetCalls = AtomicInteger(0)
        AntiCheatService.onConfirmedSetbackResetHook = { resetCalls.incrementAndGet() }

        // Legitimate Ender Pearl teleport must NOT trigger Tungsten reset
        AntiCheatService.watchdogFilter.onEnderPearlUsed(nowMs = 10_000L)
        val pearlOutcome = AntiCheatService.handlePositionPacketForTest(
            packet = packet(1),
            snapshot = snapshot(nowMs = 10_400L, distance = 12.0),
        )
        assertNotNull(pearlOutcome)
        assertFalse(pearlOutcome.isRealSetback)
        assertEquals(TeleportIgnoreReason.ENDER_PEARL, pearlOutcome.ignoreReason)
        assertEquals(0, resetCalls.get())

        // Legitimate Chorus Fruit teleport must NOT trigger Tungsten reset
        AntiCheatService.watchdogFilter.onChorusFruitConsumed(nowMs = 12_000L)
        val chorusOutcome = AntiCheatService.handlePositionPacketForTest(
            packet = packet(2),
            snapshot = snapshot(nowMs = 12_300L, distance = 6.0),
        )
        assertNotNull(chorusOutcome)
        assertFalse(chorusOutcome.isRealSetback)
        assertEquals(TeleportIgnoreReason.CHORUS_FRUIT, chorusOutcome.ignoreReason)
        assertEquals(0, resetCalls.get())

        // Confirmed real setback MUST trigger Tungsten rubberband reset hook
        val setbackOutcome = AntiCheatService.handlePositionPacketForTest(
            packet = packet(3),
            snapshot = snapshot(nowMs = 15_000L, distance = 2.5),
        )
        assertNotNull(setbackOutcome)
        assertTrue(setbackOutcome.isRealSetback)
        assertEquals(1, resetCalls.get())
    }

    @Test
    fun `shared packet classification caches per packet instance without double-consuming pearl windows`() {
        // Order 1: SmartRecovery classifies first, then AntiCheatService handles the same packet
        AntiCheatService.watchdogFilter.onEnderPearlUsed(nowMs = 20_000L)
        val pearlPkt1 = packet(10)
        val snap1 = snapshot(nowMs = 20_500L, distance = 10.0)
        val recoveryResult = AntiCheatService.classifyPositionPacketForTest(pearlPkt1, snap1)
        assertNotNull(recoveryResult)
        assertFalse(recoveryResult.isRealSetback)
        assertEquals(TeleportIgnoreReason.ENDER_PEARL, recoveryResult.ignoreReason)

        val watchdogOutcome = AntiCheatService.handlePositionPacketForTest(pearlPkt1, snap1)
        assertNotNull(watchdogOutcome)
        assertFalse(watchdogOutcome.isRealSetback)
        assertEquals(TeleportIgnoreReason.ENDER_PEARL, watchdogOutcome.ignoreReason)
        assertEquals(1, AntiCheatService.watchdogFilter.ignoredTeleportsCount)

        // Order 2: AntiCheatService handles first, then SmartRecovery queries the same packet
        AntiCheatService.watchdogFilter.onChorusFruitConsumed(nowMs = 30_000L)
        val chorusPkt2 = packet(11)
        val snap2 = snapshot(nowMs = 30_400L, distance = 5.0)
        val outcome2 = AntiCheatService.handlePositionPacketForTest(chorusPkt2, snap2)
        assertNotNull(outcome2)
        assertFalse(outcome2.isRealSetback)
        assertEquals(TeleportIgnoreReason.CHORUS_FRUIT, outcome2.ignoreReason)

        val cachedForRecovery = AntiCheatService.classifyPositionPacket(chorusPkt2)
        assertNotNull(cachedForRecovery)
        assertFalse(cachedForRecovery.isRealSetback)
        assertEquals(TeleportIgnoreReason.CHORUS_FRUIT, cachedForRecovery.ignoreReason)
        assertEquals(2, AntiCheatService.watchdogFilter.ignoredTeleportsCount)
    }

    @Test
    fun `ModuleFlagCheck skips zeroing deltaMovement while fall-flying to prevent Elytra stall drops`() {
        assertTrue(ModuleFlagCheck.shouldResetVelocityOnSetback(autoResetVelocity = true, isFallFlying = false))
        assertFalse(ModuleFlagCheck.shouldResetVelocityOnSetback(autoResetVelocity = true, isFallFlying = true))
        assertFalse(ModuleFlagCheck.shouldResetVelocityOnSetback(autoResetVelocity = false, isFallFlying = false))
        assertFalse(ModuleFlagCheck.shouldResetVelocityOnSetback(autoResetVelocity = false, isFallFlying = true))
    }

    private fun evalFiltered(
        tracker: LagbackTracker,
        filterResult: TeleportFilterResult,
        dist: Double,
        nowMs: Long,
    ): RecoveryAction = tracker.onFilteredTeleport(
        filterResult = filterResult,
        setbackDist = dist,
        activeUnpaused = true,
        ticksSinceWorldChange = 100,
        ahead = Triple(12, 64, -8),
        nowMs = nowMs,
    )

    @Test
    fun `SmartRecovery LagbackTracker filters pearls chorus respawns and bed wakes via TeleportContextFilter`() {
        val filter = TeleportContextFilter()
        val tracker = LagbackTracker()

        // Ender pearl inside 0.5..32.0 distance window must be ignored
        filter.onEnderPearlUsed(nowMs = 10_000L)
        val pearlFilter = filter.evaluate(nowMs = 10_600L, playerTickCount = 200, distance = 12.0)
        assertEquals(RecoveryAction.None, evalFiltered(tracker, pearlFilter, dist = 12.0, nowMs = 10_600L))

        // Chorus fruit inside 0.5..32.0 distance window must be ignored
        filter.onChorusFruitConsumed(nowMs = 20_000L)
        val chorusFilter = filter.evaluate(nowMs = 20_400L, playerTickCount = 300, distance = 7.0)
        assertEquals(RecoveryAction.None, evalFiltered(tracker, chorusFilter, dist = 7.0, nowMs = 20_400L))

        // Respawn / dimension switch grace must be ignored
        filter.onRespawn(nowMs = 30_000L)
        val respawnFilter = filter.evaluate(nowMs = 31_000L, playerTickCount = 400, distance = 4.0)
        assertEquals(RecoveryAction.None, evalFiltered(tracker, respawnFilter, dist = 4.0, nowMs = 31_000L))

        // Real setback after grace expires triggers MarkAndReplan
        val realFilter = filter.evaluate(nowMs = 35_000L, playerTickCount = 500, distance = 2.4)
        assertTrue(realFilter.isRealSetback)
        assertIs<RecoveryAction.MarkAndReplan>(evalFiltered(tracker, realFilter, dist = 2.4, nowMs = 35_000L))
        assertEquals(1, tracker.totalLagbacks)
    }
}
