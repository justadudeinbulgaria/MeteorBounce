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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.module.modules.render.ModulePerformance
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionModIntegrations
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudTelemetry
import net.ccbluex.liquidbounce.render.drawRoundedRect
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.notification

data class RenderSettingsSnapshot(
    val fpsLimit: Int,
    val vsync: Boolean,
    val maxMobDistance: Float,
)

/**
 * Pure, idempotent render-settings snapshot/restore state machine.
 *
 * Guarantees the user's pre-automation `(fpsLimit, vsync, maxMobDistance)` baseline is captured
 * once on entry and never overwritten on nested re-entries, and restored identically across any
 * combination of pause, disconnect, world change, or module disable exits.
 */
class RenderThrottleStateController(
    private val readState: () -> RenderSettingsSnapshot,
    private val writeState: (RenderSettingsSnapshot) -> Unit,
) {
    private var savedBaseline: RenderSettingsSnapshot? = null
    private var lastAppliedBoost: RenderSettingsSnapshot? = null

    var isThrottlingActive: Boolean = false
        private set

    @Synchronized
    fun sync(shouldThrottle: Boolean, boostFpsCap: Int, boostMobDist: Float) {
        if (!shouldThrottle) {
            restoreIfNeeded()
            return
        }
        val baseline = savedBaseline ?: readState().also {
            savedBaseline = it
            isThrottlingActive = true
        }
        val desired = RenderSettingsSnapshot(
            fpsLimit = boostFpsCap,
            vsync = false,
            maxMobDistance = minOf(baseline.maxMobDistance, boostMobDist),
        )
        if (desired != lastAppliedBoost) {
            writeState(desired)
            lastAppliedBoost = desired
        }
    }

    @Synchronized
    fun onAutomationPaused() = restoreIfNeeded()

    @Synchronized
    fun onWorldDisconnect() = restoreIfNeeded()

    @Synchronized
    fun onDisable() = restoreIfNeeded()

    @Synchronized
    private fun restoreIfNeeded() {
        val baseline = savedBaseline ?: return
        isThrottlingActive = false
        savedBaseline = null
        lastAppliedBoost = null
        writeState(baseline)
    }
}

/**
 * Dual-mode Compute-Priority Render Throttler & Top-Center Boost Status Indicator.
 *
 * - Default (`ThrottleRenderForSpeed = true`): paces complete swapchain frames cleanly via
 *   `BoostFpsCap` (`30 FPS`, `enableVsync = false`) and tighter entity culling (`24m`) while
 *   automation actively runs — NEVER cancelling `renderLevel` mid-frame on double-buffered
 *   swapchains — freeing CPU/GPU/Unified Memory bandwidth for physics rollouts and displaying an
 *   unmistakable top-center status pill.
 * - Disabled (`ThrottleRenderForSpeed = false`): explicitly warns the user (toast + HUD/ClickGUI
 *   badge) that automation speed will degrade under render load, while [TungstenComputeGovernor]
 *   dynamically routes rollouts to C++20 SIMD when GPU p95 frame time is busy so neither FPS nor
 *   trajectory tracking stalls.
 */
@Suppress("MagicNumber")
internal object AutomationRenderThrottle : EventListener {

    const val UNTHROTTLED_WARNING_MESSAGE =
        "Visual throttling disabled: full FPS kept, but physics rollout & pathfinding speed will be reduced under render load."

    private const val BOOST_MOB_DISTANCE = 24f

    @Volatile
    var lastWarningToast: String? = null
        private set

    @Volatile
    var lastWarningTimestampMs: Long = 0L
        private set

    @Volatile
    private var dynamicFpsHintShown = false

    @Volatile
    var currentBudget: ComputeBudget = ComputeBudget(
        mppiSamples = 1024,
        horizonTicks = 20,
        plannerSliceMs = 8.0f,
        allowGpuDispatch = true,
        throttleBannerActive = false,
        unthrottledDegradedWarning = false,
    )
        private set

