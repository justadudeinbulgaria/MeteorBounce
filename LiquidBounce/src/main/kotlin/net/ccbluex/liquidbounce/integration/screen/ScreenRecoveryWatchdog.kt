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

import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.features.global.GlobalManager
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.integration.backend.BrowserBackendManager
import net.ccbluex.liquidbounce.integration.backend.browser.GlobalBrowserSettings
import net.ccbluex.liquidbounce.integration.loading.LoadingScreenTracker
import net.ccbluex.liquidbounce.integration.screen.impl.CustomSharedMinecraftScreen
import net.ccbluex.liquidbounce.integration.task.TaskProgressScreen
import net.ccbluex.liquidbounce.integration.theme.ThemeManager
import net.ccbluex.liquidbounce.utils.client.clientLogger
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.gui.screens.LoadingOverlay
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen

internal enum class ScreenRecoveryAction {
    NONE,
    DISABLE_ACCELERATED_PAINT,
    RELOAD_BROWSER,
    RESTART_BROWSER,
}

/**
 * Coordinates [ScreenRecoveryWatchdog] actions with [ScreenManager] and
 * [CustomSharedMinecraftScreen]'s native recovery overlay.
 */
internal object ScreenRecoveryCoordinator {

    private val logger = clientLogger("ScreenRecoveryCoordinator")
    val watchdog = ScreenRecoveryWatchdog()

    fun tick() {
        val currentScreen = mc.gui.screen()
        val overlay = mc.gui.overlay()
        val isHiddenBySplash = LoadingScreenTracker.shouldHideMainBrowserForNativeSplash(
            overlayIsLoading = overlay is LoadingOverlay,
            overlayIsPausing = overlay?.isPausing() ?: false,
            screenIsTaskProgress = currentScreen is TaskProgressScreen,
            selfDestructed = SelfDestruct.isDestructed,
        )
        val browser = ScreenManager.mainBrowser
        val hasTexture = browser?.texture != null
        val acceleratedEnabled = GlobalBrowserSettings.accelerated?.get() == true
        val action = watchdog.evaluate(
            nowMs = System.currentTimeMillis(),
            isCustomScreenActive = currentScreen is CustomSharedMinecraftScreen && !ThemeManager.isBasicMode,
            isHiddenBySplash = isHiddenBySplash,
            hasMainBrowser = browser != null,
            hasTexture = hasTexture,
            screenAcknowledged = ScreenManager.screenAcknowledgement.confirmed,
            acceleratedPaintEnabled = acceleratedEnabled,
        )
        when (action) {
            ScreenRecoveryAction.NONE -> Unit
            ScreenRecoveryAction.DISABLE_ACCELERATED_PAINT -> {
                logger.warn(
                    "Integration browser produced no painted frame while AcceleratedPaint was enabled " +
                        "(state=${browser?.state}, overlay=${overlay?.javaClass?.simpleName}, " +
                        "pausing=${overlay?.isPausing()}). Disabling AcceleratedPaint and restarting browser.",
                )
                disableAcceleratedPaint()
            }
            ScreenRecoveryAction.RELOAD_BROWSER -> {
                logger.warn(
                    "Integration browser appears unpainted or desynced " +
                        "(hasTexture=$hasTexture, ack=${ScreenManager.screenAcknowledgement.confirmed}, " +
                        "state=${browser?.state}, screen=${ScreenManager.screen?.type?.routeName}). Reloading UI.",
                )
                ScreenManager.update()
                browser?.forceReload()
            }
            ScreenRecoveryAction.RESTART_BROWSER -> {
                logger.warn(
                    "Integration browser still unpainted/desynced after reload " +
                        "(hasTexture=$hasTexture, ack=${ScreenManager.screenAcknowledgement.confirmed}, " +
                        "state=${browser?.state}). Restarting browser.",
                )
                ScreenManager.restart()
            }
        }
    }

    fun isLoadingHintVisible(): Boolean =
        ScreenManager.mainBrowser?.texture == null && watchdog.isLoadingHintVisible(System.currentTimeMillis())

    fun isNativeFallbackVisible(): Boolean =
        ScreenManager.mainBrowser?.texture == null && watchdog.isNativeFallbackVisible(System.currentTimeMillis())

    fun statusSummary(): String = when {
        ScreenManager.mainBrowser == null -> "Browser engine is still starting or failed to initialize."
        GlobalBrowserSettings.accelerated?.get() == true ->
            "GPU Accelerated Paint produced no frame yet (press F12 or click below)."
        watchdog.hasDisabledAcceleratedPaint() ->
            "Switched to software rendering; browser still has not painted a frame."
        else -> "WebUI has not painted a frame (possible render mod or antivirus/JCEF conflict)."
    }

    fun disableAcceleratedPaint() {
        val accelerated = GlobalBrowserSettings.accelerated ?: return
        if (accelerated.get()) {
            accelerated.set(false)
            runCatching { ConfigSystem.store(GlobalManager) }
                .onFailure { logger.warn("Failed to persist disabled AcceleratedPaint setting", it) }
        }
    }

    fun retryWebUi() {
        watchdog.resetForManualRetry(System.currentTimeMillis())
        if (ScreenManager.mainBrowser != null) {
            ScreenManager.restart()
        } else if (BrowserBackendManager.isInitialized) {
            ScreenManager.mainBrowser = ThemeManager.openInputAwareImmediate(
                ScreenManager.screen?.type,
                settings = ScreenManager.browserSettings,
            )
            ScreenManager.theme = ThemeManager.getScreenLocation(ScreenManager.screen?.type).theme
        }
    }

    fun shouldBypassCustomScreens(
        interopSkipping: Boolean,
        browserDisabled: Boolean,
    ): Boolean = interopSkipping || browserDisabled

