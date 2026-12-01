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

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AutomationRenderThrottleTest {

    @Test
    fun `throttled mode budget grants Metal GPU dispatch and high sample count with active banner`() {
        val budget = TungstenComputeGovernor.decideBudget(
            automationActive = true,
            throttleEnabled = true,
            p95FrameMs = 33.3,
            minFpsTarget = 90,
            metalAvailable = true,
        )
        assertTrue(budget.allowGpuDispatch)
        assertEquals(2048, budget.mppiSamples)
        assertEquals(10.0f, budget.plannerSliceMs)
        assertTrue(budget.throttleBannerActive)
        assertFalse(budget.unthrottledDegradedWarning)
    }

    @Test
    fun `unthrottled mode routes rollouts to C++ SIMD under GPU render load and uses GPU when headroom exists`() {
        // 90 FPS target => 11.11ms frame budget; 70% threshold = 7.77ms. p95=9.5ms exceeds threshold -> CPU SIMD!
        val busyBudget = TungstenComputeGovernor.decideBudget(
            automationActive = true,
            throttleEnabled = false,
            p95FrameMs = 9.5,
            minFpsTarget = 90,
            metalAvailable = true,
        )
        assertFalse(busyBudget.allowGpuDispatch, "Busy GPU rendering must route MPPI rollouts to C++20 SIMD")
        assertTrue(busyBudget.mppiSamples in 256..512)
        assertEquals(24, busyBudget.horizonTicks, "Unthrottled SIMD mode must keep full 24-tick parkour lookahead")
        assertEquals(2.0f, busyBudget.plannerSliceMs)
        assertFalse(busyBudget.throttleBannerActive)
        assertTrue(busyBudget.unthrottledDegradedWarning)

        // Ample GPU headroom (p95 = 4.0ms < 7.77ms) -> Metal GPU allowed at moderate 1024 samples
        val lightBudget = TungstenComputeGovernor.decideBudget(
            automationActive = true,
            throttleEnabled = false,
            p95FrameMs = 4.0,
            minFpsTarget = 90,
            metalAvailable = true,
        )
        assertTrue(lightBudget.allowGpuDispatch)
        assertEquals(1024, lightBudget.mppiSamples)
        assertEquals(24, lightBudget.horizonTicks)
        assertFalse(lightBudget.throttleBannerActive)
        assertTrue(lightBudget.unthrottledDegradedWarning)
    }

    @Test
    fun `render state controller snapshots and idempotently restores user FPS VSync and culling across nested exits`() {
        var curFps = 260
        var curVsync = false
        var curMobDist = 48f

        val stateMachine = RenderThrottleStateController(
            readState = { RenderSettingsSnapshot(curFps, curVsync, curMobDist) },
            writeState = { snap ->
                curFps = snap.fpsLimit
                curVsync = snap.vsync
                curMobDist = snap.maxMobDistance
            },
        )

        // Enter boost mode (30 FPS, mobDist = 24f)
        stateMachine.sync(shouldThrottle = true, boostFpsCap = 30, boostMobDist = 24f)
        assertTrue(stateMachine.isThrottlingActive)
        assertEquals(30, curFps)
        assertFalse(curVsync)
        assertEquals(24f, curMobDist)

        // Re-entering while already throttled must NOT overwrite the original (260, false, 48f) baseline!
        stateMachine.sync(shouldThrottle = true, boostFpsCap = 25, boostMobDist = 20f)
        assertEquals(25, curFps)

        // Swapchain safety: mid-frame renderLevel cancellation must NEVER occur (prevents double-buffer strobe!)
        assertFalse(AutomationRenderThrottle.shouldSkipWorldRenderFrame(hasOpenScreen = false))
        assertFalse(AutomationRenderThrottle.shouldSkipWorldRenderFrame(hasOpenScreen = true))

        // Repeated pause / disconnect / disable exits restore original user settings idempotently
        stateMachine.onAutomationPaused()
        assertFalse(stateMachine.isThrottlingActive)
        assertEquals(260, curFps)
        assertFalse(curVsync)
        assertEquals(48f, curMobDist)

        // Mutate user FPS while unthrottled and confirm duplicate exits do not clobber it
        curFps = 144
        stateMachine.onWorldDisconnect()
        stateMachine.onDisable()
        assertEquals(144, curFps)
    }

    @Test
    fun `disabling ThrottleRenderForSpeed emits explicit speed degradation warning`() {
        var capturedWarning: String? = null
        AutomationRenderThrottle.onThrottleToggleChanged(
            previous = true,
            current = false,
            warn = { msg -> capturedWarning = msg },
        )
        val msg = capturedWarning
        assertNotNull(msg)
        assertTrue(msg.contains("speed", ignoreCase = true))
        assertTrue(msg.contains("FPS", ignoreCase = true))
    }
}