    private val liveController = RenderThrottleStateController(
        readState = {
            RenderSettingsSnapshot(
                fpsLimit = runCatching { mc.options.framerateLimit().get() }.getOrDefault(260),
                vsync = runCatching { mc.options.enableVsync().get() }.getOrDefault(false),
                maxMobDistance = ModulePerformance.effectiveMaxMobDistance,
            )
        },
        writeState = { snap ->
            val apply = {
                runCatching {
                    mc.options.enableVsync().set(snap.vsync)
                    mc.options.framerateLimit().set(snap.fpsLimit)
                    ModulePerformance.automationMobDistanceOverride =
                        snap.maxMobDistance.takeIf { liveControllerStateActive() }
                }
            }
            if (mc.isSameThread) {
                apply()
            } else {
                mc.execute { apply() }
            }
        },
    )

    val isThrottlingActive: Boolean
        get() = liveController.isThrottlingActive

    private fun liveControllerStateActive(): Boolean = liveController.isThrottlingActive

    init {
        TungstenEngine.computeBudgetProvider = {
            val b = refreshBudget()
            RuntimeComputeSlice(
                mppiSamples = b.mppiSamples,
                horizonTicks = b.horizonTicks,
                plannerSliceMs = b.plannerSliceMs,
                allowGpuDispatch = b.allowGpuDispatch,
            )
        }
    }

    fun register() {
        // Touches EventListener singleton so handlers and computeBudgetProvider register
    }

    /**
     * Swapchain safety invariant: never cancel `GameRenderer.renderLevel` mid-frame on Mojmap 26.1's
     * double-buffered swapchain (which would alternate cleared buffers and cause a strobe). Frame
     * pacing is handled cleanly via `FramerateLimitTracker` (`BoostFpsCap`) + entity culling.
     */
    @JvmStatic
    @Suppress("UnusedParameter", "FunctionOnlyReturningConstant")
    fun shouldSkipWorldRenderFrame(hasOpenScreen: Boolean): Boolean = false

    private fun isAutomationActivelyExecuting(): Boolean {
        if (!runCatching { ModuleBaritone.running }.getOrDefault(false)) return false
        if (ElytraPilot.active) return true
        if (BoatPilot.active && !BaritonePauseArbiter.isPaused) return true
        return TungstenEngine.isActive &&
            !BaritonePauseArbiter.isPaused &&
            TungstenExecutor.lastDecision.triggersRenderThrottle
    }

    fun onThrottleToggleChanged(
        previous: Boolean,
        current: Boolean,
        warn: (String) -> Unit,
    ) {
        if (previous && !current) {
            lastWarningToast = UNTHROTTLED_WARNING_MESSAGE
            lastWarningTimestampMs = System.currentTimeMillis()
            warn(UNTHROTTLED_WARNING_MESSAGE)
        }
    }

    internal fun notifyLiveToggleChanged(previous: Boolean, current: Boolean) {
        onThrottleToggleChanged(previous, current) { msg ->
            runCatching {
                notification("Automation Speed Warning", msg, NotificationEvent.Severity.ERROR)
                if (mc.player != null) {
                    chat("§e⚠ [Tungsten] §7$msg")
                }
            }
        }
        syncLiveState()
    }

    fun refreshBudget(): ComputeBudget {
        val boostCfg = runCatching { ModuleBaritone.ComputeBoostSettings }.getOrNull()
        val throttleEnabled = boostCfg?.throttleRenderForSpeed ?: true
        val minFps = boostCfg?.unthrottledMinFpsTarget ?: 90
        val autoActive = isAutomationActivelyExecuting()
        val perf = runCatching { HudTelemetry.performance() }.getOrNull()
        val p95 = TungstenComputeGovernor.computeP95FrameMs(
            perf?.frametimeSamples ?: FloatArray(0),
            HudTelemetry.lastFrameMs,
        )
        val metalAvail = TungstenEngine.nativeTelemetry().metalAvailable
        return TungstenComputeGovernor.decideBudget(
            automationActive = autoActive,
            throttleEnabled = throttleEnabled,
            p95FrameMs = p95,
            minFpsTarget = minFps,
            metalAvailable = metalAvail,
        ).also { currentBudget = it }
    }

