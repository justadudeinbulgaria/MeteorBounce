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

package net.ccbluex.liquidbounce.frankenstein.boat

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot

@Suppress("TooManyFunctions")
internal object BoatPilot : EventListener {

    private const val UPCOMING_PATH_SCAN_LIMIT = 300
    private const val SPAN_ENGAGE_MAX_INDEX = 4
    private const val SPAN_ENGAGE_MAX_DIST = 5.0
    private const val RACECAR_SCAN_STEPS = 48
    private const val ACTION_COOLDOWN_TICKS = 3
    private const val SPAN_RETRY_COOLDOWN_TICKS = 60

    /**
     * Suppresses [BoatConfig.racecarMode] after `.b stop` / Cruise disengage until racecar mode is
     * toggled off and back on, the user exits and re-enters a boat, or a new navigation task starts.
     */
    internal class RacecarLatch {
        @Volatile
        var disengaged: Boolean = false
            private set

        private var wasInBoat = false

        fun onStop(racecarSettingOn: Boolean, inBoat: Boolean) {
            if (racecarSettingOn) {
                disengaged = true
                wasInBoat = inBoat
            }
        }

        fun onNewTask() {
            disengaged = false
            wasInBoat = false
        }

        fun isRacecarAllowed(racecarSettingOn: Boolean, inBoat: Boolean): Boolean {
            if (!racecarSettingOn) {
                disengaged = false
                wasInBoat = false
                return false
            }
            if (disengaged) {
                if (wasInBoat && !inBoat) {
                    wasInBoat = false
                } else if (!wasInBoat && inBoat) {
                    disengaged = false
                }
            }
            return !disengaged
        }
    }

    private val machine = BoatMachine()
    private val racecarLatch = RacecarLatch()
    private var lastStep = BoatMachineStep(BoatPhase.IDLE)
    private var activeSpan: BoatSpan? = null
    private var activeSpanGoal: BlockPos? = null
    private var walkTowardTarget: PathPoint? = null
    private var forceDismount = false
    private var dismountSneakTicks = 0
    private var ticks = 0
    private var lastActionTick = -ACTION_COOLDOWN_TICKS
    private var spanRetryCooldownUntilTick = 0
    private var prevBoatYaw: Float? = null
    private var lastTrackYaw: Float? = null
    private var pendingGoal: Pair<Int, Int>? = null
    private var lastSimResult: BoatSimResult? = null

    var currentDriveInput: BoatInput? = null
        private set

    var desiredYaw: Float? = null
        private set

    var desiredPitch: Float? = null
        private set

    val isForceDismounting: Boolean
        get() = forceDismount

    val active: Boolean
        get() = machine.phase != BoatPhase.IDLE

    val phase: BoatPhase
        get() = machine.phase

    init {
        BoatBaritoneBridge.setRuntimeStateProvider {
            val player = runCatching { mc.player }.getOrNull()
            val ownsMovement = active && (!lastStep.yieldToBaritoneWalk || walkTowardTarget != null)
            BoatBaritoneBridge.PilotRuntimeState(
                active = ownsMovement,
                playerX = player?.x ?: 0.0,
                playerZ = player?.z ?: 0.0,
                playerY = player?.y ?: Double.NaN
            )
        }
    }

    fun register() {
        // Touches the object so its EventListener handlers and bridge provider are registered
    }

    fun clearRacecarDisengage() {
        racecarLatch.onNewTask()
    }

    fun stop() {
        val racecarOn = runCatching { ModuleBaritone.BoatPilotSettings.racecarMode }.getOrDefault(false)
        val inBoat = runCatching { mc.player?.vehicle is AbstractBoat }.getOrDefault(false)
        racecarLatch.onStop(racecarOn, inBoat)
        runCatching { (mc.player?.vehicle as? AbstractBoat)?.setInput(false, false, false, false) }
        machine.reset()
        lastStep = BoatMachineStep(BoatPhase.IDLE)
        activeSpan = null
        activeSpanGoal = null
        walkTowardTarget = null
        forceDismount = false
        dismountSneakTicks = 0
        spanRetryCooldownUntilTick = 0
        currentDriveInput = null
        desiredYaw = null
        desiredPitch = null
        prevBoatYaw = null
        lastTrackYaw = null
        pendingGoal = null
        lastSimResult = null
        BoatBaritoneBridge.setCostContext(null)
    }