    fun switchToVanillaMenu(fallbackScreen: Screen?) {
        ThemeManager.basicMode = true
        runCatching { ConfigSystem.store(ThemeManager) }
            .onFailure { logger.warn("Failed to persist BasicMode setting", it) }
        val target = fallbackScreen?.takeUnless { it is CustomSharedMinecraftScreen } ?: TitleScreen()
        mc.gui.setScreen(target)
    }
}

/**
 * Pure watchdog that detects when a replaced [CustomSharedMinecraftScreen] stays
 * unpainted (e.g., Windows GPU AcceleratedPaint failure, RRLS / mod render conflict,
 * or stalled CEF renderer) or unacknowledged (frontend route desync), triggers
 * bounded automatic recovery, and unlocks a native fallback overlay so the user is
 * never soft-locked on an empty background screen.
 */
internal class ScreenRecoveryWatchdog(
    private val acceleratedFallbackDelayMs: Long = DEFAULT_ACCELERATED_FALLBACK_DELAY_MS,
    private val reloadDelayMs: Long = DEFAULT_RELOAD_DELAY_MS,
    private val nativeFallbackDelayMs: Long = DEFAULT_NATIVE_FALLBACK_DELAY_MS,
    private val loadingHintDelayMs: Long = DEFAULT_LOADING_HINT_DELAY_MS,
    private val maxReloadAttempts: Int = DEFAULT_MAX_RELOAD_ATTEMPTS,
) {

    private var unpaintedSinceMs: Long? = null
    private var unacknowledgedSinceMs: Long? = null
    private var lastRecoveryAttemptMs: Long? = null
    private var reloadAttempts: Int = 0
    private var disabledAcceleratedOnce: Boolean = false

    @Suppress("LongParameterList", "ReturnCount")
    fun evaluate(
        nowMs: Long,
        isCustomScreenActive: Boolean,
        isHiddenBySplash: Boolean,
        hasMainBrowser: Boolean,
        hasTexture: Boolean,
        screenAcknowledged: Boolean,
        acceleratedPaintEnabled: Boolean,
    ): ScreenRecoveryAction {
        if (!isCustomScreenActive || isHiddenBySplash) {
            resetTracking()
            return ScreenRecoveryAction.NONE
        }

        updateIssueTimers(nowMs, hasTexture, screenAcknowledged)

        if (hasTexture && screenAcknowledged) {
            reloadAttempts = 0
            lastRecoveryAttemptMs = null
            return ScreenRecoveryAction.NONE
        }

        if (!hasMainBrowser) {
            return ScreenRecoveryAction.NONE
        }

        val unpaintedElapsed = unpaintedSinceMs?.let { nowMs - it } ?: 0L
        if (!hasTexture && acceleratedPaintEnabled && !disabledAcceleratedOnce) {
            return if (unpaintedElapsed >= acceleratedFallbackDelayMs) {
                disabledAcceleratedOnce = true
                lastRecoveryAttemptMs = nowMs
                ScreenRecoveryAction.DISABLE_ACCELERATED_PAINT
            } else {
                ScreenRecoveryAction.NONE
            }
        }

        return nextReloadAction(nowMs, unpaintedElapsed)
    }

    private fun updateIssueTimers(nowMs: Long, hasTexture: Boolean, screenAcknowledged: Boolean) {
        unpaintedSinceMs = if (hasTexture) null else unpaintedSinceMs ?: nowMs
        unacknowledgedSinceMs = if (screenAcknowledged) null else unacknowledgedSinceMs ?: nowMs
    }

    private fun nextReloadAction(nowMs: Long, unpaintedElapsed: Long): ScreenRecoveryAction {
        val issueElapsed = maxOf(
            unpaintedElapsed,
            unacknowledgedSinceMs?.let { nowMs - it } ?: 0L,
        )
        val cooldownElapsed = lastRecoveryAttemptMs?.let { nowMs - it } ?: Long.MAX_VALUE
        if (reloadAttempts >= maxReloadAttempts ||
            issueElapsed < reloadDelayMs ||
            cooldownElapsed < reloadDelayMs
        ) {
            return ScreenRecoveryAction.NONE
        }

        reloadAttempts++
        lastRecoveryAttemptMs = nowMs
        return if (reloadAttempts == 1) {
            ScreenRecoveryAction.RELOAD_BROWSER
        } else {
            ScreenRecoveryAction.RESTART_BROWSER
        }
    }

    fun isLoadingHintVisible(nowMs: Long): Boolean {
        val since = unpaintedSinceMs ?: return false
        return nowMs - since >= loadingHintDelayMs
    }

    fun isNativeFallbackVisible(nowMs: Long): Boolean {
        val since = unpaintedSinceMs ?: return false
        return nowMs - since >= nativeFallbackDelayMs
    }

    fun hasDisabledAcceleratedPaint(): Boolean = disabledAcceleratedOnce

    fun resetForManualRetry(nowMs: Long) {
        unpaintedSinceMs = nowMs
        unacknowledgedSinceMs = nowMs
        lastRecoveryAttemptMs = nowMs
        reloadAttempts = 0
    }

    private fun resetTracking() {
        unpaintedSinceMs = null
        unacknowledgedSinceMs = null
        lastRecoveryAttemptMs = null
        reloadAttempts = 0
    }

    companion object {
        const val DEFAULT_LOADING_HINT_DELAY_MS = 1_500L
        const val DEFAULT_RELOAD_DELAY_MS = 3_000L
        const val DEFAULT_ACCELERATED_FALLBACK_DELAY_MS = 4_000L
        const val DEFAULT_NATIVE_FALLBACK_DELAY_MS = 5_000L
        const val DEFAULT_MAX_RELOAD_ATTEMPTS = 2
    }
}
