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
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraTargetTracker
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleOverrides
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesService
import net.ccbluex.liquidbounce.frankenstein.boat.BoatBaritoneBridge
import net.ccbluex.liquidbounce.frankenstein.boat.BoatItems
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.boat.BoatSurface
import net.ccbluex.liquidbounce.frankenstein.boat.PathPoint
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseCounters
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseController
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.elytra.FlightState
import net.ccbluex.liquidbounce.frankenstein.elytra.V3
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleHoleSnap
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleProtocolAutoAdapter
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.protocol.ProtocolPhysicsCaps
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.LeasePriority
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.moduleBaseName
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalSupervisor
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.notification
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.world.InteractionHand
import net.minecraft.world.effect.MobEffectUtil
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.DoorBlock
import net.minecraft.world.level.block.FenceGateBlock
import net.minecraft.world.level.block.TrapDoorBlock
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class RuntimeComputeSlice(
    val mppiSamples: Int = 1024,
    val horizonTicks: Int = 20,
    val plannerSliceMs: Float = 8.0f,
    val allowGpuDispatch: Boolean = true,
)

/**
 * Unified 1.21.11 physics orchestrator driving ground/parkour/swim pathing, [BoatPilot] drift MPPI,
 * [ElytraPilot] 3D flight MPPI, and [TungstenBaritoneInterceptor] task execution over a single
 * zero-copy `WorldMirror` + `20 Hz` Hybrid CPU-SIMD / Apple Metal 4 rollout engine.
 */
@Suppress(
    "MagicNumber",
    "TooManyFunctions",
    "CyclomaticComplexMethod",
    "CognitiveComplexMethod",
    "LongMethod",
    "LargeClass",
    "ComplexCondition",
    "ReturnCount",
    "LongParameterList",
)
internal object TungstenEngine : EventListener {

    private const val REPLAN_INTERVAL_TICKS = 30
    private const val CORRIDOR_WAYPOINT_LIMIT = 24
    private const val WAYPOINT_ADVANCE_HORIZ = 0.62
    private const val GOAL_ARRIVAL_HORIZ = 0.42
    private const val HORIZ_STEP_ACTIVATE_HORIZ = 2.2
    private const val HORIZ_STEP_ACTIVATE_VERT = 1.6
    private const val VERTICAL_STEP_ACTIVATE_HORIZ = 0.65
    private const val VERTICAL_STEP_ACTIVATE_VERT = 0.6
    private const val DOOR_OPEN_REACH_SQ = 2.6 * 2.6
    internal const val STANDALONE_NO_ROUTE_MAX_TICKS = 160
    internal const val STANDALONE_STALL_MAX_TICKS = 200
    private const val COMPOSITE_TAIL_JITTER_SQ = 4 * 4
    internal const val AUTONOMY_LEASE_OWNER = "tungsten"
    internal const val SURVIVAL_LEASE_OWNER = "tungsten:survival"
    private const val LEASE_TTL_TICKS = 3
    private const val SURVIVAL_SHORE_SCAN_RADIUS = 6
    private const val SURVIVAL_SHORE_MIN_DY = -1
    private const val SURVIVAL_SHORE_MAX_DY = 2
    private const val LAVA_ESCAPE_PITCH_DEG = -12.0f
    private const val WATER_SURFACE_PITCH_DEG = -45.0f
    private val SURVIVAL_LEASE_RESOURCES = listOf(
        ConflictMonitor.Resource.MOVEMENT,
        ConflictMonitor.Resource.ROTATION,
    )
    private val BLOCK_STEP_LEASE_RESOURCES = listOf(
        ConflictMonitor.Resource.MOVEMENT,
        ConflictMonitor.Resource.ROTATION,
        ConflictMonitor.Resource.HOTBAR,
        ConflictMonitor.Resource.INTERACTION,
    )
    private val MPPI_FULL_LEASE_RESOURCES = listOf(
        ConflictMonitor.Resource.MOVEMENT,
        ConflictMonitor.Resource.ROTATION,
    )
    private val MPPI_MOVE_ONLY_LEASE_RESOURCES = listOf(
        ConflictMonitor.Resource.MOVEMENT,
    )

    private val safeguard = TungstenLoopSafeguard()

    @Volatile
    private var lastSurvivalModeLabel: String? = null

    @Volatile
    var currentPlan: MacroPlanData? = null
        private set

    @Volatile
    var currentWaypointIndex: Int = 0
        private set

    @Volatile
    var lastMppiDecision: MppiDecision? = null
        private set

    @Volatile
    var activeStep: BlockMovementStep? = null
        private set

    @Volatile
    var activeTarget: InterceptedBaritoneTarget? = null
        private set

    @Volatile
    var standaloneTarget: InterceptedBaritoneTarget? = null
        private set

    @Volatile
    var simulatedTicksPerSecond: Long = 0L
        private set

    @Volatile
    var rolloutsPerSecond: Int = 0
        private set

    private var ticks = 0
    private var lastReplanTick = -REPLAN_INTERVAL_TICKS
    private var lastRateSampleMs = 0L
    private var lastTotalSimTicks = 0L
    private var rolloutsInWindow = 0
    private var lastSyncedChunkKey = Long.MIN_VALUE
    private var lastRulesRevision = Long.MIN_VALUE
    private var explicitStopTick = -100
    private var vehicleHandoffTarget: InterceptedBaritoneTarget? = null
    private val initialBackoff = InitialPlanBackoff()
    private val planProgress = PlanProgress()
    private val placeCooldown = PlaceCooldownTracker()
    internal val breakRefusals = BreakRefusalTable()
    internal val openRefusals = OpenRefusalTable()
    private var standaloneNoRouteTicks = 0

    /** The plan [activeStep] was built from; a completed step only advances that plan */
    private var stepPlan: MacroPlanData? = null

    /** Plugged in by `AutomationRenderThrottle` / `TungstenComputeGovernor` (Task 8). */
    @Volatile
    var computeBudgetProvider: () -> RuntimeComputeSlice = { RuntimeComputeSlice() }

    /** What combat did to the ground movement on the last engine tick (read by Cruise). */
    @Volatile
    internal var lastCombatMode: CombatArbitrationMode = CombatArbitrationMode.NONE
        private set

    /** Lock-independent check used by cancel/lock hooks so active plans are always torn down. */
    internal val hasActiveTask: Boolean
        get() = standaloneTarget != null ||
            activeTarget != null ||
            currentPlan != null ||
            activeStep != null ||
            BoatPilot.active ||
            ElytraPilot.active

    /** True whenever an automation task (ground/parkour, BoatPilot, or ElytraPilot) is actively running. */
    val isActive: Boolean
        get() {
            if (OpSecHardenedLock.isLocked) return false
            if (!runCatching { ModuleBaritone.running }.getOrDefault(false)) return false
            return ownsGroundMovement ||
                activeTarget?.stationaryInteraction == true ||
                BoatPilot.active ||
                ElytraPilot.active
        }

    /** True while `TungstenEngine` owns ground/parkour/swim movement (excluding stationary build/farm clicks). */
    val ownsGroundMovement: Boolean
        get() {
            if (OpSecHardenedLock.isLocked) return false
            if (!TungstenNative.isAvailable) return false
            if (!runCatching { ModuleBaritone.TungstenSettings.enabled }.getOrDefault(false)) return false
            if (ModuleProtocolAutoAdapter.shouldYieldTungstenGround()) return false
            if (BoatBaritoneBridge.isPilotControllingInput() || ElytraPilot.active) return false
            val t = standaloneTarget ?: activeTarget ?: return false
            return !t.stationaryInteraction
        }

    internal fun shouldYieldGroundForProtocol(
        guardEnabled: Boolean,
        caps: ProtocolPhysicsCaps,
    ): Boolean = guardEnabled && caps.yieldGroundToBaritone

    val isStandaloneActive: Boolean
        get() = standaloneTarget != null && ownsGroundMovement

    val standaloneGoalText: String?
        get() = standaloneTarget?.let { "${it.x} ${it.y} ${it.z}" }

    val standaloneGoalPos: BlockPos?
        get() = standaloneTarget?.let { BlockPos(it.x, it.y, it.z) }

    /**
     * True when Tungsten has failed to build a route for a Baritone-owned task (`NO_ROUTE`) and has no
     * running block step, so [TungstenBaritoneInterceptor] must yield input/executor control back to
     * Baritone instead of paralyzing Baritone's own valid path.
     */
    internal val isYieldingNoRouteFallback: Boolean
        get() = shouldYieldForNoRouteFallback(
            hasStandaloneTarget = standaloneTarget != null,
            hasCurrentPlan = currentPlan != null,
            hasActiveStep = activeStep != null,
            initialFailures = initialBackoff.failures,
        )

    internal fun shouldYieldForNoRouteFallback(
        hasStandaloneTarget: Boolean,
        hasCurrentPlan: Boolean,
        hasActiveStep: Boolean,
        initialFailures: Int,
    ): Boolean = !hasStandaloneTarget && !hasCurrentPlan && !hasActiveStep && initialFailures > 0

    fun register() {
        // Touches EventListener singleton so handlers register on startup
    }

    fun effectiveAllowParkour(
        userTungstenParkour: Boolean = runCatching { ModuleBaritone.TungstenSettings.tungstenParkour }.getOrDefault(true),
    ): Boolean {
        if (!userTungstenParkour) return false
        val resolved = RuleOverrides.resolveDesired("allowParkour", "true")
        return !resolved.equals("false", ignoreCase = true)
    }

    fun effectiveAllowBreak(): Boolean {
        val base = BaritoneService.getSetting("allowBreak") ?: "true"
        return RuleOverrides.resolveDesired("allowBreak", base).toBooleanStrictOrNull() ?: true
    }

    fun effectiveAllowPlace(): Boolean {
        val base = BaritoneService.getSetting("allowPlace") ?: "true"
        return RuleOverrides.resolveDesired("allowPlace", base).toBooleanStrictOrNull() ?: true
    }

    internal fun isVanillaSprintEligible(foodLevel: Int, mayFly: Boolean, hasBlindness: Boolean): Boolean =
        (foodLevel > 6 || mayFly) && !hasBlindness

    fun effectiveAllowSprint(): Boolean {
        val base = BaritoneService.getSetting("allowSprint") ?: "true"
        val configured = RuleOverrides.resolveDesired("allowSprint", base).toBooleanStrictOrNull() ?: true
        if (!configured || TungstenExecutor.isAntiCheatSettling()) return false
        val player = mc.player ?: return true
        return isVanillaSprintEligible(
            foodLevel = player.foodData.foodLevel,
            mayFly = player.abilities.mayfly,
            hasBlindness = player.hasEffect(MobEffects.BLINDNESS),
        )
    }

    internal fun shouldExpireStandaloneTarget(
        hasStandaloneTarget: Boolean,
        hasCurrentPlan: Boolean,
        hasActiveStep: Boolean,
        noRouteTicks: Int,
        stalledTicks: Int,
    ): Boolean {
        if (!hasStandaloneTarget) return false
        if (!hasCurrentPlan && !hasActiveStep && noRouteTicks >= STANDALONE_NO_ROUTE_MAX_TICKS) return true
        return !hasActiveStep && stalledTicks >= STANDALONE_STALL_MAX_TICKS
    }

    internal fun shouldResetPlanForTargetChange(
        prev: InterceptedBaritoneTarget?,
        next: InterceptedBaritoneTarget?,
        hasCurrentPlan: Boolean,
    ): Boolean {
        if (next == null || prev == null) return true
        if (next.process != prev.process ||
            next.kind != prev.kind ||
            next.stationaryInteraction != prev.stationaryInteraction
        ) {
            return true
        }
        if (next.isCompositePathTail && prev.isCompositePathTail && hasCurrentPlan) {
            val dx = next.x - prev.x
            val dy = next.y - prev.y
            val dz = next.z - prev.z
            return dx * dx + dy * dy + dz * dz > COMPOSITE_TAIL_JITTER_SQ
        }
        return next.x != prev.x || next.y != prev.y || next.z != prev.z || next.radius != prev.radius
    }

    internal fun resolveMovementSpeedMultiplier(speedAmp: Int, slownessAmp: Int): Float {
        val speedMul = if (speedAmp >= 0) 1.0f + 0.2f * (speedAmp + 1) else 1.0f
        val slowMul = if (slownessAmp >= 0) (1.0f - 0.15f * (slownessAmp + 1)).coerceAtLeast(0.0f) else 1.0f
        return speedMul * slowMul
    }

    internal fun resolveEffectiveSpeedAmp(speedAmp: Int, slownessAmp: Int): Int {
        if (speedAmp < 0) return -1
        if (slownessAmp < 0) return speedAmp
        val net = resolveMovementSpeedMultiplier(speedAmp, slownessAmp).toDouble()
        return if (net <= 1.05) -1 else ((net - 1.0) / 0.2 - 1.0).roundToInt().coerceAtLeast(0)
    }

    /**
     * Native `PlayerPhysics.cpp` has no Slowness scalar in the 64-byte `PlayerSimState`; on dry ground
     * under uncompensated Slowness (`mul < 0.90`), clearing the snapshot's initial sprint flag keeps
     * predicted speed much closer to vanilla (`1.0x` vs `1.3x`) while preserving water swimming pose.
     */
    internal fun resolveEffectiveNativeSprint(
        isSprinting: Boolean,
        inWater: Boolean,
        speedAmp: Int,
        slownessAmp: Int,
    ): Boolean = isSprinting && (inWater || resolveMovementSpeedMultiplier(speedAmp, slownessAmp) >= 0.90f)

    internal fun resolveMppiPitchNoiseDeg(touchingWater: Boolean, swimming: Boolean): Float =
        if (touchingWater || swimming) 4.0f else 0.0f

    internal fun isClickRotationAligned(
        curYaw: Float,
        curPitch: Float,
        serverYaw: Float,
        serverPitch: Float,
        targetYaw: Float,
        targetPitch: Float,
        checkServerRotation: Boolean,
        maxErrDeg: Float = DEFAULT_AIM_TOLERANCE_DEG,
    ): Boolean {
        val curAligned = isAimAligned(
            currentYaw = curYaw,
            currentPitch = curPitch,
            targetYaw = targetYaw,
            targetPitch = targetPitch,
            maxErrDeg = maxErrDeg,
        )
        if (!curAligned) return false
        if (!checkServerRotation) return true
        return isAimAligned(
            currentYaw = serverYaw,
            currentPitch = serverPitch,
            targetYaw = targetYaw,
            targetPitch = targetPitch,
            maxErrDeg = maxErrDeg,
        )
    }

    internal fun canSatisfyGoalWithSupport(onGround: Boolean, inWater: Boolean, onClimbable: Boolean): Boolean =
        onGround || inWater || onClimbable

    internal fun isExpectedActiveStepEdit(step: BlockMovementStep?, pos: BlockPos): Boolean = when (step) {
        null -> false
        is BlockMovementStep.TraverseBreakPlace -> pos == step.placeTarget || pos in step.toBreak
        is BlockMovementStep.PillarUp ->
            pos == step.src || pos == step.src.above(1) || pos == step.src.above(2) || pos in step.toBreak
        is BlockMovementStep.DigDownward -> pos == step.dest
    }

    internal fun onWorldBlockChanged(
        pos: BlockPos,
        isNowAir: Boolean,
        isOpenOpenable: Boolean = false,
        canonicalOpenPos: BlockPos = pos,
    ) {
        if (isNowAir) {
            breakRefusals.clearPos(pos)
        }
        if (isOpenOpenable) {
            openRefusals.clearPos(canonicalOpenPos)
        }
        if (isExpectedActiveStepEdit(activeStep, pos)) return
        if (GroundPlanPolicy.isBlockEditNearRoute(currentPlan, currentWaypointIndex, pos)) {
            if (activeStep != null) {
                runCatching { mc.gameMode?.stopDestroyBlock() }
            }
            currentPlan = null
            activeStep = null
            stepPlan = null
            placeCooldown.reset()
            lastReplanTick = -REPLAN_INTERVAL_TICKS
            initialBackoff.reset()
        }
    }

    internal fun setPlanForTest(plan: MacroPlanData?, waypointIndex: Int = 0, step: BlockMovementStep? = null) {
        currentPlan = plan
        currentWaypointIndex = waypointIndex
        activeStep = step
        stepPlan = if (step != null) plan else null
    }