    fun status(): Map<String, Any?> {
        val cfg = runCatching { ModuleBaritone.BoatPilotSettings.toConfig() }.getOrElse { BoatConfig() }
        val boat = mc.player?.vehicle as? AbstractBoat
        val curSpeedBps = boat?.let { hypot(it.deltaMovement.x, it.deltaMovement.z) * BoatVelocitySimulator.TICKS_PER_SECOND } ?: 0.0
        val surf = activeSpan?.primarySurface ?: lastSimResult?.finalState?.surface ?: BoatSurface.WATER_SOURCE
        val sim = lastSimResult
        return mapOf(
            "enabled" to cfg.enabled,
            "racecarMode" to cfg.racecarMode,
            "active" to active,
            "phase" to phase.name,
            "targetBoatId" to machine.targetBoatId,
            "inventoryBoats" to (mc.player?.let { BoatItems.countBoats(it) } ?: 0),
            "spanSurface" to activeSpan?.primarySurface?.name,
            "spanLength" to (activeSpan?.waypoints?.size ?: 0),
            "speedBps" to curSpeedBps,
            "terminalSpeedBps" to BoatVelocitySimulator.terminalSpeedBps(surf),
            "predictedPeakSpeedBps" to (sim?.peakSpeedBps ?: curSpeedBps),
            "stoppingDistanceBlocks" to (sim?.stoppingDistanceBlocks ?: 0.0),
            "stoppingTicks" to (sim?.stoppingTicks ?: 0),
            "slipAngleDeg" to (sim?.frames?.firstOrNull()?.slipAngleDeg ?: 0f),
            "waterTriggerBlocks" to cfg.waterTriggerBlocks,
            "iceTriggerBlocks" to cfg.iceTriggerBlocks,
            "detourPercent" to cfg.detourPercent,
            "lowerWaterSwitchBlocks" to cfg.lowerWaterSwitchBlocks,
            "stealRadius" to cfg.stealRadius,
            "autoBreakCollect" to cfg.autoBreakCollect,
            "driftAggression" to cfg.driftAggression
        )
    }

    fun simulateCurrent(ticks: Int = 40): BoatSimResult? {
        val player = mc.player ?: return null
        val level = mc.level ?: return null
        val boat = player.vehicle as? AbstractBoat
        val x = boat?.x ?: player.x
        val y = boat?.y ?: player.y
        val z = boat?.z ?: player.z
        val vx = boat?.deltaMovement?.x ?: player.deltaMovement.x
        val vz = boat?.deltaMovement?.z ?: player.deltaMovement.z
        val yaw = boat?.yRot ?: player.yRot
        val refY = floor(y + 0.55).toInt()
        val worldView = BoatWorldView(level, refY)
        val bx = floor(x).toInt()
        val bz = floor(z).toInt()
        val rawSurf = worldView.surfaceAt(bx, refY, bz)
        val surf = if (rawSurf != BoatSurface.LAND) rawSurf else BoatSurface.BLUE_ICE
        val simWorld: DriftWorld = if (rawSurf != BoatSurface.LAND) {
            worldView
        } else {
            object : DriftWorld {
                override fun surfaceAt(x: Int, z: Int): BoatSurface = BoatSurface.BLUE_ICE
                override fun passable(x: Int, z: Int): Boolean = true
            }
        }
        val state = BoatPhysicsState(
            x = x,
            z = z,
            vx = vx,
            vz = vz,
            yaw = yaw,
            deltaRotation = 0f,
            surface = surf
        )
        return BoatVelocitySimulator.simulateForward(state, yaw, ticks.coerceIn(1, 200), simWorld).also {
            lastSimResult = it
        }
    }

