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
package net.ccbluex.liquidbounce.integration.loading

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class LoadingScreenTrackerTest {

    @Test
    fun `shouldEmitUpdate throttles sub-threshold progress jitter and emits meaningful changes`() {
        val base = LoadingSnapshot(
            active = true,
            kind = "level",
            title = "Loading World",
            status = "Preparing chunks...",
            substatus = null,
            progress = 0.400f,
            action = "proceed",
            actionLabel = "Proceed",
        )

        assertFalse(LoadingScreenTracker.shouldEmitUpdate(base, base))
        assertFalse(LoadingScreenTracker.shouldEmitUpdate(base, base.copy(progress = 0.404f)))
        assertTrue(LoadingScreenTracker.shouldEmitUpdate(base, base.copy(progress = 0.405f)))
        assertTrue(
            LoadingScreenTracker.shouldEmitUpdate(
                base.copy(progress = 0.997f),
                base.copy(progress = 1.0f),
            )
        )
        assertTrue(LoadingScreenTracker.shouldEmitUpdate(base, base.copy(progress = null)))
        assertTrue(LoadingScreenTracker.shouldEmitUpdate(base.copy(progress = null), base))
        assertTrue(LoadingScreenTracker.shouldEmitUpdate(base, base.copy(status = "Ready to play")))
        assertTrue(LoadingScreenTracker.shouldEmitUpdate(base, base.copy(substatus = "Client ⟺ Server")))
        assertTrue(LoadingScreenTracker.shouldEmitUpdate(base, base.copy(kind = "connect")))
        assertTrue(LoadingScreenTracker.shouldEmitUpdate(base, base.copy(action = "cancel")))
        assertTrue(LoadingScreenTracker.shouldEmitUpdate(base, LoadingSnapshot.INACTIVE))
    }

    @Test
    fun `evaluateOverlayState distinguishes active vs ready`() {
        assertEquals(
            OverlayGateState(active = true, ready = false),
            gate(acknowledged = false, hasTexture = true),
        )
        assertEquals(
            OverlayGateState(active = true, ready = false),
            gate(acknowledged = true, hasTexture = false),
        )
        assertEquals(
            OverlayGateState(active = true, ready = true),
            gate(acknowledged = true, hasTexture = true),
        )
    }

    @Test
    fun `evaluateOverlayState respects bypass gates`() {
        val bypassCases = listOf(
            gate(selfDestructed = true),
            gate(basicMode = true),
            gate(interopSkipping = true),
            gate(browserInitialized = false),
            gate(hasMainBrowser = false),
            gate(screenType = CustomScreenType.TITLE),
        )
        bypassCases.forEach { state ->
            assertEquals(OverlayGateState(active = false, ready = false), state)
        }
    }

    @Suppress("LongParameterList")
    private fun gate(
        selfDestructed: Boolean = false,
        basicMode: Boolean = false,
        interopSkipping: Boolean = false,
        browserInitialized: Boolean = true,
        hasMainBrowser: Boolean = true,
        screenType: CustomScreenType? = CustomScreenType.LOADING,
        acknowledged: Boolean = true,
        hasTexture: Boolean = true,
    ): OverlayGateState = LoadingScreenTracker.evaluateOverlayState(
        selfDestructed = selfDestructed,
        basicMode = basicMode,
        interopSkipping = interopSkipping,
        browserInitialized = browserInitialized,
        hasMainBrowser = hasMainBrowser,
        screenType = screenType,
        acknowledged = acknowledged,
        hasTexture = hasTexture,
    )

    @Test
    fun `shouldHideMainBrowserForNativeSplash hides only for LoadingOverlay or TaskProgressScreen when not destructed`() {
        assertTrue(
            LoadingScreenTracker.shouldHideMainBrowserForNativeSplash(
                overlayIsLoading = true,
                screenIsTaskProgress = false,
                selfDestructed = false,
            )
        )
        assertTrue(
            LoadingScreenTracker.shouldHideMainBrowserForNativeSplash(
                overlayIsLoading = false,
                screenIsTaskProgress = true,
                selfDestructed = false,
            )
        )
        assertFalse(
            LoadingScreenTracker.shouldHideMainBrowserForNativeSplash(
                overlayIsLoading = true,
                screenIsTaskProgress = true,
                selfDestructed = true,
            )
        )
        assertFalse(
            LoadingScreenTracker.shouldHideMainBrowserForNativeSplash(
                overlayIsLoading = false,
                screenIsTaskProgress = false,
                selfDestructed = false,
            )
        )
    }

    @Test
    fun `shouldSkipInvalidate returns true only for LOADING to LOADING transitions`() {
        assertTrue(LoadingScreenTracker.shouldSkipInvalidate(CustomScreenType.LOADING, CustomScreenType.LOADING))
        assertFalse(LoadingScreenTracker.shouldSkipInvalidate(null, CustomScreenType.LOADING))
        assertFalse(LoadingScreenTracker.shouldSkipInvalidate(CustomScreenType.LOADING, null))
        assertFalse(LoadingScreenTracker.shouldSkipInvalidate(CustomScreenType.TITLE, CustomScreenType.LOADING))
        assertFalse(LoadingScreenTracker.shouldSkipInvalidate(CustomScreenType.LOADING, CustomScreenType.HUD))
        assertFalse(LoadingScreenTracker.shouldSkipInvalidate(CustomScreenType.TITLE, CustomScreenType.MULTIPLAYER))
    }

    @Test
    fun `shouldIgnoreResourceReload ignores boot reloads and shouldDeferForcedReload protects active loading`() {
        assertTrue(LoadingScreenTracker.shouldIgnoreResourceReload(isInitialized = false, overlayIsLoading = false))
        assertTrue(LoadingScreenTracker.shouldIgnoreResourceReload(isInitialized = true, overlayIsLoading = true))
        assertFalse(LoadingScreenTracker.shouldIgnoreResourceReload(isInitialized = true, overlayIsLoading = false))

        assertTrue(LoadingScreenTracker.shouldDeferForcedReload(CustomScreenType.LOADING))
        assertFalse(LoadingScreenTracker.shouldDeferForcedReload(CustomScreenType.HUD))
        assertFalse(LoadingScreenTracker.shouldDeferForcedReload(null))

        assertTrue(
            LoadingScreenTracker.shouldHideNonMainBrowserForLoading(
                isMainBrowser = false,
                loadingOverlayActive = true,
            )
        )
        assertFalse(
            LoadingScreenTracker.shouldHideNonMainBrowserForLoading(
                isMainBrowser = true,
                loadingOverlayActive = true,
            )
        )
        assertFalse(
            LoadingScreenTracker.shouldHideNonMainBrowserForLoading(
                isMainBrowser = false,
                loadingOverlayActive = false,
            )
        )
    }

    @Test
    fun `CustomScreenType loading and LoadingStateEvent tag are registered`() {
        assertEquals(CustomScreenType.LOADING, CustomScreenType.byName("loading"))
        assertEquals(LoadingStateEvent::class.java, EventManager.eventClassByName("loadingState"))
    }
}