    internal fun maybeEmitDynamicFpsHint(
        shouldThrottle: Boolean,
        dynamicFpsLoaded: () -> Boolean = CompanionModIntegrations::isDynamicFpsLoaded,
        notify: (String) -> Unit,
    ): Boolean {
        if (!shouldThrottle || dynamicFpsHintShown || !dynamicFpsLoaded()) {
            return false
        }
        synchronized(this) {
            if (dynamicFpsHintShown) return false
            dynamicFpsHintShown = true
        }
        notify(CompanionModIntegrations.DYNAMIC_FPS_AUTOMATION_HINT)
        return true
    }

    fun syncLiveState() {
        val inWorld = mc.player != null && mc.level != null && !mc.isPaused
        val boostCfg = runCatching { ModuleBaritone.ComputeBoostSettings }.getOrNull()
        val throttleEnabled = boostCfg?.throttleRenderForSpeed ?: true
        val fpsCap = boostCfg?.boostFpsCap ?: 30
        val shouldThrottle = inWorld && throttleEnabled && isAutomationActivelyExecuting()
        if (shouldThrottle) {
            liveController.sync(shouldThrottle = true, boostFpsCap = fpsCap, boostMobDist = BOOST_MOB_DISTANCE)
            if (!dynamicFpsHintShown) {
                maybeEmitDynamicFpsHint(shouldThrottle = true) { msg ->
                    runCatching {
                        notification("Dynamic FPS Active", msg, NotificationEvent.Severity.INFO)
                    }
                }
            }
        } else {
            ModulePerformance.automationMobDistanceOverride = null
            liveController.onAutomationPaused()
        }
        refreshBudget()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        syncLiveState()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        ModulePerformance.automationMobDistanceOverride = null
        liveController.onWorldDisconnect()
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        ModulePerformance.automationMobDistanceOverride = null
        liveController.onWorldDisconnect()
    }

    @Suppress("unused")
    private val overlayHandler = handler<OverlayRenderEvent> { event ->
        if (SelfDestruct.isDestructed || !ModuleBaritone.enabled) return@handler
        if (!isAutomationActivelyExecuting()) return@handler

        val budget = currentBudget
        val boostCfg = ModuleBaritone.ComputeBoostSettings
        val font = mc.font
        val screenW = mc.window.guiScaledWidth
        val ctx = event.context

        if (budget.throttleBannerActive && liveController.isThrottlingActive) {
            val label = "⚡ VISUAL PERFORMANCE LOWERED (${boostCfg.boostFpsCap} FPS) — BOOSTING AUTOMATION SPEED"
            val textW = font.width(label)
            val padX = 8f
            val padY = 4f
            val boxW = textW + padX * 2f
            val boxH = font.lineHeight + padY * 2f
            val x = (screenW - boxW) * 0.5f
            val y = 6f
            ctx.drawRoundedRect(
                x,
                y,
                x + boxW,
                y + boxH,
                radius = 4f,
                fillColor = Color4b(14, 24, 22, 224),
                outlineColor = Color4b(16, 185, 129, 235),
                outlineWidth = 1f,
            )
            ctx.text(font, label, (x + padX).toInt(), (y + padY).toInt(), 0xFF6EE7B7.toInt())
        } else if (budget.unthrottledDegradedWarning) {
            val backendTag = if (budget.allowGpuDispatch) "METAL" else "CPU-SIMD"
            val label = "⚠ RENDER UNTHROTTLED — REDUCED AUTOMATION SPEED (${budget.mppiSamples} ROLLOUTS · $backendTag)"
            val textW = font.width(label)
            val padX = 8f
            val padY = 4f
            val boxW = textW + padX * 2f
            val boxH = font.lineHeight + padY * 2f
            val x = (screenW - boxW) * 0.5f
            val y = 6f
            ctx.drawRoundedRect(
                x,
                y,
                x + boxW,
                y + boxH,
                radius = 4f,
                fillColor = Color4b(28, 20, 12, 224),
                outlineColor = Color4b(245, 158, 11, 235),
                outlineWidth = 1f,
            )
            ctx.text(font, label, (x + padX).toInt(), (y + padY).toInt(), 0xFFFCD34D.toInt())
        }
    }
}