    internal fun tickForTest(inputs: BoatMachineInputs, isGamePaused: Boolean) {
        if (isGamePaused) return
        val step = machine.step(inputs)
        lastStep = step
        if (inputs.paused) {
            walkTowardTarget = null
            forceDismount = false
            currentDriveInput = null
            desiredYaw = null
            desiredPitch = null
            return
        }
        walkTowardTarget = step.walkTarget
        forceDismount = step.dismount
        val aimPt = step.walkTarget ?: step.placeTarget ?: inputs.targetBoatPos
        if (aimPt != null && step.phase != BoatPhase.IDLE && step.phase != BoatPhase.DISMOUNT) {
            desiredYaw = Math.toDegrees(atan2(-((aimPt.x + 0.5) - inputs.posX), (aimPt.z + 0.5) - inputs.posZ)).toFloat()
            desiredPitch = 0f
        } else {
            desiredYaw = null
            desiredPitch = null
        }
        if (step.phase == BoatPhase.IDLE) {
            currentDriveInput = null
            forceDismount = false
            walkTowardTarget = null
        }
    }

    internal fun shouldInvalidateSpan(hasActiveSpan: Boolean, spanGoal: BlockPos?, currentGoal: BlockPos?): Boolean =
        hasActiveSpan && spanGoal != currentGoal

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(
        priority = (EventPriorityConvention.FIRST_PRIORITY + 20).toShort(),
    ) {
        if (mc.isPaused) return@handler
        ticks++
        val player = mc.player ?: return@handler stop()
        val level = mc.level ?: return@handler stop()
        if (player.isDeadOrDying || !ModuleBaritone.running) {
            return@handler stop()
        }
        val rawConfig = ModuleBaritone.BoatPilotSettings.toConfig()
        if (!rawConfig.enabled || BaritoneService.isWalkOnlyActive) {
            if (active) stop()
            BoatBaritoneBridge.setCostContext(null)
            return@handler
        }
        val racecarAllowed = racecarLatch.isRacecarAllowed(rawConfig.racecarMode, player.vehicle is AbstractBoat)
        val config = if (racecarAllowed) rawConfig else rawConfig.copy(racecarMode = false)

        val refY = floor(((player.vehicle as? AbstractBoat)?.y ?: player.y) + 0.55).toInt()
        val worldView = BoatWorldView(level, refY)
        updateCostContext(player, worldView, config)
        updateActiveSpan(player, worldView, config)

        val inputs = buildMachineInputs(player, config)
        val prevPhase = machine.phase
        val step = machine.step(inputs)
        lastStep = step
        if (prevPhase != BoatPhase.IDLE && step.phase == BoatPhase.IDLE) {
            activeSpan = null
            activeSpanGoal = null
            if (step.timedOut) {
                spanRetryCooldownUntilTick = ticks + SPAN_RETRY_COOLDOWN_TICKS
            }
        }
        executeStep(player, worldView, config, step)
    }

    fun prepareSearch(goalX: Int, goalZ: Int) {
        racecarLatch.onNewTask()
        val player = mc.player ?: return
        val level = mc.level ?: return
        if (!ModuleBaritone.running) return
        val config = ModuleBaritone.BoatPilotSettings.toConfig()
        if (!config.enabled || BaritoneService.isWalkOnlyActive) {
            pendingGoal = null
            BoatBaritoneBridge.setCostContext(null)
            return
        }
        pendingGoal = goalX to goalZ
        val refY = floor(((player.vehicle as? AbstractBoat)?.y ?: player.y) + 0.55).toInt()
        val worldView = BoatWorldView(level, refY)
        updateCostContextForGoal(player, worldView, config, goalX, goalZ)
    }

    private fun updateCostContext(player: LocalPlayer, worldView: BoatWorldView, config: BoatConfig) {
        val goal = BaritoneService.status.goal
        val target = if (goal != null) {
            pendingGoal = null
            goal.x to goal.z
        } else {
            pendingGoal
        }
        if (target == null) {
            BoatBaritoneBridge.setCostContext(null)
            return
        }
        updateCostContextForGoal(player, worldView, config, target.first, target.second)
    }

    private fun updateCostContextForGoal(
        player: LocalPlayer,
        worldView: BoatWorldView,
        config: BoatConfig,
        goalX: Int,
        goalZ: Int
    ) {
        val boatAvailable = (player.vehicle is AbstractBoat) ||
            BoatItems.hasBoat(player) ||
            BoatItems.scanNearbyBoats(player, config.stealRadius.toDouble()).any { !it.occupied }
        BoatBaritoneBridge.setCostContext(
            BoatBaritoneBridge.CostContext(
                goalX = goalX,
                goalZ = goalZ,
                config = config,
                boatAvailable = boatAvailable,
                world = worldView
            )
        )
    }

