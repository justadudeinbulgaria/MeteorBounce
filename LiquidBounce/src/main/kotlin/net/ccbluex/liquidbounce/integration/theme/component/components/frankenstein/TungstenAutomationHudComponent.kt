/*
 * This file is part of MeteorBounce / Frankenstein.
 * Configurable HUD telemetry card for Unified Tungsten physics simulation, MPPI rollouts & Compute Boost.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.tungsten.AutomationRenderThrottle
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeComputeTelemetry
import net.ccbluex.liquidbounce.frankenstein.tungsten.SceneTelemetry
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenExecutor
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldRenderer
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.PredictionTelemetrySnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.TungstenPredictionService
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.TungstenPredictionSettings
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat
import net.ccbluex.liquidbounce.render.engine.type.Color4b

@Suppress("MagicNumber")
object TungstenAutomationHudComponent : CardHudComponent(
    HudDefaults.AUTOMATION,
    description = "Live Tungsten 1.21.11 physics simulation rate, Metal 4 / SIMD usage, render boost & MPPI accuracy.",
) {

    private const val SPARKLINE_CAPACITY = 48
    private const val SAMPLE_INTERVAL_MS = 100L

    private val boostAccent = Color4b(16, 185, 129, 210)
    private val warnAccent = Color4b(245, 158, 11, 215)

    private val showActiveEngine by boolean("ShowActiveEngine", true)
    private val showThrottleState by boolean("ShowThrottleState", true)
    private val showSimulationRate by boolean("ShowSimulationRate", true)
    private val showResourceUsage by boolean("ShowResourceUsage", true)
    private val showTrackingAccuracy by boolean("ShowTrackingAccuracy", true)
    private val showComputeSparkline by boolean("ShowComputeSparkline", true)
    private val showSceneMirror by boolean("ShowSceneMirror", true)
    private val showPrediction by boolean("ShowPrediction", true)
    private val showWorldRollouts by boolean("ShowWorldRollouts", true).onChanged { enabled ->
        TungstenWorldRenderer.hudShowWorldRollouts = enabled
    }
    private val alwaysShowWhenIdle by boolean("AlwaysShowWhenIdle", false)

    private val computeSamplesMs = FloatArray(SPARKLINE_CAPACITY)
    private var sampleHead = 0
    private var sampleCount = 0
    private var lastSampleAtMs = 0L

    override val isRelevant: Boolean
        get() = ModuleBaritone.enabled

    init {
        TungstenWorldRenderer.hudShowWorldRollouts = showWorldRollouts
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val active = TungstenEngine.isActive || TungstenExecutor.lastDecision.shouldOverrideInputs
        if (!active && !alwaysShowWhenIdle) return false

        val tel = TungstenEngine.nativeTelemetry()
        val dispatchMs = tel.lastDispatchMicros / 1000f
        recordSampleIfDue(dispatchMs, active)

        renderHeaderAndOutline(tel)
        renderStatusRows(active)
        renderComputeRows(tel, dispatchMs)
        if (showSceneMirror) renderSceneRows(TungstenWorldSync.lastSceneTelemetry)
        if (showPrediction) renderPredictionRows(TungstenPredictionService.telemetry())
        renderSparklineIfEnabled()
        return true
    }

    private fun HudCard.renderHeaderAndOutline(tel: NativeComputeTelemetry) {
        val throttleConfigured = ModuleBaritone.ComputeBoostSettings.throttleRenderForSpeed
        val throttlingNow = AutomationRenderThrottle.isThrottlingActive
        outline = when {
            !throttleConfigured -> warnAccent
            throttlingNow -> boostAccent
            else -> null
        }
        val backendBadge = when {
            !TungstenNative.isAvailable -> "JVM"
            tel.metalAvailable && AutomationRenderThrottle.currentBudget.allowGpuDispatch -> "MTL4"
            else -> "SIMD"
        }
        title("Automation Sim", backendBadge, if (backendBadge == "MTL4") HudCard.GOOD else HudCard.INFO)
    }

    private fun HudCard.renderStatusRows(active: Boolean) {
        if (showActiveEngine) {
            row("Engine", TungstenEngine.activeModeLabel(), if (active) HudCard.GOOD else HudCard.MUTED)
        }
        if (showThrottleState) {
            val throttleConfigured = ModuleBaritone.ComputeBoostSettings.throttleRenderForSpeed
            val throttlingNow = AutomationRenderThrottle.isThrottlingActive
            val (label, color) = when {
                !throttleConfigured -> "OFF (SPEED WARN)" to HudCard.WARN
                throttlingNow -> "BOOST (${ModuleBaritone.ComputeBoostSettings.boostFpsCap} FPS)" to HudCard.GOOD
                else -> "READY" to HudCard.INFO
            }
            row("Render", label, color)
        }
    }

    private fun HudCard.renderComputeRows(tel: NativeComputeTelemetry, dispatchMs: Float) {
        if (showSimulationRate) {
            val ticksPerSec = formatCompactCount(TungstenEngine.simulatedTicksPerSecond)
            val rollouts = TungstenEngine.rolloutsPerSecond
            val color = if (TungstenEngine.simulatedTicksPerSecond > 0L) HudCard.GOOD else HudCard.MUTED
            row("Sim/s", "$ticksPerSec t · $rollouts r", color)
        }
        if (showResourceUsage) {
            val gpuShare = if (tel.totalSimTicks > 0L) {
                (tel.metalSimTicks.toFloat() / tel.totalSimTicks.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            val color = HudCard.loadColor(dispatchMs.toDouble(), warnAbove = 2.0, badAbove = 5.0)
            row("Compute", "${HudFormat.oneDecimal(dispatchMs.toDouble())} ms · ${(gpuShare * 100f).toInt()}% GPU", color)
            bar(gpuShare, if (gpuShare >= 0.5f) HudCard.GOOD else HudCard.INFO)
        }
        if (showTrackingAccuracy) {
            val driftCm = TungstenEngine.lastMppiDecision?.predictedDriftCm ?: 0f
            val nodes = TungstenEngine.currentPlan?.nodesExpanded ?: 0
            val driftColor = HudCard.loadColor(driftCm.toDouble(), warnAbove = 20.0, badAbove = 45.0)
            row("Drift", "${HudFormat.oneDecimal(driftCm.toDouble())} cm · ${formatCompactCount(nodes.toLong())}n", driftColor)
        }
    }

    /** Always-on native world mirror: colliders, fluid currents, projectile / explosive threats, upload cost. */
    private fun HudCard.renderSceneRows(scene: SceneTelemetry) {
        val solids = formatCompactCount(scene.solidColliders.toLong())
        val fluids = formatCompactCount(scene.fluidFlowCells.toLong())
        row("Scene", "$solids sol · $fluids fl", if (scene.alwaysOnSync) HudCard.INFO else HudCard.MUTED)
        val threatColor = when {
            scene.approachingProjectiles > 0 -> HudCard.BAD
            scene.activeExplosives > 0 -> HudCard.WARN
            else -> HudCard.MUTED
        }
        row(
            "Threats",
            "${scene.approachingProjectiles}/${scene.activeProjectiles} · ${scene.activeExplosives} TNT",
            threatColor,
        )
        row("Mirror", "${scene.loadedChunks} ch · ${scene.trackedPlayers} pl")
        val uploadColor = HudCard.loadColor(scene.uploadMicros.toDouble(), warnAbove = 500.0, badAbove = 2000.0)
        row("Upload", "${scene.uploadMicros} µs", uploadColor)
    }

    /** Prediction service, last finished tick: service µs, simulated ticks, native calls, memo hit %, fallbacks. */
    private fun HudCard.renderPredictionRows(p: PredictionTelemetrySnapshot) {
        val budget = TungstenPredictionSettings.tickBudgetMicros.toDouble()
        val costColor = HudCard.loadColor(p.serviceMicros.toDouble(), warnAbove = budget * 0.8, badAbove = budget)
        row("Predict", "${p.serviceMicros} µs · ${p.simTicks} t · ${p.nativeCalls} nc", costColor)
        val fallbacks = p.fallbacks.values.sum()
        val level = if (p.governorLevel > 0) " · G${p.governorLevel}" else ""
        row("Pred hit", "${(p.hitRate * 100.0).toInt()}% · ${formatCompactCount(fallbacks.toLong())} fb$level",
            if (p.governorLevel > 0) HudCard.WARN else HudCard.INFO)
    }

    private fun HudCard.renderSparklineIfEnabled() {
        if (!showComputeSparkline || sampleCount <= 0) return
        var peak = 2.5f
        for (i in 0 until sampleCount) {
            val v = sampleAt(i)
            if (v > peak) peak = v
        }
        sparkline(
            count = sampleCount,
            sample = ::sampleAt,
            min = 0f,
            max = peak,
            colorOf = { HudCard.loadColor(it.toDouble(), warnAbove = 2.0, badAbove = 5.0) },
            height = 12f,
        )
    }

    private fun recordSampleIfDue(dispatchMs: Float, active: Boolean) {
        val now = System.currentTimeMillis()
        if (now - lastSampleAtMs < SAMPLE_INTERVAL_MS) return
        lastSampleAtMs = now
        val value = if (active) dispatchMs.coerceAtLeast(0f) else 0f
        computeSamplesMs[sampleHead] = value
        sampleHead = (sampleHead + 1) % SPARKLINE_CAPACITY
        if (sampleCount < SPARKLINE_CAPACITY) sampleCount++
    }

    private fun sampleAt(index: Int): Float {
        val start = if (sampleCount < SPARKLINE_CAPACITY) 0 else sampleHead
        return computeSamplesMs[(start + index) % SPARKLINE_CAPACITY]
    }

    private fun formatCompactCount(value: Long): String = when {
        value >= 1_000_000L -> "${HudFormat.oneDecimal(value / 1_000_000.0)}M"
        value >= 1_000L -> "${HudFormat.oneDecimal(value / 1_000.0)}k"
        else -> value.toString()
    }
}