    fun startStandaloneGoal(kind: MacroGoalKind, x: Int, y: Int, z: Int, radius: Int = 0) {
        if (OpSecHardenedLock.isLocked) return
        standaloneTarget = InterceptedBaritoneTarget(
            process = BaritoneProcess.GOTO,
            kind = kind,
            x = x,
            y = y,
            z = z,
            radius = radius,
        )
        standaloneNoRouteTicks = 0
        currentPlan = null
        activeStep = null
        lastReplanTick = -REPLAN_INTERVAL_TICKS
        initialBackoff.reset()
        planProgress.reset(ticks)
    }

    fun stopStandalone() {
        standaloneTarget = null
        standaloneNoRouteTicks = 0
        vehicleHandoffTarget = null
        if (activeTarget == null) {
            clearActivePlan()
        }
    }

    internal fun cancel(reason: String = "cancelled") {
        val hadWork = hasActiveTask
        explicitStopTick = ticks
        standaloneTarget = null
        standaloneNoRouteTicks = 0
        vehicleHandoffTarget = null
        activeTarget = null
        lastSurvivalModeLabel = null
        clearActivePlan()
        TungstenSurvivalBridge.isSurvivalSteeringActive = false
        TungstenSurvivalBridge.clearDirective()
        releaseTungstenLeases()
        TungstenExecutor.publishIdleOrYield(
            TickExecutionDecision(
                shouldOverrideInputs = false,
                controller = ActiveController.NONE,
                lockYaw = false,
                triggersRenderThrottle = false,
            ),
        )
        runCatching { AutomationRenderThrottle.syncLiveState() }
        if (hadWork) {
            logger.info("[Tungsten] Cancelled active task ({})", reason)
        }
    }

    fun onBaritoneStopped() {
        explicitStopTick = ticks
        standaloneTarget = null
        standaloneNoRouteTicks = 0
        vehicleHandoffTarget = null
        activeTarget = null
        lastSurvivalModeLabel = null
        clearActivePlan()
        ConflictMonitor.leases.releaseOwner(AUTONOMY_LEASE_OWNER)
        TungstenExecutor.publishIdleOrYield(
            TickExecutionDecision(
                shouldOverrideInputs = false,
                controller = ActiveController.NONE,
                lockYaw = false,
                triggersRenderThrottle = false,
            ),
        )
        runCatching { AutomationRenderThrottle.syncLiveState() }
    }

    /**
     * Clears any stale standalone/vehicle handoff state and resets stop freshness when a brand-new
     * Baritone task starts so Tungsten immediately picks up the new goal without waiting out a stop window.
     */
    fun onNewBaritoneTask() {
        standaloneTarget = null
        standaloneNoRouteTicks = 0
        vehicleHandoffTarget = null
        activeTarget = null
        lastSurvivalModeLabel = null
        clearActivePlan()
        lastReplanTick = -REPLAN_INTERVAL_TICKS
        explicitStopTick = -100
    }

    /** Forces an immediate macro replan around newly added or nearby danger/avoid zones. */
    fun invalidatePlanForDanger() {
        currentPlan = null
        lastReplanTick = -REPLAN_INTERVAL_TICKS
        initialBackoff.reset()
    }

    fun onRubberbandReset() {
        val ctx = TungstenWorldSync.nativeCtx
        if (ctx != 0L) {
            TungstenNative.resetMppi(ctx)
        }
        activeStep = null
        currentPlan = null
        placeCooldown.reset()
        lastReplanTick = -REPLAN_INTERVAL_TICKS
        initialBackoff.reset()
    }

    /** The plan's next waypoints while Tungsten owns ground movement; empty during a boat or elytra leg */
    fun upcomingWaypoints(limit: Int): List<BlockPos> =
        DangerZoneSelection.controllerRoute(currentPlan, currentWaypointIndex, limit, ownsGroundMovement)

    fun nativeTelemetry(): NativeComputeTelemetry {
        val ctx = TungstenWorldSync.nativeCtx
        return if (ctx != 0L) TungstenNative.telemetry(ctx) else NativeComputeTelemetry()
    }

    fun safeguardSnapshot(): TungstenSafeguardSnapshot = safeguard.snapshot(currentClientTick())

    private fun currentClientTick(): Long =
        runCatching { mc.player?.tickCount?.toLong() }.getOrNull() ?: ticks.toLong()

    private fun releaseTungstenLeases() {
        runCatching {
            ConflictMonitor.leases.releaseOwner(AUTONOMY_LEASE_OWNER)
            ConflictMonitor.leases.releaseOwner(SURVIVAL_LEASE_OWNER)
        }
    }