    private fun updateActiveSpan(player: LocalPlayer, worldView: BoatWorldView, config: BoatConfig) {
        if (config.racecarMode) return
        val currentGoal = BaritoneService.status.goal
        if (shouldInvalidateSpan(activeSpan != null, activeSpanGoal, currentGoal)) {
            activeSpan = null
            activeSpanGoal = null
        }
        val upcoming = BaritoneService.upcomingPath(UPCOMING_PATH_SCAN_LIMIT)
        if (upcoming.isEmpty()) {
            if (machine.phase == BoatPhase.IDLE) {
                activeSpan = null
                activeSpanGoal = null
            }
            return
        }
        if (machine.phase != BoatPhase.IDLE && activeSpan != null) {
            return
        }
        if (ticks < spanRetryCooldownUntilTick) return
        val points = upcoming.map { PathPoint(it.x, it.y, it.z) }
        val goalPt = currentGoal?.let { PathPoint(it.x, it.y, it.z) } ?: points.last()
        val first = BoatSpanScanner.findNextSpan(points, 0, goalPt, config, worldView)
        if (first != null) {
            val startPt = first.waypoints.first()
            val dist = hypot((startPt.x + 0.5) - player.x, (startPt.z + 0.5) - player.z)
            val playerSurf = worldView.surfaceAt(player.blockX, floor(player.y + 0.5).toInt(), player.blockZ)
            val canEngageHere = BoatSpanScanner.canEngageSpanAtPlayer(player.y, playerSurf, startPt.y)
            if (canEngageHere && (first.startIndex <= SPAN_ENGAGE_MAX_INDEX || dist <= SPAN_ENGAGE_MAX_DIST)) {
                activeSpan = first
                activeSpanGoal = currentGoal
            }
        }
    }

    private fun buildMachineInputs(player: LocalPlayer, config: BoatConfig): BoatMachineInputs {
        val vehicleBoat = player.vehicle as? AbstractBoat
        val scanRadius = maxOf(config.stealRadius.toDouble(), 8.0)
        val nearby = BoatItems.scanNearbyBoats(player, scanRadius)
        val trackedBoat = machine.targetBoatId?.let { BoatItems.findBoatById(player, it, scanRadius) }
        val targetPos = trackedBoat?.let {
            PathPoint(floor(it.x).toInt(), floor(it.y).toInt(), floor(it.z).toInt())
        }
        val boatCount = BoatItems.countBoats(player)
        return BoatMachineInputs(
            posX = player.x,
            posY = player.y,
            posZ = player.z,
            inBoat = vehicleBoat != null,
            currentBoatId = vehicleBoat?.id,
            hasBoatInInventory = boatCount > 0,
            creativeMode = player.abilities.instabuild,
            activeSpan = activeSpan,
            nearbyBoats = nearby,
            targetBoatAlive = trackedBoat != null && trackedBoat.isAlive,
            targetBoatPos = targetPos,
            droppedBoatPos = BoatItems.findDroppedBoatPos(player),
            stopRequested = false,
            paused = BaritonePauseArbiter.isPaused,
            config = config,
            inventoryBoatCount = boatCount
        )
    }

    private fun executeStep(
        player: LocalPlayer,
        worldView: BoatWorldView,
        config: BoatConfig,
        step: BoatMachineStep
    ) {
        if (BaritonePauseArbiter.isPaused) {
            walkTowardTarget = null
            forceDismount = false
            dismountSneakTicks = 0
            currentDriveInput = null
            desiredYaw = null
            desiredPitch = null
            (player.vehicle as? AbstractBoat)?.setInput(false, false, false, false)
            return
        }
        walkTowardTarget = step.walkTarget
        forceDismount = step.dismount
        if (!forceDismount) dismountSneakTicks = 0
        desiredYaw = null
        desiredPitch = null
        if (step.phase != BoatPhase.RIDE) {
            currentDriveInput = null
            prevBoatYaw = null
            lastTrackYaw = null
        }

        when (step.phase) {
            BoatPhase.IDLE, BoatPhase.DISMOUNT -> Unit
            BoatPhase.STEAL_WALK, BoatPhase.COLLECT -> {
                step.walkTarget?.let { aimHorizontallyAt(player, it.x + 0.5, it.z + 0.5) }
            }
            BoatPhase.PLACE -> tryPlaceBoat(player, step.placeTarget)
            BoatPhase.MOUNT -> tryMountBoat(player, step.targetBoatId)
            BoatPhase.RIDE -> driveBoat(player, worldView, config)
            BoatPhase.BREAK -> tryBreakBoat(player, step.attackBoatId)
        }
    }

