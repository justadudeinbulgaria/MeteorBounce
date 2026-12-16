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
package net.ccbluex.liquidbounce.integration.screen

import net.ccbluex.liquidbounce.integration.loading.LoadingScreenTracker
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class ScreenRecoveryWatchdogTest {

    @Test
    fun `non-pausing LoadingOverlay from Remove Reloading Screen does not hide main browser`() {
        assertTrue(
            LoadingScreenTracker.shouldHideMainBrowserForNativeSplash(
                overlayIsLoading = true,
                overlayIsPausing = true,
                screenIsTaskProgress = false,
                selfDestructed = false,
            ),
            "Vanilla pausing LoadingOverlay must still hide main browser",
        )
        assertFalse(
            LoadingScreenTracker.shouldHideMainBrowserForNativeSplash(
                overlayIsLoading = true,
                overlayIsPausing = false,
                screenIsTaskProgress = false,
                selfDestructed = false,
            ),
            "Non-pausing background LoadingOverlay (e.g. RRLS) must NOT hide main browser over CustomSharedMinecraftScreen",
        )
    }

    @Test
    fun `ScreenManager bypasses custom screens when either interopSkipping or browserDisabled is true`() {
        assertFalse(ScreenRecoveryCoordinator.shouldBypassCustomScreens(interopSkipping = false, browserDisabled = false))
        assertTrue(ScreenRecoveryCoordinator.shouldBypassCustomScreens(interopSkipping = true, browserDisabled = false))
        assertTrue(ScreenRecoveryCoordinator.shouldBypassCustomScreens(interopSkipping = false, browserDisabled = true))
        assertTrue(ScreenRecoveryCoordinator.shouldBypassCustomScreens(interopSkipping = true, browserDisabled = true))
    }

    @Test
    fun `watchdog disables Windows AcceleratedPaint once after unpainted timeout`() {
        val watchdog = ScreenRecoveryWatchdog()

        // Within grace period: no action, no fallback
        assertEquals(
            ScreenRecoveryAction.NONE,
            watchdog.evaluate(
                nowMs = 1_000L,
                isCustomScreenActive = true,
                isHiddenBySplash = false,
                hasMainBrowser = true,
                hasTexture = false,
                screenAcknowledged = false,
                acceleratedPaintEnabled = true,
            ),
        )
        assertEquals(
            ScreenRecoveryAction.NONE,
            watchdog.evaluate(
                nowMs = 4_999L,
                isCustomScreenActive = true,
                isHiddenBySplash = false,
                hasMainBrowser = true,
                hasTexture = false,
                screenAcknowledged = false,
                acceleratedPaintEnabled = true,
            ),
        )

        // At >= 4_000ms elapsed with AcceleratedPaint ON and no texture -> auto-disable GPU paint
        assertEquals(
            ScreenRecoveryAction.DISABLE_ACCELERATED_PAINT,
            watchdog.evaluate(
                nowMs = 5_000L,
                isCustomScreenActive = true,
                isHiddenBySplash = false,
                hasMainBrowser = true,
                hasTexture = false,
                screenAcknowledged = false,
                acceleratedPaintEnabled = true,
            ),
        )

        // Must never trigger DISABLE_ACCELERATED_PAINT a second time in the same session
        assertEquals(
            ScreenRecoveryAction.NONE,
            watchdog.evaluate(
                nowMs = 6_000L,
                isCustomScreenActive = true,
                isHiddenBySplash = false,
                hasMainBrowser = true,
                hasTexture = false,
                screenAcknowledged = false,
                acceleratedPaintEnabled = true,
            ),
        )
    }

    @Test
    fun `watchdog retries bounded reloads when software browser stays unpainted or unacknowledged`() {
        val watchdog = ScreenRecoveryWatchdog()

        fun eval(nowMs: Long, hasTexture: Boolean = false, ack: Boolean = false) = watchdog.evaluate(
            nowMs = nowMs,
            isCustomScreenActive = true,
            isHiddenBySplash = false,
            hasMainBrowser = true,
            hasTexture = hasTexture,
            screenAcknowledged = ack,
            acceleratedPaintEnabled = false,
        )

        assertEquals(ScreenRecoveryAction.NONE, eval(0L))
        assertEquals(ScreenRecoveryAction.RELOAD_BROWSER, eval(3_000L))
        assertFalse(watchdog.isNativeFallbackVisible(nowMs = 3_000L))
        assertTrue(watchdog.isNativeFallbackVisible(nowMs = 5_000L))
        assertEquals(ScreenRecoveryAction.RESTART_BROWSER, eval(6_500L))
        assertEquals(ScreenRecoveryAction.NONE, eval(20_000L))
        assertTrue(watchdog.isNativeFallbackVisible(nowMs = 20_000L))

        // Once texture paints and screen is acknowledged, fallback hides immediately
        assertEquals(ScreenRecoveryAction.NONE, eval(20_500L, hasTexture = true, ack = true))
        assertFalse(watchdog.isNativeFallbackVisible(nowMs = 20_500L))
    }

    @Test
    fun `watchdog reloads desynced browser when texture is painted but route was never acknowledged`() {
        val watchdog = ScreenRecoveryWatchdog()

        assertEquals(
            ScreenRecoveryAction.NONE,
            watchdog.evaluate(
                nowMs = 10_000L,
                isCustomScreenActive = true,
                isHiddenBySplash = false,
                hasMainBrowser = true,
                hasTexture = true,
                screenAcknowledged = false,
                acceleratedPaintEnabled = false,
            ),
        )

        assertEquals(
            ScreenRecoveryAction.RELOAD_BROWSER,
            watchdog.evaluate(
                nowMs = 13_500L,
                isCustomScreenActive = true,
                isHiddenBySplash = false,
                hasMainBrowser = true,
                hasTexture = true,
                screenAcknowledged = false,
                acceleratedPaintEnabled = false,
            ),
        )
    }

    @Test
    fun `watchdog exposes native fallback when mainBrowser stays null past threshold`() {
        val watchdog = ScreenRecoveryWatchdog()

        assertEquals(
            ScreenRecoveryAction.NONE,
            watchdog.evaluate(
                nowMs = 1_000L,
                isCustomScreenActive = true,
                isHiddenBySplash = false,
                hasMainBrowser = false,
                hasTexture = false,
                screenAcknowledged = false,
                acceleratedPaintEnabled = false,
            ),
        )
        assertFalse(watchdog.isNativeFallbackVisible(nowMs = 4_000L))
        assertTrue(watchdog.isNativeFallbackVisible(nowMs = 6_500L))

        // While hidden by blocking native splash, clock resets and fallback stays hidden
        assertEquals(
            ScreenRecoveryAction.NONE,
            watchdog.evaluate(
                nowMs = 7_000L,
                isCustomScreenActive = true,
                isHiddenBySplash = true,
                hasMainBrowser = false,
                hasTexture = false,
                screenAcknowledged = false,
                acceleratedPaintEnabled = false,
            ),
        )
        assertFalse(watchdog.isNativeFallbackVisible(nowMs = 7_000L))
    }
}