    internal fun checkExecutorWatchdog(
        currentTick: Long = currentClientTick(),
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!safeguard.isStale(currentTick, hasActiveOverride = TungstenExecutor.hasActiveSyntheticOutputs)) {
            return false
        }
        emergencyFailSafeReset(
            reason = "stale input watchdog",
            currentTick = currentTick,
            nowMs = nowMs,
            fatal = false,
        )
        return true
    }

    internal fun emergencyFailSafeReset(
        reason: String,
        currentTick: Long = currentClientTick(),
        nowMs: Long = System.currentTimeMillis(),
        fatal: Boolean = false,
    ) {
        TungstenExecutor.publishIdleOrYield(
            TickExecutionDecision(
                shouldOverrideInputs = false,
                controller = ActiveController.NONE,
                lockYaw = false,
                triggersRenderThrottle = false,
            ),
        )
        runCatching { mc.gameMode?.stopDestroyBlock() }
        releaseTungstenLeases()
        activeStep = null
        stepPlan = null
        currentPlan = null
        lastMppiDecision = null
        lastSurvivalModeLabel = null
        TungstenSurvivalBridge.clearDirective()
        val newlyTripped = safeguard.onLoopFailure(
            reason = reason,
            currentTick = currentTick,
            nowMs = nowMs,
            fatal = fatal,
        )
        TungstenSurvivalBridge.isSafeguardTripped = safeguard.isTripped
        logger.warn("[Tungsten] Fail-safe reset ({}): tripped={}", reason, safeguard.isTripped)
        if (newlyTripped) {
            runCatching {
                notification(
                    "Tungsten Safeguard",
                    "Paused after loop failure ($reason); auto-recovering in 5s",
                    NotificationEvent.Severity.ERROR,
                )
            }
        }
    }

    internal fun finishTickIfHealthy(clientTick: Long, tripsBefore: Int) {
        if (safeguard.snapshot(clientTick).totalTrips == tripsBefore) {
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
        }
    }

    internal fun tryAcquireSurvivalSteeringLease(reason: String, nowTick: Long? = null): Boolean {
        val granted = ConflictMonitor.leases.acquireAll(
            resources = SURVIVAL_LEASE_RESOURCES,
            owner = SURVIVAL_LEASE_OWNER,
            priority = LeasePriority.EMERGENCY_SURVIVAL,
            reason = reason,
            ttlTicks = LEASE_TTL_TICKS,
            nowTick = nowTick,
        )
        if (!granted) {
            TungstenSurvivalBridge.isSurvivalSteeringActive = false
            lastSurvivalModeLabel = null
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
        }
        return granted
    }

    internal fun recordHealthyTickForTest(tick: Long) {
        safeguard.recordHealthyTick(tick)
        TungstenSurvivalBridge.isSafeguardTripped = safeguard.isTripped
    }

    internal fun isFiniteControlOutput(
        control: NativeControlInput,
        baseYaw: Float,
        basePitch: Float,
        overrideAim: Pair<Float, Float>? = null,
    ): Boolean {
        val aimOk = overrideAim == null || (overrideAim.first.isFinite() && overrideAim.second.isFinite())
        return baseYaw.isFinite() &&
            basePitch.isFinite() &&
            TungstenLoopSafeguard.isFiniteControl(control.yawDelta, control.pitchDelta) &&
            aimOk
    }

    internal fun shouldYieldToVehiclePilot(
        boatPilotControlling: Boolean,
        elytraPilotActive: Boolean,
        playerIsFallFlying: Boolean,
        hasSurvivalDirective: Boolean,
    ): Boolean = if (hasSurvivalDirective) {
        elytraPilotActive && playerIsFallFlying
    } else {
        boatPilotControlling || elytraPilotActive
    }

    fun activeModeLabel(): String = when {
        TungstenExecutor.lastDecision.controller == ActiveController.SURVIVAL_CONTROLLER ->
            lastSurvivalModeLabel ?: "SURVIVAL_MPPI"
        ElytraPilot.active -> "ELYTRA_MPPI"
        BoatBaritoneBridge.isPilotControllingInput() -> "BOAT_MPPI"
        activeTarget?.stationaryInteraction == true -> "BARITONE_INTERACT"
        activeStep != null -> "BLOCK_MOVEMENT"
        ownsGroundMovement -> initialBackoff.statusLabel.takeIf { currentPlan == null } ?: "PLAYER_MPPI"
        TungstenExecutor.lastDecision.shouldOverrideInputs -> "IDLE_DODGE"
        else -> "IDLE"
    }

    internal fun resetForTest() {
        standaloneTarget = null
        standaloneNoRouteTicks = 0
        vehicleHandoffTarget = null
        activeTarget = null
        explicitStopTick = -100
        lastRulesRevision = Long.MIN_VALUE
        lastSurvivalModeLabel = null
        breakRefusals.clear()
        openRefusals.clear()
        placeCooldown.reset()
        clearActivePlan()
        safeguard.reset()
        TungstenSurvivalBridge.reset()
        releaseTungstenLeases()
        TungstenExecutor.publishIdleOrYield(
            TickExecutionDecision(
                shouldOverrideInputs = false,
                controller = ActiveController.NONE,
                lockYaw = false,
                triggersRenderThrottle = false,
            ),
        )
    }

    internal fun resolveVehicleHandoffFallback(
        polled: InterceptedBaritoneTarget?,
        handoffTarget: InterceptedBaritoneTarget?,
        ticksSinceExplicitStop: Int,
        goalSatisfied: Boolean,
    ): InterceptedBaritoneTarget? {
        if (polled != null || handoffTarget == null) return polled
        if (ticksSinceExplicitStop <= 5 || goalSatisfied) return null
        return handoffTarget
    }

    /**
     * A stop reaches Baritone at once, but Baritone drops its goal on its own next tick and BaritoneService
     * reads the process after this handler: on the tick after a stop both still show the stopped task
     */
    internal fun baritoneTargetIsFresh(ticksSinceExplicitStop: Int): Boolean = ticksSinceExplicitStop > 1

    private fun clearActivePlan() {
        currentPlan = null
        currentWaypointIndex = 0
        activeStep = null
        stepPlan = null
        placeCooldown.reset()
        initialBackoff.reset()
        planProgress.reset(ticks)
        lastMppiDecision = null
        val ctx = TungstenWorldSync.nativeCtx
        if (ctx != 0L) {
            TungstenNative.resetMppi(ctx)
        }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        lastSyncedChunkKey = Long.MIN_VALUE
        lastRulesRevision = Long.MIN_VALUE
        breakRefusals.clear()
        openRefusals.clear()
        placeCooldown.reset()
        standaloneTarget = null
        standaloneNoRouteTicks = 0
        vehicleHandoffTarget = null
        activeTarget = null
        lastSurvivalModeLabel = null
        clearActivePlan()
        safeguard.reset()
        TungstenSurvivalBridge.reset()
        releaseTungstenLeases()
        TungstenExecutor.clearOutputs()
    }

    internal fun onClientPaused() {
        if (!TungstenExecutor.hasActiveSyntheticOutputs && activeStep == null) {
            return
        }
        runCatching { mc.gameMode?.stopDestroyBlock() }
        TungstenSurvivalBridge.isSurvivalSteeringActive = false
        releaseTungstenLeases()
        TungstenExecutor.publishIdleOrYield(
            TickExecutionDecision(
                shouldOverrideInputs = false,
                controller = ActiveController.NONE,
                lockYaw = false,
                triggersRenderThrottle = false,
            ),
        )
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(
        priority = (EventPriorityConvention.FIRST_PRIORITY + 10).toShort(),
    ) {
        if (mc.isPaused) {
            onClientPaused()
            return@handler
        }
        val clientTick = currentClientTick()
        try {
            runTickHandlerBody(clientTick)
        } catch (t: Throwable) {
            val fatal = t is LinkageError || t is VirtualMachineError
            val reason = "${t.javaClass.simpleName}: ${t.message ?: "unexpected error"}"
            emergencyFailSafeReset(reason = reason, currentTick = clientTick, fatal = fatal)
            if (t is VirtualMachineError) throw t
        }
    }

    private fun runTickHandlerBody(clientTick: Long) {
        ticks++
        val player = mc.player
        val level = mc.level
        if (player == null || level == null || player.isDeadOrDying) {
            activeTarget = null
            clearActivePlan()
            TungstenSurvivalBridge.isSurvivalSteeringActive = false
            releaseTungstenLeases()
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        if (OpSecHardenedLock.isLocked) {
            activeTarget = null
            standaloneTarget = null
            vehicleHandoffTarget = null
            clearActivePlan()
            TungstenSurvivalBridge.isSurvivalSteeringActive = false
            TungstenSurvivalBridge.clearDirective()
            releaseTungstenLeases()
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            return
        }

        if (!safeguard.canAttemptTick(clientTick)) {
            TungstenSurvivalBridge.isSafeguardTripped = true
            TungstenSurvivalBridge.isSurvivalSteeringActive = false
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            return
        }

        if (!TungstenLoopSafeguard.isFiniteKinematics(
                x = player.x,
                y = player.y,
                z = player.z,
                vx = player.deltaMovement.x,
                vy = player.deltaMovement.y,
                vz = player.deltaMovement.z,
                yaw = player.yRot,
                pitch = player.xRot,
            )
        ) {
            emergencyFailSafeReset(reason = "non-finite player kinematics", currentTick = clientTick)
            return
        }

        val survivalDirective = TungstenSurvivalBridge.activeDirective
        val isEating = isPlayerEatingFood(player) && !CruiseController.suppressesEatPause
        if (survivalDirective != null) {
            handleSurvivalDirectiveTick(
                level = level,
                player = player,
                directive = survivalDirective,
                isEating = isEating,
                clientTick = clientTick,
            )
            return
        }

        TungstenSurvivalBridge.isSurvivalSteeringActive = false
        lastSurvivalModeLabel = null
        ConflictMonitor.leases.releaseOwner(SURVIVAL_LEASE_OWNER)

        if (!ModuleBaritone.running || !ModuleBaritone.TungstenSettings.enabled || !TungstenNative.isAvailable) {
            activeTarget = null
            clearActivePlan()
            ConflictMonitor.leases.releaseOwner(AUTONOMY_LEASE_OWNER)
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        if (ModuleProtocolAutoAdapter.shouldYieldTungstenGround()) {
            activeTarget = null
            clearActivePlan()
            ConflictMonitor.leases.releaseOwner(AUTONOMY_LEASE_OWNER)
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        val ctx = TungstenWorldSync.ensureContextForLevel(level)
        if (ctx == 0L) {
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        val chunkX = player.blockX shr 4
        val chunkZ = player.blockZ shr 4
        val chunkKey = (chunkX.toLong() shl 32) or (chunkZ.toLong() and 0xFFFFFFFFL)
        if (chunkKey != lastSyncedChunkKey) {
            lastSyncedChunkKey = chunkKey
            TungstenWorldSync.syncImmediateNeighborhood(level, chunkX, chunkZ, radiusChunks = 2)
        }

        val rulesRev = RulesService.revision
        val rulesChanged = lastRulesRevision != Long.MIN_VALUE && rulesRev != lastRulesRevision
        if (rulesChanged) {
            invalidatePlanForDanger()
        }
        lastRulesRevision = rulesRev
        if (rulesChanged || ticks % 20 == 1) {
            val disallowed = BaritoneService.getSetting("blocksToDisallowBreaking")
            if (TungstenWorldSync.archetypes.syncDisallowedBreakBlocks(disallowed)) {
                TungstenWorldSync.archetypes.uploadIfDirty(ctx)
                TungstenWorldSync.syncImmediateNeighborhood(level, chunkX, chunkZ, radiusChunks = 2)
                invalidatePlanForDanger()
            }
            val profileChanged = TungstenWorldSync.archetypes.syncMiningProfile(buildMiningToolProfile(level, player))
            if (profileChanged) {
                TungstenWorldSync.handleArchetypeRebuildIfNeeded(level, ctx)
                invalidatePlanForDanger()
            }
            val expiredRefusals = breakRefusals.drainExpired()
            if (expiredRefusals.isNotEmpty()) {
                TungstenWorldSync.restoreBlocksFromLevel(level, ctx, expiredRefusals)
            }
        }

        TungstenWorldSync.syncLiveDangerAndProjectiles(level)
        updateRateTelemetry(ctx)

        // Vehicle pilots push their own inputs while calling stepBoatMppi / stepElytraMppi on this shared ctx
        if (shouldYieldToVehiclePilot(
                boatPilotControlling = BoatBaritoneBridge.isPilotControllingInput(),
                elytraPilotActive = ElytraPilot.active,
                playerIsFallFlying = player.isFallFlying,
                hasSurvivalDirective = false,
            )
        ) {
            TungstenBaritoneInterceptor.peekUnderlyingGotoTarget()?.let {
                vehicleHandoffTarget = it
            }
            activeTarget = null
            activeStep = null
            ConflictMonitor.leases.releaseOwner(AUTONOMY_LEASE_OWNER)
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(
                    shouldOverrideInputs = false,
                    controller = ActiveController.NONE,
                    lockYaw = false,
                    triggersRenderThrottle = true,
                ),
            )
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        var polled = standaloneTarget
            ?: TungstenBaritoneInterceptor.pollTarget().takeIf { baritoneTargetIsFresh(ticks - explicitStopTick) }
        if (polled != null) {
            vehicleHandoffTarget = null
        } else {
            val savedVehicleTarget = vehicleHandoffTarget
            vehicleHandoffTarget = null
            val promoted = resolveVehicleHandoffFallback(
                polled = null,
                handoffTarget = savedVehicleTarget,
                ticksSinceExplicitStop = ticks - explicitStopTick,
                goalSatisfied = savedVehicleTarget != null && isGoalSatisfied(savedVehicleTarget, player),
            )
            if (promoted != null) {
                standaloneTarget = promoted
                polled = promoted
            }
        }
        if (polled == null &&
            activeTarget?.process == BaritoneProcess.GOTO &&
            currentPlan?.waypoints?.isNotEmpty() == true &&
            ticks - explicitStopTick > 5 &&
            BaritoneService.didCalcFailRecently() &&
            !isGoalSatisfied(activeTarget!!, player)
        ) {
            // Preserve Tungsten's valid parkour/swim plan if vanilla Baritone's non-parkour A* gave up early
            standaloneTarget = activeTarget
            polled = activeTarget
        }

        if (polled != activeTarget) {
            val prev = activeTarget
            activeTarget = polled
            if (shouldResetPlanForTargetChange(prev, polled, currentPlan != null)) {
                currentPlan = null
                currentWaypointIndex = 0
                activeStep = null
                stepPlan = null
                initialBackoff.reset()
                planProgress.reset(ticks)
            }
        }

        if (polled != null && !polled.stationaryInteraction &&
            (polled.process == BaritoneProcess.GOTO || standaloneTarget != null) &&
            canSatisfyGoalWithSupport(player.onGround(), player.isInWater, player.onClimbable()) &&
            isGoalSatisfied(polled, player)
        ) {
            standaloneTarget = null
            standaloneNoRouteTicks = 0
            activeTarget = null
            clearActivePlan()
            ConflictMonitor.leases.releaseOwner(AUTONOMY_LEASE_OWNER)
            TungstenBaritoneInterceptor.completeGotoGoal()
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        val activeCombatModules = collectActiveCombatModules()
        val combatMode = classifyCombatArbitration(activeCombatModules, isEating)
        lastCombatMode = combatMode
        val incomingArrow = TungstenWorldSync.activeProjectileCount > 0
        if (incomingArrow && ModuleBaritone.TungstenSettings.idleProjectileDodge) {
            TungstenWorldSync.syncImmediateNeighborhood(level, chunkX, chunkZ, radiusChunks = 1)
        }
        val taskActive = polled != null
        val stationaryBuild = polled?.stationaryInteraction == true

        if (taskActive && !stationaryBuild && combatMode != CombatArbitrationMode.FULL_PAUSE && !BaritonePauseArbiter.isPaused) {
            if (activeStep != null) {
                planProgress.resetPositionAnchor(player.x, player.y, player.z, ticks)
            } else {
                planProgress.observePosition(player.x, player.y, player.z, ticks)
            }
            maintainMacroPlan(ctx, level, player, polled)
            advanceWaypointsAndStep(ctx, level, player)
        } else if (taskActive) {
            planProgress.pauseTick(ticks)
        }

        if (standaloneTarget != null && currentPlan == null && activeStep == null && initialBackoff.failures > 0) {
            standaloneNoRouteTicks++
        } else if (standaloneTarget == null || currentPlan != null || activeStep != null) {
            standaloneNoRouteTicks = 0
        }
        if (shouldExpireStandaloneTarget(
                hasStandaloneTarget = standaloneTarget != null,
                hasCurrentPlan = currentPlan != null,
                hasActiveStep = activeStep != null,
                noRouteTicks = standaloneNoRouteTicks,
                stalledTicks = planProgress.effectiveStalledTicks(ticks),
            )
        ) {
            standaloneTarget = null
            standaloneNoRouteTicks = 0
            activeTarget = null
            clearActivePlan()
            ConflictMonitor.leases.releaseOwner(AUTONOMY_LEASE_OWNER)
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        val decision = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = activeTarget != null,
            idleProjectileDodge = ModuleBaritone.TungstenSettings.idleProjectileDodge,
            incomingProjectileThreat = incomingArrow,
            hasBlockMovementStep = activeStep != null,
            baritoneStationaryInteraction = stationaryBuild,
            combatMode = combatMode,
            arbiterPaused = BaritonePauseArbiter.isPaused,
            yieldingNoRouteFallback = isYieldingNoRouteFallback,
            survivalDirectiveActive = false,
            pauseOwnedOnlyBySurvival = false,
            safeguardTripped = safeguard.isTripped,
            isEating = isEating,
        )

        if (!decision.shouldOverrideInputs) {
            ConflictMonitor.leases.releaseOwner(AUTONOMY_LEASE_OWNER)
            TungstenExecutor.publishIdleOrYield(decision)
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        val leaseResources = when {
            decision.controller == ActiveController.BLOCK_MOVEMENT_CONTROLLER -> BLOCK_STEP_LEASE_RESOURCES
            decision.lockYaw -> MPPI_MOVE_ONLY_LEASE_RESOURCES
            else -> MPPI_FULL_LEASE_RESOURCES
        }
        val leaseGranted = ConflictMonitor.leases.acquireAll(
            resources = leaseResources,
            owner = AUTONOMY_LEASE_OWNER,
            priority = LeasePriority.AUTONOMOUS_ACTION,
            reason = decision.controller.name,
            ttlTicks = LEASE_TTL_TICKS,
        )
        if (!leaseGranted) {
            if (activeStep != null) {
                runCatching { mc.gameMode?.stopDestroyBlock() }
            }
            TungstenExecutor.publishIdleOrYield(decision.copy(shouldOverrideInputs = false))
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }
        if (decision.lockYaw) {
            ConflictMonitor.leases.release(ConflictMonitor.Resource.ROTATION, AUTONOMY_LEASE_OWNER)
        }
        if (decision.controller != ActiveController.BLOCK_MOVEMENT_CONTROLLER) {
            ConflictMonitor.leases.release(ConflictMonitor.Resource.HOTBAR, AUTONOMY_LEASE_OWNER)
            ConflictMonitor.leases.release(ConflictMonitor.Resource.INTERACTION, AUTONOMY_LEASE_OWNER)
        }

        val tripsBefore = safeguard.snapshot(clientTick).totalTrips
        when (decision.controller) {
            ActiveController.BLOCK_MOVEMENT_CONTROLLER -> executeBlockMovementTick(level, player, decision, clientTick)
            ActiveController.MPPI_CONTROLLER -> {
                val doorAim = if (activeTarget != null && !stationaryBuild) {
                    tryAutoOpenDoorOrGate(level, player, decision.lockYaw)
                } else {
                    null
                }
                executeGroundMppiTick(
                    ctx = ctx,
                    level = level,
                    player = player,
                    target = activeTarget,
                    taskActive = activeTarget != null,
                    decision = decision,
                    clientTick = clientTick,
                    doorAimOverride = doorAim,
                )
            }
            ActiveController.SURVIVAL_CONTROLLER,
            ActiveController.NONE,
            ActiveController.YIELD_TO_BARITONE_INTERACTION,
            -> {
                TungstenExecutor.publishIdleOrYield(decision)
            }
        }
        finishTickIfHealthy(clientTick, tripsBefore)
    }

    private fun handleSurvivalDirectiveTick(
        level: ClientLevel,
        player: LocalPlayer,
        directive: SurvivalDirective,
        isEating: Boolean,
        clientTick: Long,
    ) {
        if (shouldYieldToVehiclePilot(
                boatPilotControlling = BoatBaritoneBridge.isPilotControllingInput(),
                elytraPilotActive = ElytraPilot.active,
                playerIsFallFlying = player.isFallFlying,
                hasSurvivalDirective = true,
            )
        ) {
            TungstenSurvivalBridge.isSurvivalSteeringActive = false
            lastSurvivalModeLabel = null
            ConflictMonitor.leases.releaseOwner(SURVIVAL_LEASE_OWNER)
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        if (!TungstenNative.isAvailable) {
            TungstenSurvivalBridge.isSurvivalSteeringActive = false
            lastSurvivalModeLabel = null
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        val ctx = TungstenWorldSync.ensureContextForLevel(level)
        if (ctx == 0L) {
            TungstenSurvivalBridge.isSurvivalSteeringActive = false
            lastSurvivalModeLabel = null
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        val pauseOnlySurvival = SurvivalSupervisor.isPauseOwnedOnlyBySurvival(
            BaritonePauseArbiter.holds.map { it.owner },
        )
        val decision = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = activeTarget != null,
            idleProjectileDodge = false,
            incomingProjectileThreat = false,
            hasBlockMovementStep = false,
            baritoneStationaryInteraction = false,
            combatMode = CombatArbitrationMode.NONE,
            arbiterPaused = BaritonePauseArbiter.isPaused,
            yieldingNoRouteFallback = false,
            survivalDirectiveActive = true,
            pauseOwnedOnlyBySurvival = pauseOnlySurvival,
            safeguardTripped = safeguard.isTripped,
            isEating = isEating,
        )
        if (!decision.shouldOverrideInputs || decision.controller != ActiveController.SURVIVAL_CONTROLLER) {
            TungstenSurvivalBridge.isSurvivalSteeringActive = false
            lastSurvivalModeLabel = null
            ConflictMonitor.leases.releaseOwner(SURVIVAL_LEASE_OWNER)
            TungstenExecutor.publishIdleOrYield(decision)
            safeguard.recordHealthyTick(clientTick)
            TungstenSurvivalBridge.isSafeguardTripped = false
            return
        }

        if (activeStep != null) {
            runCatching { mc.gameMode?.stopDestroyBlock() }
            activeStep = null
            stepPlan = null
        }

        val tripsBefore = safeguard.snapshot(clientTick).totalTrips
        executeSurvivalTick(
            ctx = ctx,
            level = level,
            player = player,
            directive = directive,
            decision = decision,
            clientTick = clientTick,
        )
        finishTickIfHealthy(clientTick, tripsBefore)
    }

    private fun executeSurvivalTick(
        ctx: Long,
        level: ClientLevel,
        player: LocalPlayer,
        directive: SurvivalDirective,
        decision: TickExecutionDecision,
        clientTick: Long,
    ) {
        val chunkX = player.blockX shr 4
        val chunkZ = player.blockZ shr 4
        val chunkKey = (chunkX.toLong() shl 32) or (chunkZ.toLong() and 0xFFFFFFFFL)
        if (chunkKey != lastSyncedChunkKey || !TungstenWorldSync.isChunkMirrored(chunkX, chunkZ)) {
            lastSyncedChunkKey = chunkKey
            TungstenWorldSync.syncImmediateNeighborhood(level, chunkX, chunkZ, radiusChunks = 2)
        }
        TungstenWorldSync.syncLiveDangerAndProjectiles(level)
        updateRateTelemetry(ctx)

        if (!tryAcquireSurvivalSteeringLease(reason = directive.javaClass.simpleName)) {
            return
        }

        val baseYaw = RotationManager.movementYaw
        val basePitch = RotationManager.currentRotation?.pitch ?: player.xRot
        val lookupProps: (BlockPos) -> VoxelArchetypeProfile = { pos ->
            TungstenWorldSync.archetypes.propsOf(level.getBlockState(pos))
        }

        when {
            directive is SurvivalDirective.EscapeLava ||
                (directive is SurvivalDirective.RetreatFrom && player.isInLava) -> {
                val shore = findNearestDryShore(
                    playerX = player.x,
                    playerY = player.y,
                    playerZ = player.z,
                    lookupProps = lookupProps,
                )
                val (control, aim) = buildLavaEscapeControl(
                    playerX = player.x,
                    playerZ = player.z,
                    currentYaw = baseYaw,
                    shore = shore,
                    inLava = player.isInLava,
                    allowSprint = effectiveAllowSprint(),
                )
                publishValidatedSurvivalStep(
                    decision = decision,
                    control = control,
                    baseYaw = baseYaw,
                    basePitch = basePitch,
                    inWater = false,
                    overrideAim = aim,
                    clientTick = clientTick,
                    modeLabel = "SURVIVAL_SHORE_ESCAPE",
                )
            }
            directive is SurvivalDirective.RetreatFrom -> {
                executeSurvivalRetreatTick(
                    ctx = ctx,
                    level = level,
                    player = player,
                    directive = directive,
                    decision = decision,
                    baseYaw = baseYaw,
                    basePitch = basePitch,
                    lookupProps = lookupProps,
                    clientTick = clientTick,
                )
            }
            directive is SurvivalDirective.SurfaceWater -> {
                executeSurvivalSurfaceTick(
                    ctx = ctx,
                    level = level,
                    player = player,
                    decision = decision,
                    baseYaw = baseYaw,
                    basePitch = basePitch,
                    lookupProps = lookupProps,
                    clientTick = clientTick,
                )
            }
        }
    }

    private fun executeSurvivalRetreatTick(
        ctx: Long,
        level: ClientLevel,
        player: LocalPlayer,
        directive: SurvivalDirective.RetreatFrom,
        decision: TickExecutionDecision,
        baseYaw: Float,
        basePitch: Float,
        lookupProps: (BlockPos) -> VoxelArchetypeProfile,
        clientTick: Long,
    ) {
        val goal = selectRetreatWaypoint(
            playerX = player.x,
            playerY = player.y,
            playerZ = player.z,
            threatX = directive.threatX,
            threatZ = directive.threatZ,
            safeDist = directive.safeDist,
            lookupProps = lookupProps,
        )
        val allowSprint = effectiveAllowSprint()
        val snap = snapshotPlayer(level, player, baseYaw, basePitch)
        val slice = computeBudgetProvider()
        val midX = ((player.x + goal.x) * 0.5).toFloat()
        val midY = ((player.y + goal.y) * 0.5).toFloat()
        val midZ = ((player.z + goal.z) * 0.5).toFloat()
        val corridor = floatArrayOf(
            player.x.toFloat(), player.y.toFloat(), player.z.toFloat(),
            midX, midY, midZ,
            goal.x.toFloat(), goal.y.toFloat(), goal.z.toFloat(),
        )
        val cfg = MppiRolloutConfig(
            mode = TungstenRolloutMode.PLAYER,
            numSamples = slice.mppiSamples.coerceAtMost(512),
            horizonTicks = slice.horizonTicks.coerceAtMost(20),
            pitchNoiseDeg = resolveMppiPitchNoiseDeg(snap.touchingWater, snap.swimming),
            gcdStepDeg = TungstenExecutor.currentGcdStepDeg(),
            minSafeY = level.minY.toFloat(),
            allowGpu = slice.allowGpuDispatch,
            lockYaw = false,
            allowJump = true,
            allowSprint = allowSprint,
        )
        val mppi = TungstenNative.stepMppi(
            ctx = ctx,
            state = snap,
            corridorXYZ = corridor,
            config = cfg,
            exportFan = ModuleBaritone.TungstenSettings.exportRolloutFan,
        )
        rolloutsInWindow += cfg.numSamples
        lastMppiDecision = mppi

        if (mppi != null && !mppi.allUnsafe && !mppi.action.sneak &&
            isFiniteControlOutput(mppi.action, baseYaw, basePitch)
        ) {
            publishValidatedSurvivalStep(
                decision = decision,
                control = mppi.action,
                baseYaw = baseYaw,
                basePitch = basePitch,
                inWater = snap.touchingWater,
                overrideAim = null,
                clientTick = clientTick,
            )
            return
        }
        val (fallbackCtrl, fallbackAim) = buildDirectRetreatControl(
            playerX = player.x,
            playerZ = player.z,
            goalX = goal.x,
            goalZ = goal.z,
            currentYaw = baseYaw,
            inWater = player.isInWater,
            horizontalCollision = player.horizontalCollision,
            allowSprint = allowSprint,
        )
        publishValidatedSurvivalStep(
            decision = decision,
            control = fallbackCtrl,
            baseYaw = baseYaw,
            basePitch = basePitch,
            inWater = player.isInWater,
            overrideAim = fallbackAim,
            clientTick = clientTick,
        )
    }

    private fun executeSurvivalSurfaceTick(
        ctx: Long,
        level: ClientLevel,
        player: LocalPlayer,
        decision: TickExecutionDecision,
        baseYaw: Float,
        basePitch: Float,
        lookupProps: (BlockPos) -> VoxelArchetypeProfile,
        clientTick: Long,
    ) {
        val surface = findNearestAirSurface(
            playerX = player.x,
            playerY = player.y,
            playerZ = player.z,
            lookupProps = lookupProps,
        )
        val targetX = (surface?.x?.plus(0.5)) ?: player.x
        val targetY = (surface?.y?.toDouble()) ?: (player.y + 8.0)
        val targetZ = (surface?.z?.plus(0.5)) ?: player.z
        val snap = snapshotPlayer(level, player, baseYaw, basePitch)
        val slice = computeBudgetProvider()
        val corridor = floatArrayOf(
            player.x.toFloat(), player.y.toFloat(), player.z.toFloat(),
            targetX.toFloat(), targetY.toFloat(), targetZ.toFloat(),
        )
        val cfg = MppiRolloutConfig(
            mode = TungstenRolloutMode.PLAYER,
            numSamples = slice.mppiSamples.coerceAtMost(512),
            horizonTicks = slice.horizonTicks.coerceAtMost(20),
            pitchNoiseDeg = 4.0f,
            gcdStepDeg = TungstenExecutor.currentGcdStepDeg(),
            minSafeY = level.minY.toFloat(),
            allowGpu = slice.allowGpuDispatch,
            lockYaw = false,
            allowJump = true,
            allowSprint = false,
        )
        val mppi = TungstenNative.stepMppi(
            ctx = ctx,
            state = snap,
            corridorXYZ = corridor,
            config = cfg,
            exportFan = ModuleBaritone.TungstenSettings.exportRolloutFan,
        )
        rolloutsInWindow += cfg.numSamples
        lastMppiDecision = mppi

        if (mppi != null && !mppi.allUnsafe && mppi.action.jump && !mppi.action.sneak &&
            isFiniteControlOutput(mppi.action, baseYaw, basePitch)
        ) {
            publishValidatedSurvivalStep(
                decision = decision,
                control = mppi.action,
                baseYaw = baseYaw,
                basePitch = basePitch,
                inWater = true,
                overrideAim = null,
                clientTick = clientTick,
            )
            return
        }
        val (fallbackCtrl, fallbackAim) = buildSurfaceWaterFallbackControl(
            playerX = player.x,
            playerZ = player.z,
            currentYaw = baseYaw,
            surfaceTarget = surface,
        )
        publishValidatedSurvivalStep(
            decision = decision,
            control = fallbackCtrl,
            baseYaw = baseYaw,
            basePitch = basePitch,
            inWater = true,
            overrideAim = fallbackAim,
            clientTick = clientTick,
        )
    }

    internal fun publishValidatedSurvivalStep(
        decision: TickExecutionDecision,
        control: NativeControlInput,
        baseYaw: Float,
        basePitch: Float,
        inWater: Boolean,
        overrideAim: Pair<Float, Float>?,
        clientTick: Long,
        modeLabel: String = "SURVIVAL_MPPI",
    ) {
        if (!isFiniteControlOutput(control, baseYaw, basePitch, overrideAim)) {
            emergencyFailSafeReset(reason = "non-finite survival control output", currentTick = clientTick)
            return
        }
        TungstenExecutor.publishMppiStep(
            decision = decision,
            control = control,
            baseYaw = baseYaw,
            basePitch = basePitch,
            inWater = inWater,
            overrideAim = overrideAim,
        )
        lastSurvivalModeLabel = modeLabel
        TungstenSurvivalBridge.isSurvivalSteeringActive = true
    }

    internal fun findNearestDryShore(
        playerX: Double,
        playerY: Double,
        playerZ: Double,
        lookupProps: (BlockPos) -> VoxelArchetypeProfile,
        radiusXZ: Int = SURVIVAL_SHORE_SCAN_RADIUS,
        minDy: Int = SURVIVAL_SHORE_MIN_DY,
        maxDy: Int = SURVIVAL_SHORE_MAX_DY,
    ): BlockPos? {
        val px = floor(playerX).toInt()
        val feetY = GroundPlanPolicy.plannerFeetY(playerY)
        val pz = floor(playerZ).toInt()
        var best: BlockPos? = null
        var bestScore = Double.MAX_VALUE
        for (dy in minDy..maxDy) {
            for (dx in -radiusXZ..radiusXZ) {
                for (dz in -radiusXZ..radiusXZ) {
                    val pos = BlockPos(px + dx, feetY + dy, pz + dz)
                    if (!isDryStandableShore(pos, lookupProps)) continue
                    val ddx = (pos.x + 0.5) - playerX
                    val ddy = pos.y - playerY
                    val ddz = (pos.z + 0.5) - playerZ
                    val climbPenalty = if (dy >= 2) 2.5 else 0.0
                    val score = ddx * ddx + ddz * ddz + ddy * ddy * 1.5 + climbPenalty
                    if (score < bestScore) {
                        bestScore = score
                        best = pos
                    }
                }
            }
        }
        return best
    }

    private fun isDryStandableShore(
        pos: BlockPos,
        lookupProps: (BlockPos) -> VoxelArchetypeProfile,
    ): Boolean {
        val unsafeFloorMask = VoxelFlags.HAZARD_LETHAL or
            VoxelFlags.LAVA or
            VoxelFlags.FIRE or
            VoxelFlags.CACTUS or
            VoxelFlags.MAGMA or
            VoxelFlags.POWDER_SNOW
        val below = lookupProps(pos.below())
        if (!hasCollisionSupport(below) || (below.flags and unsafeFloorMask) != 0) return false
        val unsafeBodyMask = unsafeFloorMask or VoxelFlags.COBWEB or VoxelFlags.BERRY_BUSH
        val feet = lookupProps(pos)
        val head = lookupProps(pos.above())
        val feetPassable = feet.shapeKind == VoxelShapeKind.EMPTY ||
            feet.shapeKind == VoxelShapeKind.CARPET ||
            feet.shapeKind == VoxelShapeKind.TRAPDOOR_OPEN ||
            feet.shapeKind == VoxelShapeKind.LADDER
        val headPassable = head.shapeKind == VoxelShapeKind.EMPTY ||
            head.shapeKind == VoxelShapeKind.TRAPDOOR_OPEN ||
            head.shapeKind == VoxelShapeKind.LADDER
        return feetPassable &&
            headPassable &&
            (feet.flags and unsafeBodyMask) == 0 &&
            (head.flags and unsafeBodyMask) == 0
    }

    internal fun buildLavaEscapeControl(
        playerX: Double,
        playerZ: Double,
        currentYaw: Float,
        shore: BlockPos?,
        inLava: Boolean,
        allowSprint: Boolean = true,
    ): Pair<NativeControlInput, Pair<Float, Float>> {
        val targetYaw = if (shore != null) {
            val dx = (shore.x + 0.5) - playerX
            val dz = (shore.z + 0.5) - playerZ
            if (hypot(dx, dz) > 0.05) Math.toDegrees(atan2(-dx, dz)).toFloat() else currentYaw
        } else {
            currentYaw
        }
        val targetPitch = if (inLava) LAVA_ESCAPE_PITCH_DEG else 0.0f
        val control = NativeControlInput(
            forward = 1,
            strafe = 0,
            jump = true,
            sneak = false,
            sprint = !inLava && allowSprint,
            paddleLeft = false,
            paddleRight = false,
            boost = false,
            yawDelta = 0.0f,
            pitchDelta = 0.0f,
        )
        return control to (targetYaw to targetPitch)
    }

    internal fun selectRetreatWaypoint(
        playerX: Double,
        playerY: Double,
        playerZ: Double,
        threatX: Double,
        threatZ: Double,
        safeDist: Double,
        lookupProps: (BlockPos) -> VoxelArchetypeProfile,
    ): Vec3 {
        val awayX = playerX - threatX
        val awayZ = playerZ - threatZ
        val baseAngle = if (hypot(awayX, awayZ) > 0.05) atan2(awayZ, awayX) else 0.0
        val targetDist = maxOf(safeDist + 2.5, 9.5).coerceAtMost(12.0)
        val feetY = GroundPlanPolicy.plannerFeetY(playerY)
        val candidateOffsetsDeg = doubleArrayOf(0.0, 30.0, -30.0, 60.0, -60.0)
        var bestAngle = baseAngle
        var bestScore = Double.NEGATIVE_INFINITY
        for (offsetDeg in candidateOffsetsDeg) {
            val angle = baseAngle + Math.toRadians(offsetDeg)
            val dirX = cos(angle)
            val dirZ = sin(angle)
            val clearance = traceHorizontalClearance(
                startX = playerX,
                feetY = feetY,
                startZ = playerZ,
                dirX = dirX,
                dirZ = dirZ,
                maxSteps = targetDist.roundToInt(),
                lookupProps = lookupProps,
            )
            // Small tie-breaker favoring straight away from threat (offsetDeg == 0)
            val score = clearance - abs(offsetDeg) * 0.005
            if (score > bestScore) {
                bestScore = score
                bestAngle = angle
            }
        }
        return Vec3(
            playerX + cos(bestAngle) * targetDist,
            playerY,
            playerZ + sin(bestAngle) * targetDist,
        )
    }

    private fun traceHorizontalClearance(
        startX: Double,
        feetY: Int,
        startZ: Double,
        dirX: Double,
        dirZ: Double,
        maxSteps: Int,
        lookupProps: (BlockPos) -> VoxelArchetypeProfile,
    ): Double {
        val lethalMask = VoxelFlags.LAVA or VoxelFlags.HAZARD_LETHAL or VoxelFlags.POWDER_SNOW
        var clear = 0.0
        for (step in 1..maxSteps) {
            val bx = floor(startX + dirX * step).toInt()
            val bz = floor(startZ + dirZ * step).toInt()
            val feet = lookupProps(BlockPos(bx, feetY, bz))
            val head = lookupProps(BlockPos(bx, feetY + 1, bz))
            val below = lookupProps(BlockPos(bx, feetY - 1, bz))
            val blocked = (feet.shapeKind != VoxelShapeKind.EMPTY && feet.shapeKind != VoxelShapeKind.CARPET) ||
                head.shapeKind != VoxelShapeKind.EMPTY
            val hazardous = (feet.flags and lethalMask) != 0 ||
                (head.flags and lethalMask) != 0 ||
                (below.flags and lethalMask) != 0
            if (blocked || hazardous) break
            clear += 1.0
        }
        return clear
    }

    internal fun buildDirectRetreatControl(
        playerX: Double,
        playerZ: Double,
        goalX: Double,
        goalZ: Double,
        currentYaw: Float,
        inWater: Boolean,
        horizontalCollision: Boolean,
        allowSprint: Boolean,
    ): Pair<NativeControlInput, Pair<Float, Float>> {
        val dx = goalX - playerX
        val dz = goalZ - playerZ
        val yaw = if (hypot(dx, dz) > 0.05) Math.toDegrees(atan2(-dx, dz)).toFloat() else currentYaw
        val control = NativeControlInput(
            forward = 1,
            strafe = 0,
            jump = horizontalCollision || inWater,
            sneak = false,
            sprint = allowSprint && !inWater,
            paddleLeft = false,
            paddleRight = false,
            boost = false,
            yawDelta = 0.0f,
            pitchDelta = 0.0f,
        )
        return control to (yaw to 0.0f)
    }

    internal fun findNearestAirSurface(
        playerX: Double,
        playerY: Double,
        playerZ: Double,
        lookupProps: (BlockPos) -> VoxelArchetypeProfile,
        radiusXZ: Int = 5,
        maxAbove: Int = 12,
    ): BlockPos? {
        val px = floor(playerX).toInt()
        val feetY = GroundPlanPolicy.plannerFeetY(playerY)
        val pz = floor(playerZ).toInt()
        var best: BlockPos? = null
        var bestScore = Double.MAX_VALUE
        for (dx in -radiusXZ..radiusXZ) {
            for (dz in -radiusXZ..radiusXZ) {
                val airPos = scanColumnForAirSurface(
                    bx = px + dx,
                    feetY = feetY,
                    bz = pz + dz,
                    maxAbove = maxAbove,
                    lookupProps = lookupProps,
                ) ?: continue
                val score = (dx * dx + dz * dz).toDouble() + (airPos.y - feetY) * 0.5
                if (score < bestScore) {
                    bestScore = score
                    best = airPos
                }
            }
        }
        return best
    }

    private fun scanColumnForAirSurface(
        bx: Int,
        feetY: Int,
        bz: Int,
        maxAbove: Int,
        lookupProps: (BlockPos) -> VoxelArchetypeProfile,
    ): BlockPos? {
        val fluidOrHazard = VoxelFlags.WATER or VoxelFlags.LAVA or VoxelFlags.HAZARD_LETHAL
        for (dy in 1..maxAbove) {
            val pos = BlockPos(bx, feetY + dy, bz)
            val props = lookupProps(pos)
            if (props.shapeKind != VoxelShapeKind.EMPTY) return null
            if ((props.flags and fluidOrHazard) == 0) return pos
        }
        return null
    }

    internal fun buildSurfaceWaterFallbackControl(
        playerX: Double,
        playerZ: Double,
        currentYaw: Float,
        surfaceTarget: BlockPos?,
    ): Pair<NativeControlInput, Pair<Float, Float>> {
        var forward = 0
        var targetYaw = currentYaw
        if (surfaceTarget != null) {
            val dx = (surfaceTarget.x + 0.5) - playerX
            val dz = (surfaceTarget.z + 0.5) - playerZ
            if (hypot(dx, dz) > 0.6) {
                forward = 1
                targetYaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
            }
        }
        val control = NativeControlInput(
            forward = forward,
            strafe = 0,
            jump = true,
            sneak = false,
            sprint = false,
            paddleLeft = false,
            paddleRight = false,
            boost = false,
            yawDelta = 0.0f,
            pitchDelta = 0.0f,
        )
        return control to (targetYaw to WATER_SURFACE_PITCH_DEG)
    }

    internal fun resolveBoatStatus(
        isUnderWater: Boolean,
        isInWater: Boolean,
        onGround: Boolean,
        surface: BoatSurface,
    ): Int = when {
        isUnderWater -> TungstenAbi.BOAT_STATUS_UNDER_WATER
        isInWater || surface == BoatSurface.WATER_SOURCE || surface == BoatSurface.WATER_FLOWING ->
            TungstenAbi.BOAT_STATUS_IN_WATER
        onGround || surface == BoatSurface.ICE || surface == BoatSurface.BLUE_ICE ->
            TungstenAbi.BOAT_STATUS_ON_LAND
        else -> TungstenAbi.BOAT_STATUS_AUTO
    }

    private fun executeBlockMovementTick(
        level: ClientLevel,
        player: LocalPlayer,
        decision: TickExecutionDecision,
        clientTick: Long,
    ) {
        val step = activeStep
        if (step == null) {
            TungstenExecutor.publishIdleOrYield(decision.copy(shouldOverrideInputs = false))
            return
        }
        val pendingSupport = (step as? BlockMovementStep.TraverseBreakPlace)?.placeTarget
        val hasThrowaway = ThrowawayBlocks.count(hotbarStacks(player), throwawayConfig(), level) > 0
        val sensor = MovementSensor(
            feetX = player.x,
            feetY = player.y,
            feetZ = player.z,
            onGround = player.onGround(),
            crouchingPose = player.hasPose(Pose.CROUCHING),
            segmentLethal = isSegmentLethal(level, step.src, step.dest, pendingSupport),
            lookupProps = { pos -> TungstenWorldSync.archetypes.propsOf(level.getBlockState(pos)) },
            hasThrowaway = hasThrowaway,
            inWater = player.isInWater,
            onClimbable = player.onClimbable(),
        )
        val cmd = step.tick(sensor)
        when (cmd.status) {
            MovementStepStatus.RUNNING -> {
                val aimedCmd = applyBlockInteractionAndAim(
                    level = level,
                    player = player,
                    step = step,
                    cmd = cmd,
                    lockYaw = decision.lockYaw,
                )
                if (aimedCmd.status == MovementStepStatus.ABORTED_REPLAN) {
                    mc.gameMode?.stopDestroyBlock()
                    activeStep = null
                    stepPlan = null
                    currentPlan = null
                    lastReplanTick = -REPLAN_INTERVAL_TICKS
                    initialBackoff.reset()
                    TungstenExecutor.publishIdleOrYield(decision.copy(shouldOverrideInputs = false))
                    return
                }
                val baseYaw = if (decision.lockYaw) player.yRot else RotationManager.movementYaw
                val basePitch = if (decision.lockYaw) player.xRot else (RotationManager.currentRotation?.pitch ?: player.xRot)
                val aimedYawOk = aimedCmd.targetYaw?.isFinite() ?: true
                val aimedPitchOk = aimedCmd.targetPitch?.isFinite() ?: true
                if (!baseYaw.isFinite() || !basePitch.isFinite() || !aimedYawOk || !aimedPitchOk) {
                    emergencyFailSafeReset(reason = "non-finite block step aim", currentTick = clientTick)
                    return
                }
                TungstenExecutor.publishBlockMovementStep(decision, aimedCmd, baseYaw, basePitch)
            }
            MovementStepStatus.COMPLETED -> {
                mc.gameMode?.stopDestroyBlock()
                activeStep = null
                val plan = currentPlan
                currentWaypointIndex = GroundPlanPolicy.indexAfterStepCompleted(
                    samePlan = plan === stepPlan,
                    currentIndex = currentWaypointIndex,
                    planSize = plan?.waypoints?.size ?: 0,
                    closestIndex = plan?.let { findClosestWaypoint(it.waypoints, player) } ?: 0,
                )
                stepPlan = null
                TungstenExecutor.publishIdleOrYield(decision.copy(shouldOverrideInputs = false))
            }
            MovementStepStatus.ABORTED_REPLAN -> {
                mc.gameMode?.stopDestroyBlock()
                activeStep = null
                stepPlan = null
                currentPlan = null
                lastReplanTick = -REPLAN_INTERVAL_TICKS
                initialBackoff.reset()
                TungstenExecutor.publishIdleOrYield(decision.copy(shouldOverrideInputs = false))
            }
        }
    }

    private fun applyBlockInteractionAndAim(
        level: ClientLevel,
        player: LocalPlayer,
        step: BlockMovementStep,
        cmd: BlockMovementCommand,
        lockYaw: Boolean,
    ): BlockMovementCommand {
        val curRot = RotationManager.currentRotation
        val curYaw = curRot?.yaw ?: player.yRot
        val curPitch = curRot?.pitch ?: player.xRot
        val serverRot = RotationManager.serverRotation
        val checkServerRot = curRot != null || TungstenExecutor.isAntiCheatAdaptEnabled()
        val isSettling = TungstenExecutor.isAntiCheatSettling()

        cmd.breakTarget?.let { target ->
            return handleBreakTarget(
                level = level,
                player = player,
                step = step,
                cmd = cmd,
                target = target,
                curYaw = curYaw,
                curPitch = curPitch,
                serverYaw = serverRot.yaw,
                serverPitch = serverRot.pitch,
                checkServerRot = checkServerRot,
                isSettling = isSettling,
                lockYaw = lockYaw,
            )
        }
        mc.gameMode?.stopDestroyBlock()

        cmd.placeTarget?.let { target ->
            handlePlaceTarget(
                level = level,
                player = player,
                step = step,
                cmd = cmd,
                target = target,
                curYaw = curYaw,
                curPitch = curPitch,
                serverYaw = serverRot.yaw,
                serverPitch = serverRot.pitch,
                checkServerRot = checkServerRot,
                isSettling = isSettling,
                lockYaw = lockYaw,
            )?.let { return it }
        }

        val doorAim = tryAutoOpenDoorOrGate(level, player, lockYaw)
        if (doorAim != null) {
            return projectMoveCommand(player, cmd.copy(targetYaw = doorAim.first, targetPitch = doorAim.second), lockYaw)
        }

        val aimX = cmd.moveToX ?: (step.dest.x + 0.5)
        val aimZ = cmd.moveToZ ?: (step.dest.z + 0.5)
        val dx = aimX - player.x
        val dz = aimZ - player.z
        val walkYaw = if (hypot(dx, dz) > 0.05) Math.toDegrees(atan2(-dx, dz)).toFloat() else curYaw
        val aimYaw = cmd.targetYaw ?: walkYaw
        return projectMoveCommand(player, cmd.copy(targetYaw = aimYaw), lockYaw)
    }

    private fun handleBreakTarget(
        level: ClientLevel,
        player: LocalPlayer,
        step: BlockMovementStep,
        cmd: BlockMovementCommand,
        target: BlockPos,
        curYaw: Float,
        curPitch: Float,
        serverYaw: Float,
        serverPitch: Float,
        checkServerRot: Boolean,
        isSettling: Boolean,
        lockYaw: Boolean,
    ): BlockMovementCommand {
        val state = level.getBlockState(target)
        if (isClosedHandOpenable(state)) {
            val openCmd = handleClosedOpenableBreakTarget(
                level = level,
                player = player,
                step = step,
                cmd = cmd,
                target = target,
                state = state,
                curYaw = curYaw,
                curPitch = curPitch,
                serverYaw = serverYaw,
                serverPitch = serverPitch,
                checkServerRot = checkServerRot,
                isSettling = isSettling,
                lockYaw = lockYaw,
            )
            if (openCmd != null) return openCmd
        }
        if (state.getDestroySpeed(level, target) < 0f) {
            refuseBreakBlock(TungstenWorldSync.nativeCtx, target, BlockMovementStep.BREAK_REFUSAL_MS)
            return cmd.copy(status = MovementStepStatus.ABORTED_REPLAN, breakTarget = null)
        }
        selectBestToolFor(level, player, state)
        val aimPoint = blockOutlineCenter(level, target, state)
        val (yaw, pitch) = lookAnglesTo(
            player = player,
            tx = aimPoint.x,
            ty = aimPoint.y,
            tz = aimPoint.z,
            fallbackYaw = curYaw,
        )
        val aimYaw = cmd.targetYaw ?: yaw
        val aimPitch = cmd.targetPitch ?: pitch
        val distSq = player.eyePosition.distanceToSqr(aimPoint)
        val aligned = !isSettling &&
            distSq <= MAX_INTERACT_REACH * MAX_INTERACT_REACH &&
            isClickRotationAligned(
                curYaw = curYaw,
                curPitch = curPitch,
                serverYaw = serverYaw,
                serverPitch = serverPitch,
                targetYaw = aimYaw,
                targetPitch = aimPitch,
                checkServerRotation = checkServerRot,
            )
        val hit = if (aligned) {
            raycastBlock(level = level, player = player, yaw = curYaw, pitch = curPitch, maxReach = MAX_INTERACT_REACH)
        } else {
            null
        }
        if (hit != null && hit.type == HitResult.Type.BLOCK && hit.blockPos == target) {
            mc.gameMode?.continueDestroyBlock(target, hit.direction)
            player.swing(InteractionHand.MAIN_HAND)
        } else {
            if (isSettling) mc.gameMode?.stopDestroyBlock()
            step.onBreakDeferred()
        }
        return projectMoveCommand(player, cmd.copy(targetYaw = aimYaw, targetPitch = aimPitch), lockYaw)
    }

    internal fun shouldDeferOpenWhileSneaking(isShiftKeyDown: Boolean): Boolean = isShiftKeyDown

    private fun handleClosedOpenableBreakTarget(
        level: ClientLevel,
        player: LocalPlayer,
        step: BlockMovementStep,
        cmd: BlockMovementCommand,
        target: BlockPos,
        state: BlockState,
        curYaw: Float,
        curPitch: Float,
        serverYaw: Float,
        serverPitch: Float,
        checkServerRot: Boolean,
        isSettling: Boolean,
        lockYaw: Boolean,
    ): BlockMovementCommand? {
        val canonical = canonicalDoorPos(target, state)
        if (!openRefusals.isRefused(canonical) && !lockYaw) {
            step.onBreakDeferred()
            mc.gameMode?.stopDestroyBlock()
            if (shouldDeferOpenWhileSneaking(player.isShiftKeyDown)) {
                val aimPoint = blockOutlineCenter(level, target, state)
                val (aimYaw, aimPitch) = lookAnglesTo(
                    player = player,
                    tx = aimPoint.x,
                    ty = aimPoint.y,
                    tz = aimPoint.z,
                    fallbackYaw = curYaw,
                )
                return projectMoveCommand(
                    player,
                    cmd.copy(sneak = false, targetYaw = aimYaw, targetPitch = aimPitch),
                    lockYaw,
                )
            }
            val aim = interactOpenableTarget(
                level = level,
                player = player,
                pos = target,
                canonical = canonical,
                state = state,
                curYaw = curYaw,
                curPitch = curPitch,
                serverYaw = serverYaw,
                serverPitch = serverPitch,
                checkServerRot = checkServerRot,
                isSettling = isSettling,
            )
            if (openRefusals.isRefused(canonical) && !effectiveAllowBreak()) {
                refuseBreakBlock(TungstenWorldSync.nativeCtx, target, BlockMovementStep.BREAK_REFUSAL_MS)
                return cmd.copy(status = MovementStepStatus.ABORTED_REPLAN, breakTarget = null)
            }
            val aimed = if (aim != null) {
                cmd.copy(sneak = false, targetYaw = aim.first, targetPitch = aim.second)
            } else {
                cmd.copy(sneak = false)
            }
            return projectMoveCommand(player, aimed, lockYaw)
        }
        if (openRefusals.isRefused(canonical) && !effectiveAllowBreak()) {
            refuseBreakBlock(TungstenWorldSync.nativeCtx, target, BlockMovementStep.BREAK_REFUSAL_MS)
            return cmd.copy(status = MovementStepStatus.ABORTED_REPLAN, breakTarget = null)
        }
        return null
    }

    private fun handlePlaceTarget(
        level: ClientLevel,
        player: LocalPlayer,
        step: BlockMovementStep,
        cmd: BlockMovementCommand,
        target: BlockPos,
        curYaw: Float,
        curPitch: Float,
        serverYaw: Float,
        serverPitch: Float,
        checkServerRot: Boolean,
        isSettling: Boolean,
        lockYaw: Boolean,
    ): BlockMovementCommand? {
        if (!selectThrowawayHotbar(player)) {
            // M2: abort cleanly for immediate replan instead of poisoning PlaceRefusalTable
            return cmd.copy(status = MovementStepStatus.ABORTED_REPLAN, placeTarget = null)
        }
        val support = findSupportFace(level, target, player, step)
        if (support == null) {
            step.onPlaceDeferred()
            return null
        }
        val (yaw, pitch) = lookAnglesTo(
            player = player,
            tx = support.hitVec.x,
            ty = support.hitVec.y,
            tz = support.hitVec.z,
            fallbackYaw = curYaw,
        )
        val aimYaw = cmd.targetYaw ?: yaw
        val aimPitch = cmd.targetPitch ?: pitch
        val canClick = !isSettling &&
            !placeCooldown.isCoolingDown(ticks) &&
            isClickRotationAligned(
                curYaw = curYaw,
                curPitch = curPitch,
                serverYaw = serverYaw,
                serverPitch = serverPitch,
                targetYaw = aimYaw,
                targetPitch = aimPitch,
                checkServerRotation = checkServerRot,
            )
        val hit = if (canClick) {
            raycastBlock(level = level, player = player, yaw = curYaw, pitch = curPitch, maxReach = MAX_INTERACT_REACH)
        } else {
            null
        }
        if (hit != null &&
            hit.type == HitResult.Type.BLOCK &&
            hit.blockPos == support.supportPos &&
            hit.direction == support.face
        ) {
            val placeHit = BlockHitResult(hit.location, support.face, support.supportPos, false)
            mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, placeHit)
            player.swing(InteractionHand.MAIN_HAND)
            placeCooldown.recordPlacement(ticks)
        } else {
            step.onPlaceDeferred()
        }
        return projectMoveCommand(player, cmd.copy(targetYaw = aimYaw, targetPitch = aimPitch), lockYaw)
    }

    private fun blockOutlineCenter(level: ClientLevel, pos: BlockPos, state: BlockState): Vec3 {
        val shape = runCatching { state.getShape(level, pos) }.getOrNull()
        if (shape == null || shape.isEmpty) {
            return Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)
        }
        val b = shape.bounds()
        return Vec3(
            pos.x + (b.minX + b.maxX) * 0.5,
            pos.y + (b.minY + b.maxY) * 0.5,
            pos.z + (b.minZ + b.maxZ) * 0.5,
        )
    }

    private fun raycastBlock(
        level: ClientLevel,
        player: LocalPlayer,
        yaw: Float,
        pitch: Float,
        maxReach: Double,
    ): BlockHitResult {
        val eye = player.eyePosition
        val look = Vec3.directionFromRotation(pitch, yaw)
        val end = eye.add(look.scale(maxReach))
        return level.clip(
            ClipContext(
                eye,
                end,
                ClipContext.Block.OUTLINE,
                ClipContext.Fluid.NONE,
                player,
            ),
        )
    }

    private fun refuseBreakBlock(ctx: Long, pos: BlockPos, durationMs: Long) {
        breakRefusals.refuseForMs(pos, durationMs)
        TungstenWorldSync.applyBreakRefusal(ctx, pos)
    }

    private fun projectMoveCommand(
        player: LocalPlayer,
        cmd: BlockMovementCommand,
        lockYaw: Boolean,
    ): BlockMovementCommand {
        val mx = cmd.moveToX ?: return cmd
        val mz = cmd.moveToZ ?: return cmd
        val facingYaw = if (lockYaw) player.yRot else (cmd.targetYaw ?: RotationManager.movementYaw)
        val (fwd, strafe) = computeRelativeMoveInput(mx - player.x, mz - player.z, facingYaw)
        return cmd.copy(forward = fwd, strafe = strafe)
    }

    private fun executeGroundMppiTick(
        ctx: Long,
        level: ClientLevel,
        player: LocalPlayer,
        target: InterceptedBaritoneTarget?,
        taskActive: Boolean,
        decision: TickExecutionDecision,
        clientTick: Long,
        doorAimOverride: Pair<Float, Float>? = null,
    ) {
        val slice = computeBudgetProvider()
        val corridor = if (taskActive && target != null) {
            buildGroundCorridor(level, player, target)
        } else {
            floatArrayOf(player.x.toFloat(), player.y.toFloat(), player.z.toFloat())
        }
        if (corridor.isEmpty()) {
            // Hold inputs neutral rather than lurching blindly before initial route is ready
            TungstenExecutor.publishIdleOrYield(decision.copy(shouldOverrideInputs = false))
            return
        }
        val baseYaw = if (decision.lockYaw) player.yRot else RotationManager.movementYaw
        val basePitch = if (decision.lockYaw) player.xRot else (RotationManager.currentRotation?.pitch ?: player.xRot)
        val snap = snapshotPlayer(level, player, baseYaw, basePitch)
        val cfg = MppiRolloutConfig(
            mode = TungstenRolloutMode.PLAYER,
            numSamples = slice.mppiSamples,
            horizonTicks = slice.horizonTicks,
            pitchNoiseDeg = resolveMppiPitchNoiseDeg(snap.touchingWater, snap.swimming),
            gcdStepDeg = TungstenExecutor.currentGcdStepDeg(),
            minSafeY = level.minY.toFloat(),
            allowGpu = slice.allowGpuDispatch,
            lockYaw = decision.lockYaw,
            allowJump = true,
            allowSprint = effectiveAllowSprint(),
        )
        val mppi = TungstenNative.stepMppi(
            ctx = ctx,
            state = snap,
            corridorXYZ = corridor,
            config = cfg,
            exportFan = ModuleBaritone.TungstenSettings.exportRolloutFan,
        )
        rolloutsInWindow += cfg.numSamples
        lastMppiDecision = mppi
        if (mppi != null) {
            if (!isFiniteControlOutput(mppi.action, baseYaw, basePitch, doorAimOverride)) {
                emergencyFailSafeReset(reason = "non-finite MPPI control output", currentTick = clientTick)
                return
            }
            TungstenExecutor.publishMppiStep(
                decision = decision,
                control = mppi.action,
                baseYaw = baseYaw,
                basePitch = basePitch,
                inWater = snap.touchingWater,
                overrideAim = doorAimOverride,
            )
        } else {
            TungstenExecutor.publishIdleOrYield(decision.copy(shouldOverrideInputs = false))
        }
    }

    fun stepBoatMppi(
        boat: AbstractBoat,
        yawVel: Float,
        surface: BoatSurface,
        waypoints: List<PathPoint>,
    ): MppiDecision? {
        val level = mc.level ?: return null
        if (!ModuleBaritone.TungstenSettings.enabled || !TungstenNative.isAvailable) return null
        val ctx = TungstenWorldSync.ensureContextForLevel(level)
        if (ctx == 0L || waypoints.isEmpty()) return null

        val surfId = when (surface) {
            BoatSurface.WATER_SOURCE, BoatSurface.WATER_FLOWING -> 0
            BoatSurface.ICE -> 1
            BoatSurface.BLUE_ICE -> 2
            BoatSurface.LAND -> 3
        }
        val boatStatus = resolveBoatStatus(
            isUnderWater = boat.isUnderWater,
            isInWater = boat.isInWater,
            onGround = boat.onGround(),
            surface = surface,
        )
        val state = BoatPhysicsSnapshot(
            x = boat.x.toFloat(),
            y = boat.y.toFloat(),
            z = boat.z.toFloat(),
            vx = boat.deltaMovement.x.toFloat(),
            vy = boat.deltaMovement.y.toFloat(),
            vz = boat.deltaMovement.z.toFloat(),
            yaw = boat.yRot,
            deltaRot = yawVel,
            surface = surfId,
            boatStatus = boatStatus,
            oldBoatStatus = boatStatus,
        )
        val startIdx = nearestBoatWaypointIndex(boat.x, boat.z, waypoints)
        val count = minOf(waypoints.size - startIdx, CORRIDOR_WAYPOINT_LIMIT)
        val corridor = FloatArray(count * 3)
        for (i in 0 until count) {
            val wp = waypoints[startIdx + i]
            corridor[i * 3 + 0] = wp.x + 0.5f
            corridor[i * 3 + 1] = wp.y.toFloat()
            corridor[i * 3 + 2] = wp.z + 0.5f
        }
        val slice = computeBudgetProvider()
        val cfg = MppiRolloutConfig(
            mode = TungstenRolloutMode.BOAT,
            numSamples = slice.mppiSamples,
            horizonTicks = slice.horizonTicks,
            yawNoiseDeg = 18.0f,
            gcdStepDeg = TungstenExecutor.currentGcdStepDeg(),
            minSafeY = level.minY.toFloat(),
            allowGpu = slice.allowGpuDispatch,
        )
        return TungstenNative.stepMppi(
            ctx = ctx,
            state = state,
            corridorXYZ = corridor,
            config = cfg,
            exportFan = ModuleBaritone.TungstenSettings.exportRolloutFan,
        )?.also {
            rolloutsInWindow += cfg.numSamples
            lastMppiDecision = it
        }
    }

    fun stepElytraMppi(
        state: FlightState,
        corridorPoints: List<V3>,
        minSafeY: Float,
    ): MppiDecision? {
        val level = mc.level ?: return null
        if (!ModuleBaritone.TungstenSettings.enabled || !TungstenNative.isAvailable) return null
        val ctx = TungstenWorldSync.ensureContextForLevel(level)
        if (ctx == 0L || corridorPoints.isEmpty()) return null

        val snap = ElytraPhysicsSnapshot(
            x = state.pos.x.toFloat(),
            y = state.pos.y.toFloat(),
            z = state.pos.z.toFloat(),
            vx = state.motion.x.toFloat(),
            vy = state.motion.y.toFloat(),
            vz = state.motion.z.toFloat(),
            yaw = state.yaw,
            pitch = state.pitch,
            boostTicks = state.boostTicks,
            rocketsUsed = 0,
        )
        val corridor = ElytraCorridor.slice(corridorPoints, state.pos, CORRIDOR_WAYPOINT_LIMIT)
        val slice = computeBudgetProvider()
        val cfg = MppiRolloutConfig(
            mode = TungstenRolloutMode.ELYTRA,
            numSamples = slice.mppiSamples,
            horizonTicks = maxOf(slice.horizonTicks, 24),
            yawNoiseDeg = 14.0f,
            pitchNoiseDeg = 8.0f,
            gcdStepDeg = TungstenExecutor.currentGcdStepDeg(),
            minSafeY = minSafeY,
            allowGpu = slice.allowGpuDispatch,
        )
        return TungstenNative.stepMppi(
            ctx = ctx,
            state = snap,
            corridorXYZ = corridor,
            config = cfg,
            exportFan = ModuleBaritone.TungstenSettings.exportRolloutFan,
        )?.also {
            rolloutsInWindow += cfg.numSamples
            lastMppiDecision = it
        }
    }

    internal fun resolvePlannerTimeoutsMs(isInitialPlan: Boolean, sliceMs: Float): Pair<Float, Float> =
        if (isInitialPlan) {
            maxOf(sliceMs, 45.0f) to maxOf(sliceMs * 2.0f, 65.0f)
        } else {
            sliceMs to (sliceMs * 2.0f).coerceAtMost(25.0f)
        }

    internal fun shouldAllowDirectUnplannedStep(
        horizDist: Double,
        vertDist: Double,
        segmentLethal: Boolean,
    ): Boolean = horizDist <= 1.75 && vertDist <= 1.0 && !segmentLethal

    private fun maintainMacroPlan(
        ctx: Long,
        level: ClientLevel,
        player: LocalPlayer,
        target: InterceptedBaritoneTarget,
    ) {
        val plan = currentPlan
        val isInitialPlan = (plan == null)
        planProgress.observe(plan, currentWaypointIndex, ticks)
        if (GroundPlanPolicy.shouldDeferReplan(isInitialPlan, activeStep != null, isPlannerGrounded(player))) return
        if (isInitialPlan && !initialBackoff.ready(ticks)) return
        val nearPartialEnd = plan != null && plan.isPartial &&
            plan.waypoints.size - currentWaypointIndex <= 5
        if (!isInitialPlan && !nearPartialEnd && ticks - lastReplanTick < REPLAN_INTERVAL_TICKS) {
            return
        }
        val view = ReplanView(
            target,
            currentWaypointIndex,
            nearPartialEnd,
            player.x,
            player.y,
            player.z,
            planProgress.effectiveStalledTicks(ticks),
        )
        // lastReplanTick stays put on a skip, so a stall or a lagback off the route replans on that very tick.
        // Trade-off: a kept complete route does not re-route around danger that appears later (mobs, players,
        // new evaluated zones) until a stall or leaving the route; only MPPI's local danger cost reacts to it.
        if (!isInitialPlan && GroundPlanPolicy.shouldSkipPeriodicReplan(plan, view)) return
        if (isInitialPlan && initialBackoff.firstAttempt) {
            // Later retries rely on the per-chunk sync; re-packing 7x7 chunks on every retry stalls the game thread
            TungstenWorldSync.syncImmediateNeighborhood(level, player.blockX shr 4, player.blockZ shr 4, radiusChunks = 3)
        }
        val slice = computeBudgetProvider()
        val (primaryMs, failureMs) = resolvePlannerTimeoutsMs(isInitialPlan, slice.plannerSliceMs)
        val throwaway = ThrowawayBlocks.count(hotbarStacks(player), throwawayConfig(), level)
        val req = buildPlanRequest(level, player, target, primaryMs to failureMs, throwaway)
        val adopted = GroundPlanPolicy.planThenRestore(
            syncPlannerView = { TungstenWorldSync.syncLiveDangerAndProjectiles(level, DangerZoneSelection.PLANNER_ROUTE) },
            plan = { TungstenNative.planMacro(ctx, req)?.let { GroundPlanPolicy.clampToPlacementBudget(it, throwaway) } },
            adopt = { computed -> adoptOrKeep(plan, computed, view, player) },
            syncControllerView = { TungstenWorldSync.syncLiveDangerAndProjectiles(level) },
        )
        if (adopted != null && isInitialPlan) warmstartAlongPlan(ctx, level, player, adopted, slice.allowGpuDispatch)
    }

    /** Takes [computed] as the current plan when [GroundPlanPolicy.shouldAdoptReplan] says so; counts the attempt */
    private fun adoptOrKeep(plan: MacroPlanData?, computed: MacroPlanData?, view: ReplanView, player: LocalPlayer): Boolean {
        val isInitialPlan = plan == null
        lastReplanTick = ticks
        if (!isInitialPlan) CruiseCounters.replans.incrementAndGet()
        val adopted = computed != null && GroundPlanPolicy.shouldAdoptReplan(plan, computed, view)
        if (adopted) {
            initialBackoff.reset()
            currentPlan = computed
            currentWaypointIndex = findClosestWaypoint(computed.waypoints, player)
        } else if (isInitialPlan) {
            initialBackoff.recordFailure(ticks)
        } else if (GroundPlanPolicy.shouldDropStalledPlan(plan, computed, view.stalledTicks)) {
            // Kept plan has been stalled for >= 3s and native replan found no route: drop it so Baritone can recover
            currentPlan = null
            activeStep = null
            stepPlan = null
            initialBackoff.recordFailure(ticks)
        }
        return adopted
    }

    /**
     * Simulates the first multi-tick physics trajectory along the new route before tick 1 of movement,
     * so MPPI starts warm on a verified physical path.
     */
    private fun warmstartAlongPlan(ctx: Long, level: ClientLevel, player: LocalPlayer, plan: MacroPlanData, allowGpu: Boolean) {
        val startSnap = snapshotPlayer(level, player, RotationManager.movementYaw, player.xRot)
        val lastWp = plan.waypoints.last()
        TungstenNative.warmstartTrajectory(
            ctx = ctx,
            state = startSnap,
            guide = plan.waypoints.subList(currentWaypointIndex, plan.waypoints.size),
            goalX = lastWp.x + 0.5f,
            goalY = lastWp.y.toFloat(),
            goalZ = lastWp.z + 0.5f,
            budgetMs = if (allowGpu) 18.0f else 12.0f,
            allowGpu = allowGpu,
        )
    }

    private fun buildPlanRequest(
        level: ClientLevel,
        player: LocalPlayer,
        target: InterceptedBaritoneTarget,
        timeoutsMs: Pair<Float, Float>,
        throwawayCount: Int,
    ): MacroPlanRequest {
        val border = level.worldBorder
        val rawSpeedAmp = player.getEffect(MobEffects.SPEED)?.amplifier ?: -1
        val slownessAmp = player.getEffect(MobEffects.SLOWNESS)?.amplifier ?: -1
        val parkourSpeedOk = resolveMovementSpeedMultiplier(rawSpeedAmp, slownessAmp) >= 0.95f
        return MacroPlanRequest(
            startX = player.blockX,
            startY = GroundPlanPolicy.plannerFeetY(player.y),
            startZ = player.blockZ,
            goalType = target.kind,
            goalX = target.x,
            goalY = target.y,
            goalZ = target.z,
            radius = target.radius,
            startFeetY = player.y,
            primaryTimeoutMs = timeoutsMs.first,
            failureTimeoutMs = timeoutsMs.second,
            maxFallNoWater = 3,
            worldBorderMinX = floor(border.minX).toInt(),
            worldBorderMaxX = floor(border.maxX).toInt(),
            worldBorderMinZ = floor(border.minZ).toInt(),
            worldBorderMaxZ = floor(border.maxZ).toInt(),
            allowBreak = effectiveAllowBreak(),
            allowPlace = effectiveAllowPlace(),
            allowParkour = effectiveAllowParkour() && parkourSpeedOk,
            allowSprint = effectiveAllowSprint(),
            hasThrowaway = throwawayCount > 0,
            throwawayCount = throwawayCount,
            // Tungsten does not yet execute water-bucket MLG placements; keep false to match native MacroPlanner.
            hasWaterBucket = false,
            hasBoat = BoatItems.hasBoat(player),
            canSwimLava = player.hasEffect(MobEffects.FIRE_RESISTANCE),
        )
    }

    /** A start node the planner can stand on: ground, water or lava (a fire-resistant swim), a ladder or creative flight */
    private fun isPlannerGrounded(player: LocalPlayer): Boolean =
        player.onGround() || player.isInWater || player.isInLava || player.onClimbable() || player.abilities.flying

    internal fun resolveStepSrcPos(
        moveKind: MacroMoveType,
        destPos: BlockPos,
        playerFeetPos: BlockPos,
    ): BlockPos = when (moveKind) {
        MacroMoveType.PILLAR -> destPos.below()
        MacroMoveType.DOWNWARD -> destPos.above()
        else -> playerFeetPos
    }

    internal fun shouldActivateVerticalStep(
        playerX: Double,
        playerY: Double,
        playerZ: Double,
        srcPos: BlockPos,
    ): Boolean {
        val horiz = hypot((srcPos.x + 0.5) - playerX, (srcPos.z + 0.5) - playerZ)
        val dy = abs(playerY - srcPos.y)
        return horiz <= VERTICAL_STEP_ACTIVATE_HORIZ && dy <= VERTICAL_STEP_ACTIVATE_VERT
    }

    internal fun shouldActivateHorizontalStep(
        playerX: Double,
        playerY: Double,
        playerZ: Double,
        nextWp: PlannedMacroWaypoint,
    ): Boolean {
        val horiz = hypot((nextWp.x + 0.5) - playerX, (nextWp.z + 0.5) - playerZ)
        val dy = abs(playerY - nextWp.y)
        return horiz <= HORIZ_STEP_ACTIVATE_HORIZ && dy <= HORIZ_STEP_ACTIVATE_VERT
    }

    private fun advanceWaypointsAndStep(ctx: Long, level: ClientLevel, player: LocalPlayer) {
        val plan = currentPlan ?: return
        val wps = plan.waypoints
        if (wps.isEmpty()) return

        while (currentWaypointIndex < wps.lastIndex) {
            val wp = wps[currentWaypointIndex]
            val horiz = hypot((wp.x + 0.5) - player.x, (wp.z + 0.5) - player.z)
            val dy = abs(wp.y - player.y)
            if (horiz <= WAYPOINT_ADVANCE_HORIZ && dy <= 1.25 && wp.toBreak.isEmpty() && wp.placePos == null) {
                currentWaypointIndex++
            } else {
                break
            }
        }

        val st = standaloneTarget
        if (st != null &&
            canSatisfyGoalWithSupport(player.onGround(), player.isInWater, player.onClimbable()) &&
            isGoalSatisfied(st, player)
        ) {
            standaloneTarget = null
            standaloneNoRouteTicks = 0
            activeTarget = null
            clearActivePlan()
            TungstenBaritoneInterceptor.completeGotoGoal()
            return
        }

        if (activeStep != null) return
        val nextWp = wps.getOrNull(currentWaypointIndex) ?: return
        if (nextWp.toBreak.isEmpty() && nextWp.placePos == null) return

        val destPos = BlockPos(nextWp.x, nextWp.y, nextWp.z)
        val playerFeetPos = BlockPos(player.blockX, GroundPlanPolicy.plannerFeetY(player.y), player.blockZ)
        val srcPos = resolveStepSrcPos(nextWp.moveKind, destPos, playerFeetPos)
        val isVerticalStep = nextWp.moveKind == MacroMoveType.PILLAR || nextWp.moveKind == MacroMoveType.DOWNWARD
        if (isVerticalStep) {
            if (!shouldActivateVerticalStep(player.x, player.y, player.z, srcPos)) return
        } else {
            if (!shouldActivateHorizontalStep(player.x, player.y, player.z, nextWp)) return
        }

        val stepBreakPositions = collectStepBreakPositions(nextWp, srcPos, destPos)
        val (totalBreakTicks, maxSingleBreakTicks) = estimateStepBreakTicks(level, player, stepBreakPositions)
        val maxStepTicks = computeStepTimeoutTicks(totalBreakTicks, hasPlace = nextWp.placePos != null)
        val maxBreakPerBlock = computeBlockBreakLimitTicks(maxSingleBreakTicks)
        val refusePlaceCb: (BlockPos, Long) -> Unit = { pos, durMs ->
            TungstenNative.refusePlace(ctx, pos.x, pos.y, pos.z, durMs)
        }
        val refuseBreakCb: (BlockPos, Long) -> Unit = { pos, durMs ->
            refuseBreakBlock(ctx, pos, durMs)
        }
        val breakRefusedCheck: (BlockPos) -> Boolean = { pos -> breakRefusals.isRefused(pos) }

        activeStep = when (nextWp.moveKind) {
            MacroMoveType.PILLAR -> BlockMovementStep.PillarUp(
                src = srcPos,
                dest = destPos,
                toBreak = nextWp.toBreak,
                onRefusePlace = refusePlaceCb,
                maxStepTicks = maxStepTicks,
                maxBreakTicksPerBlock = maxBreakPerBlock,
                isBreakRefused = breakRefusedCheck,
                onRefuseBreak = refuseBreakCb,
            )
            MacroMoveType.DOWNWARD -> BlockMovementStep.DigDownward(
                src = srcPos,
                dest = destPos,
                maxStepTicks = maxStepTicks,
                maxBreakTicksPerBlock = maxBreakPerBlock,
                isBreakRefused = breakRefusedCheck,
                onRefuseBreak = refuseBreakCb,
            )
            else -> BlockMovementStep.TraverseBreakPlace(
                src = srcPos,
                dest = destPos,
                toBreak = nextWp.toBreak,
                placeTarget = nextWp.placePos,
                onRefusePlace = refusePlaceCb,
                maxStepTicks = maxStepTicks,
                maxBreakTicksPerBlock = maxBreakPerBlock,
                isBreakRefused = breakRefusedCheck,
                onRefuseBreak = refuseBreakCb,
            )
        }
        stepPlan = plan
        TungstenNative.resetMppi(ctx)
    }

    private fun collectStepBreakPositions(
        wp: PlannedMacroWaypoint,
        srcPos: BlockPos,
        destPos: BlockPos,
    ): List<BlockPos> = when (wp.moveKind) {
        MacroMoveType.PILLAR -> wp.toBreak + listOf(srcPos, srcPos.above(1), srcPos.above(2))
        MacroMoveType.DOWNWARD -> wp.toBreak + destPos
        else -> wp.toBreak
    }

    private fun estimateStepBreakTicks(
        level: ClientLevel,
        player: LocalPlayer,
        positions: List<BlockPos>,
    ): Pair<Float, Float> {
        if (positions.isEmpty()) return 0f to 0f
        val profile = buildMiningToolProfile(level, player)
        val helmet = player.getItemBySlot(EquipmentSlot.HEAD)
        val hasAquaAffinity = enchantmentLevel(level, helmet, Enchantments.AQUA_AFFINITY) > 0
        val inWaterPenalty = player.isUnderWater && !hasAquaAffinity
        var total = 0f
        var maxSingle = 0f
        for (pos in positions) {
            val state = level.getBlockState(pos)
            if (state.isAir) continue
            val t = estimateBestBreakTicksForProfile(
                state = state,
                profile = profile,
                inWaterWithoutAquaAffinity = inWaterPenalty,
                offGround = false,
            )
            if (t.isFinite()) {
                total += t
                if (t > maxSingle) maxSingle = t
            }
        }
        return total to maxSingle
    }

    private fun buildMiningToolProfile(level: ClientLevel, player: LocalPlayer): MiningToolProfile {
        val tools = HashSet<MiningToolEntry>(4)
        for (slot in 0..8) {
            val stack = player.inventory.getItem(slot)
            if (stack.isEmpty) continue
            if (stack.get(DataComponents.TOOL) != null) {
                val eff = enchantmentLevel(level, stack, Enchantments.EFFICIENCY)
                tools.add(MiningToolEntry(stack.item, eff))
            }
        }
        val hasteAmp = if (MobEffectUtil.hasDigSpeed(player)) MobEffectUtil.getDigSpeedAmplification(player) else -1
        val fatigueAmp = player.getEffect(MobEffects.MINING_FATIGUE)?.amplifier ?: -1
        return MiningToolProfile(tools = tools, hasteAmp = hasteAmp, miningFatigueAmp = fatigueAmp)
    }

    private fun enchantmentLevel(
        level: ClientLevel,
        stack: net.minecraft.world.item.ItemStack,
        key: net.minecraft.resources.ResourceKey<net.minecraft.world.item.enchantment.Enchantment>,
    ): Int = runCatching {
        val reg = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
        val holder = reg.getOrThrow(key)
        EnchantmentHelper.getItemEnchantmentLevel(holder, stack)
    }.getOrDefault(0)

    private fun isSegmentLethal(
        level: ClientLevel,
        src: BlockPos,
        dest: BlockPos,
        pendingPlaceSupport: BlockPos? = null,
    ): Boolean = evaluateSegmentLethality(
        src = src,
        dest = dest,
        minWorldY = level.minY,
        pendingPlaceSupport = pendingPlaceSupport,
        lookupProps = { pos -> TungstenWorldSync.archetypes.propsOf(level.getBlockState(pos)) },
    )

    /**
     * Mirrors native `RouteHazards::segmentLethal` (`RouteHazards.hpp:157-203` / Baritone `PathExecutor.java:196-210`):
     * checks feet/head (`y .. y + 1`) and traces each column down up to 32 blocks until water, solid collision support,
     * or an in-progress [pendingPlaceSupport] bridge block, catching deep open lava drops and powder snow without
     * falsely aborting sneak-backplace lava bridges or `y + 2` ceilings.
     */
    internal fun evaluateSegmentLethality(
        src: BlockPos,
        dest: BlockPos,
        minWorldY: Int,
        pendingPlaceSupport: BlockPos?,
        lookupProps: (BlockPos) -> VoxelArchetypeProfile,
    ): Boolean {
        if (src.x == dest.x && src.z == dest.z) {
            if (isColumnLethal(
                    x = dest.x,
                    feetY = dest.y,
                    z = dest.z,
                    minWorldY = minWorldY,
                    pendingPlaceSupport = pendingPlaceSupport,
                    lookupProps = lookupProps,
                )
            ) {
                return true
            }
            if (dest.y > src.y) {
                if ((lookupProps(dest.above()).flags and VoxelFlags.HAZARD_LETHAL) != 0) return true
                if ((lookupProps(src.above(2)).flags and VoxelFlags.HAZARD_LETHAL) != 0) return true
            }
            return false
        }

        val ax = src.x + 0.5
        val ay = src.y.toDouble()
        val az = src.z + 0.5
        val bx = dest.x + 0.5
        val by = dest.y.toDouble()
        val bz = dest.z + 0.5
        val dx = bx - ax
        val dz = bz - az
        val len = hypot(dx, dz)
        val steps = kotlin.math.ceil(len / 0.3).toInt().coerceAtLeast(1)
        val minFeetY = kotlin.math.floor(minOf(ay, by) + 0.01).toInt()

        var px = kotlin.math.floor(ax).toInt()
        var pz = kotlin.math.floor(az).toInt()
        for (i in 1..steps) {
            val t = i.toDouble() / steps.toDouble()
            val x = kotlin.math.floor(ax + dx * t).toInt()
            val z = kotlin.math.floor(az + dz * t).toInt()
            val y = maxOf(minFeetY, kotlin.math.floor(ay + (by - ay) * t + 0.01).toInt())
            if (x == px && z == pz) continue
            if (isColumnLethal(x, y, z, minWorldY, pendingPlaceSupport, lookupProps)) return true
            if (x != px && z != pz) {
                if (isColumnLethal(x, y, pz, minWorldY, pendingPlaceSupport, lookupProps)) return true
                if (isColumnLethal(px, y, z, minWorldY, pendingPlaceSupport, lookupProps)) return true
            }
            px = x
            pz = z
        }
        return false
    }

    private fun isColumnLethal(
        x: Int,
        feetY: Int,
        z: Int,
        minWorldY: Int,
        pendingPlaceSupport: BlockPos?,
        lookupProps: (BlockPos) -> VoxelArchetypeProfile,
    ): Boolean {
        if ((lookupProps(BlockPos(x, feetY, z)).flags and VoxelFlags.HAZARD_LETHAL) != 0) return true
        if ((lookupProps(BlockPos(x, feetY + 1, z)).flags and VoxelFlags.HAZARD_LETHAL) != 0) return true
        val bottom = maxOf(minWorldY, feetY - 32)
        for (cy in (feetY - 1) downTo bottom) {
            if (pendingPlaceSupport != null &&
                pendingPlaceSupport.x == x &&
                pendingPlaceSupport.y == cy &&
                pendingPlaceSupport.z == z
            ) {
                return false
            }
            val props = lookupProps(BlockPos(x, cy, z))
            if ((props.flags and (VoxelFlags.HAZARD_LETHAL or VoxelFlags.POWDER_SNOW)) != 0) return true
            if ((props.flags and VoxelFlags.WATER) != 0 || hasCollisionSupport(props)) return false
        }
        return false
    }

    private fun hasCollisionSupport(props: VoxelArchetypeProfile): Boolean =
        props.shapeKind != VoxelShapeKind.EMPTY &&
            props.shapeKind != VoxelShapeKind.TRAPDOOR_OPEN &&
            props.shapeKind != VoxelShapeKind.LADDER

    private fun lookAnglesTo(
        player: LocalPlayer,
        tx: Double,
        ty: Double,
        tz: Double,
        fallbackYaw: Float = player.yRot,
    ): Pair<Float, Float> {
        val dx = tx - player.x
        val dy = ty - player.eyeY
        val dz = tz - player.z
        val rawHoriz = hypot(dx, dz)
        val horiz = rawHoriz.coerceAtLeast(1e-4)
        val pitch = Math.toDegrees(-atan2(dy, horiz)).toFloat().coerceIn(-89f, 89f)
        // Looking nearly straight up/down has degenerate yaw; keep current yaw to avoid apex flicker
        val yaw = if (rawHoriz < 0.25 && abs(pitch) > 75.0f) {
            fallbackYaw
        } else {
            Math.toDegrees(atan2(-dx, dz)).toFloat()
        }
        return yaw to pitch
    }

    private fun findSupportFace(
        level: ClientLevel,
        target: BlockPos,
        player: LocalPlayer,
        step: BlockMovementStep,
    ): SupportFaceCandidate? {
        val eye = player.eyePosition
        return selectSupportFace(
            target = target,
            eye = eye,
            preferredSupportPos = step.src.below(),
            preferTopFace = step is BlockMovementStep.PillarUp,
            canPlaceAgainst = { pos ->
                val props = TungstenWorldSync.archetypes.propsOf(level.getBlockState(pos))
                props.shapeKind != VoxelShapeKind.EMPTY &&
                    (props.flags and VoxelFlags.CAN_PLACE_AGAINST) != 0 &&
                    (props.flags and (VoxelFlags.WATER or VoxelFlags.LAVA)) == 0
            },
            hasLineOfSight = { hitVec, neighbor, face ->
                val clip = level.clip(ClipContext(eye, hitVec, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
                clip.type == HitResult.Type.BLOCK && clip.blockPos == neighbor && clip.direction == face
            },
        )
    }

    internal fun isClosedHandOpenable(state: BlockState): Boolean {
        val block = state.block
        return when (block) {
            is DoorBlock -> !state.getValue(DoorBlock.OPEN) && block.type().canOpenByHand()
            is FenceGateBlock -> !state.getValue(FenceGateBlock.OPEN)
            is TrapDoorBlock -> !state.getValue(TrapDoorBlock.OPEN) && block !== Blocks.IRON_TRAPDOOR
            else -> false
        }
    }

    internal fun isOpenHandOpenable(state: BlockState): Boolean {
        val block = state.block
        return when (block) {
            is DoorBlock -> state.getValue(DoorBlock.OPEN) && block.type().canOpenByHand()
            is FenceGateBlock -> state.getValue(FenceGateBlock.OPEN)
            is TrapDoorBlock -> state.getValue(TrapDoorBlock.OPEN) && block !== Blocks.IRON_TRAPDOOR
            else -> false
        }
    }

    internal fun canonicalDoorPos(pos: BlockPos, state: BlockState): BlockPos =
        if (state.block is DoorBlock && state.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER) {
            pos.below()
        } else {
            pos
        }

    internal fun doesHitMatchOpenable(
        hitPos: BlockPos,
        hitState: BlockState,
        targetPos: BlockPos,
        canonicalTargetPos: BlockPos,
    ): Boolean = hitPos == targetPos ||
        hitPos == canonicalTargetPos ||
        canonicalDoorPos(hitPos, hitState) == canonicalTargetPos

    internal fun shouldOpenDoorWithCooldown(cooldownUntilTick: Int?, currentTick: Int): Boolean =
        cooldownUntilTick == null || currentTick >= cooldownUntilTick

    internal fun shouldAttemptDoorAutoOpen(lockYaw: Boolean, isSettling: Boolean, isShiftKeyDown: Boolean): Boolean =
        !lockYaw && !isSettling && !isShiftKeyDown

    private fun isVisibleClosedOpenable(
        level: ClientLevel,
        player: LocalPlayer,
        eye: Vec3,
        pos: BlockPos,
        state: BlockState,
    ): BlockPos? {
        if (isOpenHandOpenable(state)) {
            openRefusals.clearPos(canonicalDoorPos(pos, state))
            return null
        }
        if (!isClosedHandOpenable(state)) return null
        val canonical = canonicalDoorPos(pos, state)
        if (openRefusals.isRefused(canonical)) return null
        val aimPoint = blockOutlineCenter(level, pos, state)
        if (eye.distanceToSqr(aimPoint) > DOOR_OPEN_REACH_SQ) return null
        val losHit = level.clip(ClipContext(eye, aimPoint, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
        val hitsDoor = losHit.type == HitResult.Type.BLOCK &&
            doesHitMatchOpenable(losHit.blockPos, level.getBlockState(losHit.blockPos), pos, canonical)
        return if (hitsDoor) canonical else null
    }

    private fun tryAutoOpenDoorOrGate(
        level: ClientLevel,
        player: LocalPlayer,
        lockYaw: Boolean,
    ): Pair<Float, Float>? {
        val isSettling = TungstenExecutor.isAntiCheatSettling()
        if (!shouldAttemptDoorAutoOpen(lockYaw, isSettling, player.isShiftKeyDown)) return null
        val candidates = ArrayList<BlockPos>(12)
        val wps = currentPlan?.waypoints
        if (!wps.isNullOrEmpty()) {
            val from = (currentWaypointIndex - 1).coerceIn(0, wps.lastIndex)
            val to = minOf(wps.lastIndex, currentWaypointIndex + 2)
            for (i in from..to) {
                val wp = wps[i]
                candidates.add(BlockPos(wp.x, wp.y, wp.z))
                candidates.add(BlockPos(wp.x, wp.y + 1, wp.z))
            }
        }
        val feetY = GroundPlanPolicy.plannerFeetY(player.y)
        candidates.add(BlockPos(player.blockX, feetY, player.blockZ))
        val yawRad = Math.toRadians(RotationManager.movementYaw.toDouble())
        val fwdX = -sin(yawRad)
        val fwdZ = cos(yawRad)
        for (dist in 1..2) {
            val bx = floor(player.x + fwdX * dist).toInt()
            val bz = floor(player.z + fwdZ * dist).toInt()
            candidates.add(BlockPos(bx, feetY, bz))
            candidates.add(BlockPos(bx, feetY + 1, bz))
        }

        val curRot = RotationManager.currentRotation
        val curYaw = curRot?.yaw ?: player.yRot
        val curPitch = curRot?.pitch ?: player.xRot
        val serverRot = RotationManager.serverRotation
        val checkServerRot = curRot != null || TungstenExecutor.isAntiCheatAdaptEnabled()
        val eye = player.eyePosition

        for (pos in candidates) {
            val state = level.getBlockState(pos)
            val canonical = isVisibleClosedOpenable(
                level = level,
                player = player,
                eye = eye,
                pos = pos,
                state = state,
            ) ?: continue
            return interactOpenableTarget(
                level = level,
                player = player,
                pos = pos,
                canonical = canonical,
                state = state,
                curYaw = curYaw,
                curPitch = curPitch,
                serverYaw = serverRot.yaw,
                serverPitch = serverRot.pitch,
                checkServerRot = checkServerRot,
                isSettling = false,
            )
        }
        return null
    }

    private fun interactOpenableTarget(
        level: ClientLevel,
        player: LocalPlayer,
        pos: BlockPos,
        canonical: BlockPos,
        state: BlockState,
        curYaw: Float,
        curPitch: Float,
        serverYaw: Float,
        serverPitch: Float,
        checkServerRot: Boolean,
        isSettling: Boolean,
    ): Pair<Float, Float>? {
        val eye = player.eyePosition
        val aimPoint = blockOutlineCenter(level, pos, state)
        val (aimYaw, aimPitch) = lookAnglesTo(
            player = player,
            tx = aimPoint.x,
            ty = aimPoint.y,
            tz = aimPoint.z,
            fallbackYaw = curYaw,
        )
        if (isSettling || eye.distanceToSqr(aimPoint) > MAX_INTERACT_REACH * MAX_INTERACT_REACH) {
            return aimYaw to aimPitch
        }
        val aligned = isClickRotationAligned(
            curYaw = curYaw,
            curPitch = curPitch,
            serverYaw = serverYaw,
            serverPitch = serverPitch,
            targetYaw = aimYaw,
            targetPitch = aimPitch,
            checkServerRotation = checkServerRot,
        )
        if (!aligned) {
            return aimYaw to aimPitch
        }
        val hit = raycastBlock(
            level = level,
            player = player,
            yaw = curYaw,
            pitch = curPitch,
            maxReach = MAX_INTERACT_REACH,
        )
        if (hit.type != HitResult.Type.BLOCK ||
            !doesHitMatchOpenable(hit.blockPos, level.getBlockState(hit.blockPos), pos, canonical)
        ) {
            return aimYaw to aimPitch
        }
        when (openRefusals.recordAttempt(canonical, ticks)) {
            OpenAttemptOutcome.CLICK_ALLOWED -> {
                val clickHit = BlockHitResult(hit.location, hit.direction, hit.blockPos, false)
                mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, clickHit)
                player.swing(InteractionHand.MAIN_HAND)
                return aimYaw to aimPitch
            }
            OpenAttemptOutcome.ON_COOLDOWN -> return aimYaw to aimPitch
            OpenAttemptOutcome.REFUSED -> {
                invalidatePlanForDanger()
                return null
            }
        }
    }

    private fun selectBestToolFor(level: ClientLevel, player: LocalPlayer, state: BlockState) {
        val hardness = state.getDestroySpeed(level, BlockPos.ZERO)
        val requiresCorrect = state.requiresCorrectToolForDrops()
        var bestSlot = player.inventory.selectedSlot
        var bestTicks = Float.POSITIVE_INFINITY
        for (slot in 0..8) {
            val stack = player.inventory.getItem(slot)
            val eff = enchantmentLevel(level, stack, Enchantments.EFFICIENCY)
            val est = estimateVanillaBreakTicks(
                hardness = if (hardness > 0f) hardness else 1.0f,
                requiresCorrectTool = requiresCorrect,
                toolSpeed = stack.getDestroySpeed(state),
                isCorrectTool = stack.isCorrectToolForDrops(state),
                efficiencyLevel = eff,
            )
            if (est < bestTicks) {
                bestTicks = est
                bestSlot = slot
            }
        }
        player.inventory.selectedSlot = bestSlot
    }

    private fun selectThrowawayHotbar(player: LocalPlayer): Boolean {
        val level = mc.level ?: return false
        val configured = throwawayConfig()
        val cur = player.inventory.getItem(player.inventory.selectedSlot)
        if (!cur.isEmpty && ThrowawayBlocks.isThrowaway(cur.item, configured, level)) return true
        for (slot in 0..8) {
            val st = player.inventory.getItem(slot)
            if (!st.isEmpty && ThrowawayBlocks.isThrowaway(st.item, configured, level)) {
                player.inventory.selectedSlot = slot
                return true
            }
        }
        return false
    }

    private fun buildGroundCorridor(
        level: ClientLevel,
        player: LocalPlayer,
        target: InterceptedBaritoneTarget,
    ): FloatArray {
        val plan = currentPlan
        val wps = plan?.waypoints.orEmpty()
        if (wps.isEmpty()) {
            val horiz = hypot((target.x + 0.5) - player.x, (target.z + 0.5) - player.z)
            val vert = kotlin.math.abs(target.y - player.y)
            val lethal = isSegmentLethal(level, player.blockPosition(), BlockPos(target.x, target.y, target.z))
            if (!shouldAllowDirectUnplannedStep(horiz, vert, lethal)) {
                return FloatArray(0)
            }
            return floatArrayOf(
                player.x.toFloat(),
                player.y.toFloat(),
                player.z.toFloat(),
                target.x + 0.5f,
                target.y.toFloat(),
                target.z + 0.5f,
            )
        }
        return sliceGroundCorridor(wps, currentWaypointIndex, CORRIDOR_WAYPOINT_LIMIT)
    }

    internal fun sliceGroundCorridor(
        wps: List<PlannedMacroWaypoint>,
        currentWaypointIndex: Int,
        limit: Int = CORRIDOR_WAYPOINT_LIMIT,
    ): FloatArray {
        if (wps.isEmpty()) return FloatArray(0)
        // Retain (currentWaypointIndex - 1) so the active takeoff->landing segment stays in the ribbon!
        val start = (currentWaypointIndex - 1).coerceIn(0, wps.lastIndex)
        val count = minOf(wps.size - start, limit)
        val arr = FloatArray(count * 3)
        for (i in 0 until count) {
            val wp = wps[start + i]
            arr[i * 3 + 0] = wp.x + 0.5f
            arr[i * 3 + 1] = wp.y.toFloat()
            arr[i * 3 + 2] = wp.z + 0.5f
        }
        return arr
    }

    private fun findClosestWaypoint(wps: List<PlannedMacroWaypoint>, player: LocalPlayer): Int {
        var bestIdx = 0
        var bestDist = Double.MAX_VALUE
        val scan = minOf(wps.size, 8)
        for (i in 0 until scan) {
            val wp = wps[i]
            val dx = (wp.x + 0.5) - player.x
            val dy = wp.y - player.y
            val dz = (wp.z + 0.5) - player.z
            val d = dx * dx + dy * dy + dz * dz
            if (d < bestDist) {
                bestDist = d
                bestIdx = i
            }
        }
        return if (bestIdx < wps.lastIndex && bestDist < 0.45) bestIdx + 1 else bestIdx
    }

    private fun snapshotPlayer(
        level: ClientLevel,
        player: LocalPlayer,
        effectiveYaw: Float,
        effectivePitch: Float,
    ): PlayerPhysicsSnapshot {
        val rawSpeedAmp = player.getEffect(MobEffects.SPEED)?.amplifier ?: -1
        val slownessAmp = player.getEffect(MobEffects.SLOWNESS)?.amplifier ?: -1
        val jumpAmp = player.getEffect(MobEffects.JUMP_BOOST)?.amplifier ?: -1
        val boots = player.getItemBySlot(EquipmentSlot.FEET)
        val leggings = player.getItemBySlot(EquipmentSlot.LEGS)
        val depthStrider = enchantmentLevel(level, boots, Enchantments.DEPTH_STRIDER)
        val soulSpeedFromEnchant = enchantmentLevel(level, boots, Enchantments.SOUL_SPEED)
        val soulSpeed = if (soulSpeedFromEnchant > 0) {
            soulSpeedFromEnchant.coerceIn(0, 3)
        } else {
            (player.getAttributeValue(Attributes.MOVEMENT_EFFICIENCY) * 3.0).roundToInt().coerceIn(0, 3)
        }
        val swiftSneakFromEnchant = enchantmentLevel(level, leggings, Enchantments.SWIFT_SNEAK)
        val swiftSneak = if (swiftSneakFromEnchant > 0) {
            swiftSneakFromEnchant.coerceIn(0, 3)
        } else {
            ((player.getAttributeValue(Attributes.SNEAKING_SPEED) - 0.3) / 0.15).roundToInt().coerceIn(0, 3)
        }
        val poseId = when {
            player.hasPose(Pose.SWIMMING) -> 2
            player.hasPose(Pose.CROUCHING) -> 1
            else -> 0
        }
        return PlayerPhysicsSnapshot(
            x = player.x.toFloat(),
            y = player.y.toFloat(),
            z = player.z.toFloat(),
            vx = player.deltaMovement.x.toFloat(),
            vy = player.deltaMovement.y.toFloat(),
            vz = player.deltaMovement.z.toFloat(),
            yaw = effectiveYaw,
            pitch = effectivePitch,
            fallDistance = player.fallDistance.toFloat(),
            onGround = player.onGround(),
            sprinting = player.isSprinting,
            sneaking = player.isShiftKeyDown,
            touchingWater = player.isInWater,
            submergedWater = player.isUnderWater,
            swimming = player.isSwimming,
            touchedLava = player.isInLava,
            horizCollision = player.horizontalCollision,
            pose = poseId,
            jumpCooldown = player.noJumpDelay.coerceIn(0, 255),
            hurtTicks = player.hurtTime,
            speedAmp = rawSpeedAmp,
            jumpBoostAmp = jumpAmp,
            depthStrider = depthStrider,
            hasLeatherBoots = boots.`is`(Items.LEATHER_BOOTS),
            climbing = player.onClimbable(),
            slowFalling = player.hasEffect(MobEffects.SLOW_FALLING),
            gliding = player.isFallFlying,
            levitationAmp = player.getEffect(MobEffects.LEVITATION)?.amplifier ?: -1,
            eyeHeight = player.eyeHeight,
            slownessAmp = slownessAmp,
            swiftSneak = swiftSneak,
            dolphinsGrace = player.hasEffect(MobEffects.DOLPHINS_GRACE),
            usingItem = player.isUsingItem,
            stuckFlags = WorldScenePacker.stuckFlagsOf(player),
            soulSpeed = soulSpeed,
        )
    }

    internal fun isCombatModuleActing(
        moduleName: String,
        threatsNear: Boolean,
        holeSnapActive: Boolean,
        killAuraHasTarget: Boolean,
    ): Boolean = when (moduleBaseName(moduleName)) {
        "holesnap" -> holeSnapActive
        "killaura" -> killAuraHasTarget || threatsNear
        "killauralegit", "multiaura", "tpaura",
        "bowaimbot", "aimassist", "bowpop",
        "crystalaura", "anchoraura", "bedaura",
        "autoanchor", "thundercrystal", "pistonaura",
        -> threatsNear
        else -> true
    }

    private fun collectActiveCombatModules(): List<String> {
        val active = ArrayList<String>(4)
        val threatsNear = SmartContext.nearbyThreats > 0
        val holeSnapActive = ModuleHoleSnap.targetHole != null
        val killAuraHasTarget = KillAuraTargetTracker.target != null
        for (mod in ModuleManager) {
            if (!mod.enabled) continue
            if (isCombatModuleActing(mod.name, threatsNear, holeSnapActive, killAuraHasTarget)) {
                active.add(mod.name)
            }
        }
        return active
    }

    private fun isGoalSatisfied(target: InterceptedBaritoneTarget, player: LocalPlayer): Boolean =
        isGoalSatisfiedAt(
            target = target,
            px = player.x,
            py = player.y,
            pz = player.z,
            vx = player.deltaMovement.x,
            vz = player.deltaMovement.z,
        )

    internal fun isGoalReached(
        target: InterceptedBaritoneTarget,
        px: Double,
        py: Double,
        pz: Double,
        vx: Double,
        vz: Double,
        onGround: Boolean,
        inWater: Boolean,
        onClimbable: Boolean,
    ): Boolean = canSatisfyGoalWithSupport(onGround, inWater, onClimbable) &&
        isGoalSatisfiedAt(target = target, px = px, py = py, pz = pz, vx = vx, vz = vz)

    internal fun isGoalSatisfiedAt(
        target: InterceptedBaritoneTarget,
        px: Double,
        py: Double,
        pz: Double,
        vx: Double,
        vz: Double,
    ): Boolean {
        val stopX = px + vx * 1.25
        val stopZ = pz + vz * 1.25
        val cx = target.x + 0.5
        val cz = target.z + 0.5
        val insideBullseye = floor(px).toInt() == target.x && floor(pz).toInt() == target.z &&
            floor(stopX).toInt() == target.x && floor(stopZ).toInt() == target.z &&
            hypot(cx - px, cz - pz) <= GOAL_ARRIVAL_HORIZ &&
            hypot(cx - stopX, cz - stopZ) <= GOAL_ARRIVAL_HORIZ
        return when (target.kind) {
            MacroGoalKind.EXACT_BLOCK -> insideBullseye && kotlin.math.abs(py - target.y) <= 0.65
            MacroGoalKind.XZ_COLUMN -> insideBullseye
            MacroGoalKind.Y_LEVEL -> kotlin.math.abs(py - target.y) <= 0.65
            MacroGoalKind.NEAR_RADIUS -> {
                val dx = cx - px
                val dy = target.y - py
                val dz = cz - pz
                sqrt(dx * dx + dy * dy + dz * dz) <= target.radius.coerceAtLeast(1)
            }
        }
    }

    private fun nearestBoatWaypointIndex(x: Double, z: Double, waypoints: List<PathPoint>): Int {
        var bestIdx = 0
        var bestDistSq = Double.MAX_VALUE
        for (i in waypoints.indices) {
            val wp = waypoints[i]
            val dx = (wp.x + 0.5) - x
            val dz = (wp.z + 0.5) - z
            val dSq = dx * dx + dz * dz
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun isPlayerEatingFood(player: LocalPlayer): Boolean {
        if (!player.isUsingItem) return false
        val stack = player.useItem
        return !stack.isEmpty && stack.get(DataComponents.FOOD) != null
    }

    private fun throwawayConfig(): Set<String>? =
        ThrowawayBlocks.parseConfigured(BaritoneService.getSetting("acceptableThrowawayItems"))

    private fun hotbarStacks(player: LocalPlayer): List<Pair<Item, Int>> = (0..8).mapNotNull { slot ->
        player.inventory.getItem(slot).takeUnless { it.isEmpty }?.let { it.item to it.count }
    }

    private fun updateRateTelemetry(ctx: Long) {
        val nowMs = System.currentTimeMillis()
        if (lastRateSampleMs == 0L) {
            lastRateSampleMs = nowMs
            lastTotalSimTicks = TungstenNative.telemetry(ctx).totalSimTicks
            return
        }
        val elapsedMs = nowMs - lastRateSampleMs
        if (elapsedMs >= 500L) {
            val curTotal = TungstenNative.telemetry(ctx).totalSimTicks
            val deltaTicks = (curTotal - lastTotalSimTicks).coerceAtLeast(0L)
            simulatedTicksPerSecond = (deltaTicks * 1000L) / elapsedMs
            rolloutsPerSecond = ((rolloutsInWindow * 1000L) / elapsedMs).toInt()
            lastTotalSimTicks = curTotal
            rolloutsInWindow = 0
            lastRateSampleMs = nowMs
        }
    }
}