    private fun tryPlaceBoat(player: LocalPlayer, placeTarget: PathPoint?) {
        val target = placeTarget ?: return
        aimAtEntity(player, target.x + 0.5, target.y + 0.2, target.z + 0.5)
        if (ticks - lastActionTick >= ACTION_COOLDOWN_TICKS && BoatItems.placeBoatAt(this, player, target)) {
            lastActionTick = ticks
        }
    }

    private fun tryMountBoat(player: LocalPlayer, targetBoatId: Int?) {
        val boatId = targetBoatId ?: return
        val boat = BoatItems.findBoatById(player, boatId, 6.0) ?: return
        aimAtEntity(player, boat.x, boat.y + 0.3, boat.z)
        if (ticks - lastActionTick >= ACTION_COOLDOWN_TICKS && BoatItems.mountBoat(player, boat)) {
            lastActionTick = ticks
        }
    }

    private fun tryBreakBoat(player: LocalPlayer, attackBoatId: Int?) {
        val boatId = attackBoatId ?: return
        val boat = BoatItems.findBoatById(player, boatId, 24.0) ?: return
        aimAtEntity(player, boat.x, boat.y + 0.3, boat.z)
        val inRange = player.distanceTo(boat) <= player.entityInteractionRange()
        val ready = player.abilities.instabuild || player.getAttackStrengthScale(0.5f) >= 0.85f
        if (inRange && ready && ticks - lastActionTick >= 2 && BoatItems.attackBoat(player, boat)) {
            lastActionTick = ticks
        }
    }

    private fun driveBoat(
        player: LocalPlayer,
        worldView: BoatWorldView,
        config: BoatConfig
    ) {
        val boat = player.vehicle as? AbstractBoat ?: return
        val bx = floor(boat.x).toInt()
        val by = floor(boat.y + 0.55).toInt()
        val bz = floor(boat.z).toInt()
        val surface = worldView.surfaceAt(bx, by, bz).let {
            if (it == BoatSurface.LAND) worldView.surfaceAt(bx, by - 1, bz) else it
        }
        val yaw = boat.yRot
        val yawVel = prevBoatYaw?.let { BoatModel.wrapDegrees(yaw - it) } ?: 0f
        prevBoatYaw = yaw

        val state = BoatPhysicsState(
            x = boat.x,
            z = boat.z,
            vx = boat.deltaMovement.x,
            vz = boat.deltaMovement.z,
            yaw = yaw,
            deltaRotation = yawVel,
            surface = surface
        )

        val waypoints = resolveDriveWaypoints(boat, yaw, worldView, config)

        val mppi = TungstenEngine.stepBoatMppi(boat, yawVel, surface, waypoints)
        val brakeAtEnd = !config.racecarMode && activeSpan != null
        val distToSpanEnd = activeSpan?.waypoints?.lastOrNull()?.let {
            hypot((it.x + 0.5) - boat.x, (it.z + 0.5) - boat.z)
        } ?: Double.MAX_VALUE
        val inTerminalApproach = brakeAtEnd && distToSpanEnd <= 12.0
        val fallback = BoatDriftController(config.driftAggression, brakeAtSpanEnd = brakeAtEnd)
            .control(state, waypoints, worldView)
        val drive = if (!inTerminalApproach && mppi != null && !mppi.allUnsafe) {
            val ctrl = mppi.action
            BoatInput(
                up = ctrl.forward > 0,
                down = ctrl.forward < 0,
                left = ctrl.paddleLeft || ctrl.strafe < 0,
                right = ctrl.paddleRight || ctrl.strafe > 0,
                targetYaw = yaw + ctrl.yawDelta,
            )
        } else {
            fallback
        }
        lastSimResult = BoatVelocitySimulator.simulateForward(state, drive.targetYaw, 20, worldView)
        currentDriveInput = drive
        boat.setInput(drive.left, drive.right, drive.up, drive.down)
        desiredYaw = boat.yRot
        desiredPitch = 0f
    }

