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
package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game

import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.tungsten.AutomationRenderThrottle
import net.ccbluex.liquidbounce.frankenstein.tungsten.SceneTelemetry
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenExecutor
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.LegacyQueryLog
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.PredictionEpoch
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.PredictionInputTracker
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.PredictionTelemetrySnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.Subject
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.PredictionTraceRecorder
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.TraceScriptStep
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.TraceStatus
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.TungstenPredictionService
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudTelemetry
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

internal data class TungstenThrottleRequest(
    val enabled: Boolean? = null,
    val boostFpsCap: Int? = null,
    val baselineFpsLimit: Int? = null,
    val idleProjectileDodge: Boolean? = null,
    val parkour: Boolean? = null,
)

@Suppress("LongParameterList")
internal data class TungstenStatusView(
    val available: Boolean,
    val enabled: Boolean,
    val parkourEnabled: Boolean,
    val idleProjectileDodge: Boolean,
    val active: Boolean,
    val activeMode: String,
    val archetypeCount: Int,
    val activeSlabs: Int,
    val throttleEnabled: Boolean,
    val throttleBannerActive: Boolean,
    val unthrottledWarningActive: Boolean,
    val currentFpsCap: Int,
    val currentFps: Double,
    val boostFpsCap: Int,
    val mppiSamples: Int,
    val horizonTicks: Int,
    val plannerSliceMs: Float,
    val allowGpuDispatch: Boolean,
    val metalAvailable: Boolean,
    val totalSimTicks: Long,
    val metalSimTicks: Long,
    val simdSimTicks: Long,
    val metalDispatches: Long,
    val simdDispatches: Long,
    val lastComputeMicros: Int,
    val simulatedTicksPerSecond: Long,
    val rolloutsPerSecond: Int,
    val predictedDriftCm: Float,
    val exportedFanCount: Int,
    val lockYaw: Boolean,
    val shouldOverrideInputs: Boolean,
    val lastWarningToast: String?,
    val lastWarningTimestampMs: Long,
    val macroNodesExpanded: Int,
    val macroWaypoints: Int,
    /** Always-on native world/scene mirror telemetry (last upload by `TungstenWorldSync`). */
    val scene: SceneTelemetry,
    /** Prediction service ledger, cache, fallbacks, governor and Compare errors (`prediction.compare.local.t10.p95`). */
    val prediction: PredictionTelemetrySnapshot,
)

internal fun buildTungstenStatusView(): TungstenStatusView {
    val tel = TungstenEngine.nativeTelemetry()
    val budget = AutomationRenderThrottle.refreshBudget()
    val throttleCfg = ModuleBaritone.ComputeBoostSettings.throttleRenderForSpeed
    val decision = TungstenExecutor.lastDecision
    val fpsCap = runCatching { mc.options.framerateLimit().get() }.getOrDefault(260)
    val fpsNow = runCatching { HudTelemetry.performance().currentFps }.getOrDefault(0.0)
    return TungstenStatusView(
        available = TungstenNative.isAvailable,
        enabled = ModuleBaritone.TungstenSettings.enabled,
        parkourEnabled = TungstenEngine.effectiveAllowParkour(),
        idleProjectileDodge = ModuleBaritone.TungstenSettings.idleProjectileDodge,
        active = TungstenEngine.isActive,
        activeMode = TungstenEngine.activeModeLabel(),
        archetypeCount = TungstenWorldSync.archetypes.archetypeCount,
        activeSlabs = tel.activeSlabs,
        throttleEnabled = throttleCfg,
        throttleBannerActive = AutomationRenderThrottle.isThrottlingActive,
        unthrottledWarningActive = !throttleCfg || budget.unthrottledDegradedWarning,
        currentFpsCap = fpsCap,
        currentFps = fpsNow,
        boostFpsCap = ModuleBaritone.ComputeBoostSettings.boostFpsCap,
        mppiSamples = budget.mppiSamples,
        horizonTicks = budget.horizonTicks,
        plannerSliceMs = budget.plannerSliceMs,
        allowGpuDispatch = budget.allowGpuDispatch,
        metalAvailable = tel.metalAvailable,
        totalSimTicks = tel.totalSimTicks,
        metalSimTicks = tel.metalSimTicks,
        simdSimTicks = tel.simdSimTicks,
        metalDispatches = tel.metalDispatches,
        simdDispatches = tel.simdDispatches,
        lastComputeMicros = tel.lastDispatchMicros,
        simulatedTicksPerSecond = TungstenEngine.simulatedTicksPerSecond,
        rolloutsPerSecond = TungstenEngine.rolloutsPerSecond,
        predictedDriftCm = TungstenEngine.lastMppiDecision?.predictedDriftCm ?: 0f,
        exportedFanCount = TungstenEngine.lastMppiDecision?.exportedFanCount ?: 0,
        lockYaw = decision.lockYaw,
        shouldOverrideInputs = decision.shouldOverrideInputs,
        lastWarningToast = AutomationRenderThrottle.lastWarningToast,
        lastWarningTimestampMs = AutomationRenderThrottle.lastWarningTimestampMs,
        macroNodesExpanded = TungstenEngine.currentPlan?.nodesExpanded ?: 0,
        macroWaypoints = TungstenEngine.currentPlan?.waypoints?.size ?: 0,
        scene = TungstenWorldSync.lastSceneTelemetry,
        prediction = TungstenPredictionService.telemetry(),
    )
}

