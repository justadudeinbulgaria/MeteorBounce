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
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraTargetTracker
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleOverrides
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
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.moduleBaseName
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.Registries
import net.minecraft.world.InteractionHand
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.Pose
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.item.enchantment.EnchantmentHelper
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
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
    private var explicitStopTick = -100
    private var vehicleHandoffTarget: InterceptedBaritoneTarget? = null
    private val initialBackoff = InitialPlanBackoff()
    private val planProgress = PlanProgress()

    /** The plan [activeStep] was built from; a completed step only advances that plan */
    private var stepPlan: MacroPlanData? = null

    /** Plugged in by `AutomationRenderThrottle` / `TungstenComputeGovernor` (Task 8). */
    @Volatile
    var computeBudgetProvider: () -> RuntimeComputeSlice = { RuntimeComputeSlice() }

    /** What combat did to the ground movement on the last engine tick (read by Cruise). */
    @Volatile
    internal var lastCombatMode: CombatArbitrationMode = CombatArbitrationMode.NONE
        private set

    /** True whenever an automation task (ground/parkour, BoatPilot, or ElytraPilot) is actively running. */
    val isActive: Boolean
        get() {
            if (!runCatching { ModuleBaritone.enabled }.getOrDefault(false)) return false
            return ownsGroundMovement ||
                activeTarget?.stationaryInteraction == true ||
                BoatPilot.active ||
                ElytraPilot.active
        }

    /** True while `TungstenEngine` owns ground/parkour/swim movement (excluding stationary build/farm clicks). */
    val ownsGroundMovement: Boolean
        get() {
            if (!TungstenNative.isAvailable) return false
            if (!runCatching { ModuleBaritone.TungstenSettings.enabled }.getOrDefault(false)) return false
            if (BoatPilot.active || ElytraPilot.active) return false
            val t = standaloneTarget ?: activeTarget ?: return false
            return !t.stationaryInteraction
        }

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

    fun effectiveAllowSprint(): Boolean {
        val base = BaritoneService.getSetting("allowSprint") ?: "true"
        return RuleOverrides.resolveDesired("allowSprint", base).toBooleanStrictOrNull() ?: true
    }

    fun startStandaloneGoal(kind: MacroGoalKind, x: Int, y: Int, z: Int, radius: Int = 0) {
        standaloneTarget = InterceptedBaritoneTarget(
            process = BaritoneProcess.GOTO,
            kind = kind,
            x = x,
            y = y,
            z = z,
            radius = radius,
        )
        currentPlan = null
        activeStep = null
        lastReplanTick = -REPLAN_INTERVAL_TICKS
        initialBackoff.reset()
    }

    fun stopStandalone() {
        standaloneTarget = null
        vehicleHandoffTarget = null
        if (activeTarget == null) {
            clearActivePlan()
        }
    }

    fun onBaritoneStopped() {
        explicitStopTick = ticks
        standaloneTarget = null
        vehicleHandoffTarget = null
        activeTarget = null
        clearActivePlan()
        TungstenExecutor.publishIdleOrYield(
            TickExecutionDecision(
                shouldOverrideInputs = false,
                controller = ActiveController.NONE,
                lockYaw = false,
                triggersRenderThrottle = false,
            ),
        )
        AutomationRenderThrottle.syncLiveState()
    }

    fun onRubberbandReset() {
        val ctx = TungstenWorldSync.nativeCtx
        if (ctx != 0L) {
            TungstenNative.resetMppi(ctx)
        }
        activeStep = null
        currentPlan = null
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

    fun activeModeLabel(): String = when {
        ElytraPilot.active -> "ELYTRA_MPPI"
        BoatPilot.active -> "BOAT_MPPI"
        activeTarget?.stationaryInteraction == true -> "BARITONE_INTERACT"
        activeStep != null -> "BLOCK_MOVEMENT"
        ownsGroundMovement -> initialBackoff.statusLabel.takeIf { currentPlan == null } ?: "PLAYER_MPPI"
        TungstenExecutor.lastDecision.shouldOverrideInputs -> "IDLE_DODGE"
        else -> "IDLE"
    }

    internal fun resetForTest() {
        standaloneTarget = null
        vehicleHandoffTarget = null
        activeTarget = null
        clearActivePlan()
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
        initialBackoff.reset()
        lastMppiDecision = null
        val ctx = TungstenWorldSync.nativeCtx
        if (ctx != 0L) {
            TungstenNative.resetMppi(ctx)
        }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        lastSyncedChunkKey = Long.MIN_VALUE
        standaloneTarget = null
        vehicleHandoffTarget = null
        activeTarget = null
        clearActivePlan()
        TungstenExecutor.clearOutputs()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(
        priority = (EventPriorityConvention.FIRST_PRIORITY + 10).toShort(),
    ) {
        if (mc.isPaused) return@handler
        ticks++
        val player = mc.player
        val level = mc.level
        if (player == null || level == null || player.isDeadOrDying || !ModuleBaritone.running) {
            activeTarget = null
            clearActivePlan()
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            return@handler
        }
        if (!ModuleBaritone.TungstenSettings.enabled || !TungstenNative.isAvailable) {
            activeTarget = null
            clearActivePlan()
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            return@handler
        }

        val ctx = TungstenWorldSync.ensureContextForLevel(level)
        if (ctx == 0L) return@handler

        val chunkX = player.blockX shr 4
        val chunkZ = player.blockZ shr 4
        val chunkKey = (chunkX.toLong() shl 32) or (chunkZ.toLong() and 0xFFFFFFFFL)
        if (chunkKey != lastSyncedChunkKey) {
            lastSyncedChunkKey = chunkKey
            TungstenWorldSync.syncImmediateNeighborhood(level, chunkX, chunkZ, radiusChunks = 2)
        }

        TungstenWorldSync.syncLiveDangerAndProjectiles(level)
        updateRateTelemetry(ctx)

        // Vehicle pilots push their own inputs while calling stepBoatMppi / stepElytraMppi on this shared ctx
        if (BoatPilot.active || ElytraPilot.active) {
            TungstenBaritoneInterceptor.peekUnderlyingGotoTarget()?.let {
                vehicleHandoffTarget = it
            }
            activeTarget = null
            activeStep = null
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(
                    shouldOverrideInputs = false,
                    controller = ActiveController.NONE,
                    lockYaw = false,
                    triggersRenderThrottle = true,
                ),
            )
            return@handler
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
            if (polled == null || prev == null || polled.x != prev.x || polled.y != prev.y || polled.z != prev.z || polled.kind != prev.kind) {
                currentPlan = null
                currentWaypointIndex = 0
                activeStep = null
                initialBackoff.reset()
            }
        }

        if (polled != null && !polled.stationaryInteraction &&
            (polled.process == BaritoneProcess.GOTO || standaloneTarget != null) &&
            (player.onGround() || player.isInWater) &&
            isGoalSatisfied(polled, player)
        ) {
            standaloneTarget = null
            activeTarget = null
            clearActivePlan()
            TungstenBaritoneInterceptor.completeGotoGoal()
            TungstenExecutor.publishIdleOrYield(
                TickExecutionDecision(false, ActiveController.NONE, false, false),
            )
            return@handler
        }

        val activeCombatModules = collectActiveCombatModules()
        // While cruise has the trip, eating does not stop it
        val isEating = isPlayerEatingFood(player) && !CruiseController.suppressesEatPause
        val combatMode = classifyCombatArbitration(activeCombatModules, isEating)
        lastCombatMode = combatMode
        val incomingArrow = TungstenWorldSync.activeProjectileCount > 0
        if (incomingArrow && ModuleBaritone.TungstenSettings.idleProjectileDodge) {
            TungstenWorldSync.syncImmediateNeighborhood(level, chunkX, chunkZ, radiusChunks = 1)
        }
        val taskActive = polled != null
        val stationaryBuild = polled?.stationaryInteraction == true

        if (taskActive && !stationaryBuild && combatMode != CombatArbitrationMode.FULL_PAUSE && !BaritonePauseArbiter.isPaused) {
            maintainMacroPlan(ctx, level, player, polled)
            advanceWaypointsAndStep(ctx, player)
        }

        val decision = TungstenExecutor.evaluateTickDecision(
            automationTaskActive = activeTarget != null,
            idleProjectileDodge = ModuleBaritone.TungstenSettings.idleProjectileDodge,
            incomingProjectileThreat = incomingArrow,
            hasBlockMovementStep = activeStep != null,
            baritoneStationaryInteraction = stationaryBuild,
            combatMode = combatMode,
            arbiterPaused = BaritonePauseArbiter.isPaused,
        )

        if (!decision.shouldOverrideInputs) {
            TungstenExecutor.publishIdleOrYield(decision)
            return@handler
        }

        when (decision.controller) {
            ActiveController.BLOCK_MOVEMENT_CONTROLLER -> executeBlockMovementTick(level, player, decision)
            ActiveController.MPPI_CONTROLLER -> executeGroundMppiTick(ctx, level, player, activeTarget, activeTarget != null, decision)
            ActiveController.NONE, ActiveController.YIELD_TO_BARITONE_INTERACTION -> {
                TungstenExecutor.publishIdleOrYield(decision)
            }
        }
    }

    private fun executeBlockMovementTick(
        level: ClientLevel,
        player: LocalPlayer,
        decision: TickExecutionDecision,
    ) {
        val step = activeStep
        if (step == null) {
            TungstenExecutor.publishIdleOrYield(decision.copy(shouldOverrideInputs = false))
            return
        }
        val pendingSupport = (step as? BlockMovementStep.TraverseBreakPlace)?.placeTarget
        val sensor = MovementSensor(
            feetX = player.x,
            feetY = player.y,
            feetZ = player.z,
            onGround = player.onGround(),
            crouchingPose = player.hasPose(Pose.CROUCHING),
            segmentLethal = isSegmentLethal(level, step.src, step.dest, pendingSupport),
            lookupProps = { pos -> TungstenWorldSync.archetypes.propsOf(level.getBlockState(pos)) },
        )
        val cmd = step.tick(sensor)
        when (cmd.status) {
            MovementStepStatus.RUNNING -> {
                val aimedCmd = applyBlockInteractionAndAim(level, player, cmd)
                val baseYaw = if (decision.lockYaw) player.yRot else RotationManager.movementYaw
                val basePitch = if (decision.lockYaw) player.xRot else (RotationManager.currentRotation?.pitch ?: player.xRot)
                TungstenExecutor.publishBlockMovementStep(decision, aimedCmd, baseYaw, basePitch)
            }
            MovementStepStatus.COMPLETED -> {
                mc.gameMode?.stopDestroyBlock()
                activeStep = null
                val plan = currentPlan
                currentWaypointIndex = GroundPlanPolicy.indexAfterStepCompleted(
                    samePlan = plan === stepPlan,
                    currentIndex = currentWaypointIndex,
                    planSize = plan?.waypoints?.size ?: 1,
                    closestIndex = plan?.let { findClosestWaypoint(it.waypoints, player) } ?: 0,
                )
                stepPlan = null
                TungstenExecutor.publishIdleOrYield(decision.copy(shouldOverrideInputs = false))
            }
            MovementStepStatus.ABORTED_REPLAN -> {
                mc.gameMode?.stopDestroyBlock()
                activeStep = null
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
        cmd: BlockMovementCommand,
    ): BlockMovementCommand {
        cmd.breakTarget?.let { target ->
            selectBestToolFor(player, level.getBlockState(target))
            val (yaw, pitch) = lookAnglesTo(player, target.x + 0.5, target.y + 0.5, target.z + 0.5)
            mc.gameMode?.continueDestroyBlock(target, Direction.UP)
            player.swing(InteractionHand.MAIN_HAND)
            return cmd.copy(targetYaw = cmd.targetYaw ?: yaw, targetPitch = cmd.targetPitch ?: pitch)
        }
        mc.gameMode?.stopDestroyBlock()
        cmd.placeTarget?.let { target ->
            if (selectThrowawayHotbar(player)) {
                val support = findSupportFace(level, target)
                if (support != null) {
                    val (supportPos, face) = support
                    val hitVec = Vec3.atCenterOf(supportPos).add(
                        face.stepX * 0.5,
                        face.stepY * 0.5,
                        face.stepZ * 0.5,
                    )
                    val (yaw, pitch) = lookAnglesTo(player, hitVec.x, hitVec.y, hitVec.z)
                    val hit = BlockHitResult(hitVec, face, supportPos, false)
                    mc.gameMode?.useItemOn(player, InteractionHand.MAIN_HAND, hit)
                    player.swing(InteractionHand.MAIN_HAND)
                    return cmd.copy(targetYaw = cmd.targetYaw ?: yaw, targetPitch = cmd.targetPitch ?: pitch)
                }
            }
        }
        val dx = (activeStep?.dest?.x ?: player.blockX) + 0.5 - player.x
        val dz = (activeStep?.dest?.z ?: player.blockZ) + 0.5 - player.z
        val walkYaw = if (hypot(dx, dz) > 0.05) Math.toDegrees(atan2(-dx, dz)).toFloat() else player.yRot
        return cmd.copy(targetYaw = cmd.targetYaw ?: walkYaw)
    }

    private fun executeGroundMppiTick(
        ctx: Long,
        level: ClientLevel,
        player: LocalPlayer,
        target: InterceptedBaritoneTarget?,
        taskActive: Boolean,
        decision: TickExecutionDecision,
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
            pitchNoiseDeg = if (snap.swimming) 4.0f else 0.0f,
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
            TungstenExecutor.publishMppiStep(decision, mppi.action, baseYaw, basePitch)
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
        val view = ReplanView(target, currentWaypointIndex, nearPartialEnd, player.x, player.y, player.z, planProgress.stalledTicks(ticks))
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
            allowParkour = effectiveAllowParkour(),
            allowSprint = effectiveAllowSprint(),
            hasThrowaway = throwawayCount > 0,
            throwawayCount = throwawayCount,
            hasWaterBucket = hasHotbarItem(player, Items.WATER_BUCKET),
            hasBoat = BoatItems.hasBoat(player),
            canSwimLava = player.hasEffect(MobEffects.FIRE_RESISTANCE),
        )
    }

    /** A start node the planner can stand on: ground, water or lava (a fire-resistant swim), a ladder or creative flight */
    private fun isPlannerGrounded(player: LocalPlayer): Boolean =
        player.onGround() || player.isInWater || player.isInLava || player.onClimbable() || player.abilities.flying

    private fun advanceWaypointsAndStep(ctx: Long, player: LocalPlayer) {
        val plan = currentPlan ?: return
        val wps = plan.waypoints
        if (wps.isEmpty()) return

        while (currentWaypointIndex < wps.lastIndex) {
            val wp = wps[currentWaypointIndex]
            val horiz = hypot((wp.x + 0.5) - player.x, (wp.z + 0.5) - player.z)
            val dy = kotlin.math.abs(wp.y - player.y)
            if (horiz <= WAYPOINT_ADVANCE_HORIZ && dy <= 1.25 && wp.toBreak.isEmpty() && wp.placePos == null) {
                currentWaypointIndex++
            } else {
                break
            }
        }

        val st = standaloneTarget
        if (st != null && isGoalSatisfied(st, player)) {
            standaloneTarget = null
            activeTarget = null
            clearActivePlan()
            TungstenBaritoneInterceptor.completeGotoGoal()
            return
        }

        if (activeStep != null) return
        val nextWp = wps.getOrNull(currentWaypointIndex) ?: return
        if (nextWp.toBreak.isEmpty() && nextWp.placePos == null) return

        val horizToStep = hypot((nextWp.x + 0.5) - player.x, (nextWp.z + 0.5) - player.z)
        if (horizToStep > 2.2) return

        val srcPos = BlockPos(player.blockX, GroundPlanPolicy.plannerFeetY(player.y), player.blockZ)
        val destPos = BlockPos(nextWp.x, nextWp.y, nextWp.z)
        val refuseCb: (BlockPos, Long) -> Unit = { pos, durMs ->
            TungstenNative.refusePlace(ctx, pos.x, pos.y, pos.z, durMs)
        }

        activeStep = when (nextWp.moveKind) {
            MacroMoveType.PILLAR -> BlockMovementStep.PillarUp(
                src = srcPos,
                dest = destPos,
                onRefusePlace = refuseCb,
            )
            MacroMoveType.DOWNWARD -> BlockMovementStep.DigDownward(
                src = srcPos,
                dest = destPos,
            )
            else -> BlockMovementStep.TraverseBreakPlace(
                src = srcPos,
                dest = destPos,
                toBreak = nextWp.toBreak,
                placeTarget = nextWp.placePos,
                onRefusePlace = refuseCb,
            )
        }
        stepPlan = plan
        TungstenNative.resetMppi(ctx)
    }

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

    private fun lookAnglesTo(player: LocalPlayer, tx: Double, ty: Double, tz: Double): Pair<Float, Float> {
        val dx = tx - player.x
        val dy = ty - player.eyeY
        val dz = tz - player.z
        val horiz = hypot(dx, dz).coerceAtLeast(1e-4)
        val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        val pitch = Math.toDegrees(-atan2(dy, horiz)).toFloat().coerceIn(-89f, 89f)
        return yaw to pitch
    }

    private fun findSupportFace(level: ClientLevel, target: BlockPos): Pair<BlockPos, Direction>? {
        for (dir in Direction.entries) {
            val neighbor = target.relative(dir)
            val props = TungstenWorldSync.archetypes.propsOf(level.getBlockState(neighbor))
            if ((props.flags and VoxelFlags.CAN_PLACE_AGAINST) != 0) {
                return neighbor to dir.opposite
            }
        }
        return null
    }

    private fun selectBestToolFor(player: LocalPlayer, state: net.minecraft.world.level.block.state.BlockState) {
        var bestSlot = player.inventory.selectedSlot
        var bestSpeed = player.inventory.getItem(bestSlot).getDestroySpeed(state)
        for (slot in 0..8) {
            val sp = player.inventory.getItem(slot).getDestroySpeed(state)
            if (sp > bestSpeed) {
                bestSpeed = sp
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
        val speedAmp = player.getEffect(MobEffects.SPEED)?.amplifier ?: -1
        val jumpAmp = player.getEffect(MobEffects.JUMP_BOOST)?.amplifier ?: -1
        val boots = player.getItemBySlot(EquipmentSlot.FEET)
        val depthStrider = runCatching {
            val reg = level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT)
            val holder = reg.getOrThrow(Enchantments.DEPTH_STRIDER)
            EnchantmentHelper.getItemEnchantmentLevel(holder, boots)
        }.getOrDefault(0)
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
            horizCollision = player.horizontalCollision,
            pose = poseId,
            jumpCooldown = 0,
            hurtTicks = player.hurtTime,
            speedAmp = speedAmp,
            jumpBoostAmp = jumpAmp,
            depthStrider = depthStrider,
            hasLeatherBoots = boots.`is`(Items.LEATHER_BOOTS),
        )
    }

    private fun collectActiveCombatModules(): List<String> {
        val active = ArrayList<String>(4)
        val threatsNear = SmartContext.nearbyThreats > 0
        for (mod in ModuleManager) {
            if (!mod.enabled) continue
            val isActing = when (moduleBaseName(mod.name)) {
                "holesnap" -> ModuleHoleSnap.targetHole != null
                "killaura" -> KillAuraTargetTracker.target != null || threatsNear
                "killauralegit", "multiaura", "tpaura",
                "crystalaura", "anchoraura", "bedaura",
                "autoanchor", "thundercrystal", "pistonaura",
                -> threatsNear
                else -> true
            }
            if (isActing) {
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

    private fun hasHotbarItem(player: LocalPlayer, item: Item): Boolean {
        for (slot in 0..8) {
            if (player.inventory.getItem(slot).`is`(item)) return true
        }
        return false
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
