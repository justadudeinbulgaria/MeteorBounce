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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.ScreenEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.integration.backend.BrowserBackendManager
import net.ccbluex.liquidbounce.integration.interop.ClientInteropServer
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.integration.screen.ScreenManager
import net.ccbluex.liquidbounce.integration.theme.ThemeManager
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention.READ_FINAL_STATE
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.GenericMessageScreen
import net.minecraft.client.gui.screens.LevelLoadingScreen
import net.minecraft.client.gui.screens.ProgressScreen
import net.minecraft.client.gui.screens.Screen
import kotlin.math.abs

/**
 * Tracks Minecraft loading screens ([LevelLoadingScreen], [ConnectScreen],
 * [ProgressScreen], [GenericMessageScreen]), emits throttled [LoadingStateEvent]
 * updates to the `/loading` CEF overlay, and coordinates safe handoff between
 * native pre-CEF / pre-ready splash rendering and the 240 Hz CEF overlay.
 */
internal object LoadingScreenTracker : EventListener {

    @Volatile
    var currentSnapshot: LoadingSnapshot = LoadingSnapshot.INACTIVE
        internal set

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        syncSnapshotFromScreen(mc.gui.screen())
    }

    @Suppress("unused")
    private val screenHandler = handler<ScreenEvent>(priority = READ_FINAL_STATE) { event ->
        if (!event.isCancelled) {
            syncSnapshotFromScreen(event.screen)
        }
    }

    @JvmStatic
    fun notifyStatusChanged() {
        if (!mc.isSameThread) {
            mc.execute { syncSnapshotFromScreen(mc.gui.screen()) }
            return
        }
        syncSnapshotFromScreen(mc.gui.screen())
    }

    @JvmStatic
    fun isOverlayActive(): Boolean = resolveOverlayGateState().active

    @JvmStatic
    fun isOverlayReady(): Boolean = resolveOverlayGateState().ready

    fun performAction(action: String): Boolean {
        if (action != "cancel" && action != "proceed") return false
        if (currentSnapshot.action != action) return false

        mc.execute {
            val screen = mc.gui.screen() ?: return@execute
            if (screen is LoadingScreenBridge) {
                screen.`liquidbounce$performLoadingAction`(action)
            } else if (action == "proceed" && screen is LevelLoadingScreen) {
                mc.gui.setScreen(null)
            }
        }
        return true
    }

    fun shouldEmitUpdate(previous: LoadingSnapshot, next: LoadingSnapshot): Boolean {
        if (previous == next) return false
        if (previous.copy(progress = next.progress) != next) return true
        return hasProgressChanged(previous.progress, next.progress)
    }

    @Suppress("LongParameterList")
    fun evaluateOverlayState(
        selfDestructed: Boolean,
        basicMode: Boolean,
        interopSkipping: Boolean,
        browserInitialized: Boolean,
        hasMainBrowser: Boolean,
        screenType: CustomScreenType?,
        acknowledged: Boolean,
        hasTexture: Boolean,
    ): OverlayGateState {
        val bypassed = selfDestructed || basicMode || interopSkipping
        val browserReady = browserInitialized && hasMainBrowser
        val active = !bypassed && browserReady && screenType == CustomScreenType.LOADING
        val ready = active && acknowledged && hasTexture
        return OverlayGateState(active = active, ready = ready)
    }

    fun shouldHideMainBrowserForNativeSplash(
        overlayIsLoading: Boolean,
        screenIsTaskProgress: Boolean,
        selfDestructed: Boolean,
        overlayIsPausing: Boolean = true,
    ): Boolean = !selfDestructed && ((overlayIsLoading && overlayIsPausing) || screenIsTaskProgress)

    fun shouldSkipInvalidate(
        prevType: CustomScreenType?,
        nextType: CustomScreenType?,
    ): Boolean = prevType == CustomScreenType.LOADING && nextType == CustomScreenType.LOADING

    fun shouldIgnoreResourceReload(
        isInitialized: Boolean,
        overlayIsLoading: Boolean,
    ): Boolean = !isInitialized || overlayIsLoading

    fun shouldDeferForcedReload(
        screenType: CustomScreenType?,
    ): Boolean = screenType == CustomScreenType.LOADING

    fun shouldHideNonMainBrowserForLoading(
        isMainBrowser: Boolean,
        loadingOverlayActive: Boolean,
    ): Boolean = !isMainBrowser && loadingOverlayActive
}

private fun syncSnapshotFromScreen(screen: Screen?) {
    val next = extractSnapshot(screen)
    if (!LoadingScreenTracker.shouldEmitUpdate(LoadingScreenTracker.currentSnapshot, next)) return

    LoadingScreenTracker.currentSnapshot = next
    EventManager.callEvent(LoadingStateEvent(next))
}

private fun resolveOverlayGateState(): OverlayGateState {
    val mainBrowser = ScreenManager.mainBrowser
    return LoadingScreenTracker.evaluateOverlayState(
        selfDestructed = SelfDestruct.isDestructed,
        basicMode = ThemeManager.isBasicMode,
        interopSkipping = ClientInteropServer.isSkipping,
        browserInitialized = BrowserBackendManager.isInitialized,
        hasMainBrowser = mainBrowser != null,
        screenType = ScreenManager.screen?.type,
        acknowledged = ScreenManager.screenAcknowledgement.confirmed,
        hasTexture = mainBrowser?.texture != null,
    )
}

private const val PROGRESS_EPSILON = 0.005f - 1e-6f

private fun extractSnapshot(screen: Screen?): LoadingSnapshot {
    if (screen == null) return LoadingSnapshot.INACTIVE
    if (screen is LoadingScreenBridge) return screen.`liquidbounce$loadingSnapshot`()
    return when (screen) {
        is LevelLoadingScreen -> LoadingSnapshot(
            active = true,
            kind = "level",
            title = "Loading World",
            status = screen.title.string.ifBlank { "Preparing chunks..." },
            action = "proceed",
            actionLabel = "Proceed",
        )
        is ConnectScreen -> LoadingSnapshot(
            active = true,
            kind = "connect",
            title = "Connecting to Server",
            status = screen.title.string.ifBlank { "Connecting..." },
            action = "cancel",
            actionLabel = "Cancel",
        )
        is ProgressScreen -> LoadingSnapshot(
            active = true,
            kind = "progress",
            title = screen.title.string.ifBlank { "Loading" },
            status = "",
        )
        is GenericMessageScreen -> LoadingSnapshot(
            active = true,
            kind = "message",
            title = screen.title.string.ifBlank { "Working..." },
            status = "",
        )
        else -> LoadingSnapshot.INACTIVE
    }
}

private fun hasProgressChanged(previous: Float?, next: Float?): Boolean {
    if (previous == null || next == null) return previous != next
    if (next >= 1.0f && previous < 1.0f) return true
    return abs(next - previous) >= PROGRESS_EPSILON
}