internal fun applyTungstenThrottleRequest(req: TungstenThrottleRequest): TungstenStatusView {
    req.baselineFpsLimit?.let { limit ->
        if (!AutomationRenderThrottle.isThrottlingActive) {
            runCatching {
                mc.options.enableVsync().set(false)
                mc.options.framerateLimit().set(limit.coerceIn(10, 260))
            }
        }
    }
    req.boostFpsCap?.let { cap ->
        ModuleBaritone.ComputeBoostSettings.boostFpsCap = cap.coerceIn(10, 60)
    }
    req.idleProjectileDodge?.let { dodge ->
        ModuleBaritone.TungstenSettings.idleProjectileDodge = dodge
    }
    req.parkour?.let { pk ->
        ModuleBaritone.TungstenSettings.tungstenParkour = pk
    }
    req.enabled?.let { en ->
        ModuleBaritone.ComputeBoostSettings.throttleRenderForSpeed = en
    }
    AutomationRenderThrottle.syncLiveState()
    return buildTungstenStatusView()
}

/** `POST /tungsten/prediction/trace` (spec §9.2): `action` is start, stop, script or status. */
internal data class PredictionTraceRequest(
    val action: String? = null,
    val name: String? = null,
    val script: List<TraceScriptStep>? = null,
    /** start only: header label for the movement correction in use (default: the active rotation target's). */
    val correction: String? = null,
)

/** Game-thread part; a stopped trace is written by the caller off the game thread. */
internal fun handlePredictionTrace(req: PredictionTraceRequest): Pair<TraceStatus, (() -> TraceStatus)?> {
    val recorder = PredictionTraceRecorder
    return when (req.action?.lowercase()) {
        "start" -> recorder.start(req.name.orEmpty(), req.correction) to null
        "script" -> recorder.script(req.script.orEmpty()) to null
        "status" -> recorder.status() to null
        "stop" -> {
            val trace = recorder.stop() ?: return recorder.status(error = "not recording") to null
            recorder.status() to {
                val path = runCatching { recorder.write(trace) }
                TraceStatus(
                    false, trace.name, trace.ticks, trace.truncated, recorder.status().scriptTicksLeft,
                    path.getOrNull()?.toString(), path.exceptionOrNull()?.let { "write failed: ${it.message}" },
                )
            }
        }
        else -> recorder.status(error = "action must be start, stop, script or status") to null
    }
}

/** One published snapshot entry: `local` or the entity id, the phase, the answering source and its length. */
internal data class SnapshotEntryView(
    val subject: String,
    val phase: String,
    val source: String,
    val ticks: Int,
    val fallbackReason: String?,
)

/**
 * `GET /tungsten/prediction/debug` (live suite): the last legacy-adapter answer per route, the observed input the
 * local PRE_TICK rollouts use, this epoch's captured FINAL_INPUT (null when none yet), and the entries of the newest
 * published snapshot (what off-thread callers read).
 */
internal data class PredictionDebugView(
    val epoch: Long,
    val preTickInput: NativeControlInput?,
    /** The movement yaw [preTickInput] is expressed along (movement correction may rotate the keys). */
    val preTickYaw: Float?,
    val finalInput: NativeControlInput?,
    val finalInputSource: String,
    val legacy: Map<String, LegacyQueryLog.Entry>,
    val snapshotEpoch: Long,
    val snapshot: List<SnapshotEntryView>,
)

internal fun buildPredictionDebugView(): PredictionDebugView {
    val snapshot = TungstenPredictionService.snapshot()
    val entries = snapshot.keys.mapNotNull { key ->
        val t = snapshot.entry(key)?.trajectory ?: return@mapNotNull null
        val subject = when (val s = key.subject) {
            Subject.Local -> "local"
            is Subject.Entity -> s.id.toString()
        }
        SnapshotEntryView(subject, key.phase.name, t.source.name, t.ticks, t.fallbackReason)
    }
    return PredictionDebugView(
        PredictionEpoch.epoch, PredictionInputTracker.preTickControl, PredictionInputTracker.preTickYaw,
        PredictionInputTracker.currentFinalControl,
        PredictionInputTracker.finalInputSource,
        LegacyQueryLog.GAME.view(), snapshot.epoch, entries,
    )
}

internal fun Route.tungstenRoutes() = route("/tungsten") {
    get("/status") {
        val status = withContext(Dispatchers.Minecraft) { buildTungstenStatusView() }
        call.respond(status)
    }
    post("/throttle") {
        val req = call.receive<TungstenThrottleRequest>()
        val status = withContext(Dispatchers.Minecraft) { applyTungstenThrottleRequest(req) }
        call.respond(status)
    }
    get("/prediction/debug") {
        call.respond(withContext(Dispatchers.Minecraft) { buildPredictionDebugView() })
    }
    post("/prediction/trace") {
        val req = call.receive<PredictionTraceRequest>()
        val (status, writer) = withContext(Dispatchers.Minecraft) { handlePredictionTrace(req) }
        call.respond(writer?.let { withContext(Dispatchers.IO) { it() } } ?: status)
    }
}