    private fun resolveDriveWaypoints(
        boat: AbstractBoat,
        yaw: Float,
        worldView: BoatWorldView,
        config: BoatConfig
    ): List<PathPoint> {
        val span = activeSpan
        if (span != null) return span.waypoints
        if (!config.racecarMode) return emptyList()
        val upcoming = BaritoneService.upcomingPath(64)
        if (upcoming.size >= 2) {
            return upcoming.map { PathPoint(it.x, it.y, it.z) }
        }
        val scanYaw = lastTrackYaw ?: yaw
        return TrackScanner.scanCorridor(
            x = boat.x,
            z = boat.z,
            headingYaw = scanYaw,
            world = worldView,
            maxRange = RACECAR_SCAN_STEPS,
            floorY = floor(boat.y).toInt(),
        ).also { pts ->
            if (pts.size >= 2) {
                val dx = (pts[1].x + 0.5) - boat.x
                val dz = (pts[1].z + 0.5) - boat.z
                if (hypot(dx, dz) > 1.0) {
                    lastTrackYaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
                }
            }
        }
    }

    private fun aimHorizontallyAt(player: LocalPlayer, targetX: Double, targetZ: Double) {
        val dx = targetX - player.x
        val dz = targetZ - player.z
        if (hypot(dx, dz) > 1e-3) {
            desiredYaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
            desiredPitch = 0f
        }
    }

    private fun aimAtEntity(player: LocalPlayer, targetX: Double, targetY: Double, targetZ: Double) {
        val dx = targetX - player.x
        val dy = targetY - player.eyeY
        val dz = targetZ - player.z
        val horiz = hypot(dx, dz).coerceAtLeast(1e-4)
        desiredYaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        desiredPitch = Math.toDegrees(-atan2(dy, horiz)).toFloat().coerceIn(-89f, 89f)
    }

    @Suppress("unused")
    private val rotationHandler = handler<RotationUpdateEvent> {
        if (BaritonePauseArbiter.isPaused) return@handler
        val yaw = desiredYaw ?: return@handler
        val pitch = desiredPitch ?: 0f
        RotationManager.setRotationTarget(
            RotationTarget(
                Rotation(yaw, pitch),
                ticksUntilReset = 2,
                resetThreshold = 2f,
                movementCorrection = MovementCorrection.CHANGE_LOOK
            ),
            Priority.IMPORTANT_FOR_USAGE_3,
            ModuleBaritone
        )
    }

    @Suppress("unused")
    private val movementInputHandler = handler<MovementInputEvent> { event ->
        if (BaritonePauseArbiter.isPaused) {
            (mc.player?.vehicle as? AbstractBoat)?.setInput(false, false, false, false)
            return@handler
        }
        if (forceDismount) {
            event.directionalInput = DirectionalInput.NONE
            event.sneak = true
            event.jump = false
            (mc.player?.vehicle as? AbstractBoat)?.setInput(false, false, false, false)
            dismountSneakTicks++
            // Send sneak = true for 1 full tick so the server receives the dismount input before local stopRiding()
            if (dismountSneakTicks >= 2) {
                mc.player?.stopRiding()
            }
            return@handler
        }
        dismountSneakTicks = 0
        val drive = currentDriveInput
        if (phase == BoatPhase.RIDE && drive != null) {
            event.directionalInput = DirectionalInput(
                forwards = drive.up,
                backwards = drive.down,
                left = drive.left,
                right = drive.right
            )
            event.sneak = false
            return@handler
        }
        val walk = walkTowardTarget
        if (walk != null && (phase == BoatPhase.STEAL_WALK || phase == BoatPhase.COLLECT || phase == BoatPhase.BREAK)) {
            val player = mc.player ?: return@handler
            val dist = hypot((walk.x + 0.5) - player.x, (walk.z + 0.5) - player.z)
            if (phase == BoatPhase.BREAK && dist <= 1.8) {
                event.directionalInput = DirectionalInput.NONE
                return@handler
            }
            if (phase != BoatPhase.BREAK) {
                aimHorizontallyAt(player, walk.x + 0.5, walk.z + 0.5)
            }
            event.directionalInput = DirectionalInput.FORWARDS
            event.jump = player.horizontalCollision || player.isInWater
            event.sneak = false
        }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        stop()
    }
}
