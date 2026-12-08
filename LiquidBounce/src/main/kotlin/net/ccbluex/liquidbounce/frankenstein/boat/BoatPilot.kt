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
import net.ccbluex.liquidbounce.frankenstein.anticheat.AdaptStrictness
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatService
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.LeasePriority
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalSupervisor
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
import net.minecraft.tags.BlockTags
import net.minecraft.tags.FluidTags
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.level.block.Blocks
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot

@Suppress("TooManyFunctions")
internal object BoatPilot : EventListener {

    private const val UPCOMING_PATH_SCAN_LIMIT = 300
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
    private var brakeForDismount = false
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

    val isBrakingForDismount: Boolean
        get() = brakeForDismount

    val active: Boolean
        get() = machine.phase != BoatPhase.IDLE

    val phase: BoatPhase
        get() = machine.phase

    init {
        BoatBaritoneBridge.setRuntimeStateProvider {
            val player = runCatching { mc.player }.getOrNull()
            val ownsMovement = shouldOwnBoatMovement(active, lastStep.yieldToBaritoneWalk)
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
        brakeForDismount = false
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
        releaseBoatLeases()
    }

    fun status(): Map<String, Any?> = buildBoatStatusMap(
        cfg = runCatching { ModuleBaritone.BoatPilotSettings.toConfig() }.getOrElse { BoatConfig() },
        boat = mc.player?.vehicle as? AbstractBoat,
        active = active,
        phase = phase,
        targetBoatId = machine.targetBoatId,
        inventoryBoats = mc.player?.let { BoatItems.countBoats(it) } ?: 0,
        activeSpan = activeSpan,
        lastSimResult = lastSimResult,
    )

    fun simulateCurrent(ticks: Int = 40): BoatSimResult? {
        val player = mc.player ?: return null
        val level = mc.level ?: return null
        return simulateBoatAtPlayer(player, level, ticks).also { lastSimResult = it }
    }

    internal fun tickForTest(inputs: BoatMachineInputs, isGamePaused: Boolean) {
        if (isGamePaused) return
        val step = machine.step(inputs)
        lastStep = step
        if (inputs.paused) {
            walkTowardTarget = null
            forceDismount = false
            brakeForDismount = false
            currentDriveInput = null
            desiredYaw = null
            desiredPitch = null
            return
        }
        walkTowardTarget = if (step.yieldToBaritoneWalk) null else step.walkTarget
        forceDismount = step.dismount
        brakeForDismount = step.brakeForDismount
        val aimPt = if (step.yieldToBaritoneWalk) null else (step.walkTarget ?: step.placeTarget ?: inputs.targetBoatPos)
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
            brakeForDismount = false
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
        BoatBaritoneBridge.setCostContext(
            BoatPilotSpanHelpers.buildCostContext(
                player = player,
                worldView = worldView,
                config = config,
                goalX = goalX,
                goalZ = goalZ,
            ),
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
        val existing = activeSpan
        if (machine.phase != BoatPhase.IDLE && existing != null) {
            if (machine.phase == BoatPhase.RIDE) {
                BoatPilotSpanHelpers.tryExtendActiveSpan(
                    existing = existing,
                    upcoming = upcoming,
                    player = player,
                    currentGoal = currentGoal,
                    worldView = worldView,
                    config = config,
                )?.let { extended ->
                    activeSpan = extended
                    activeSpanGoal = currentGoal
                }
            }
            return
        }
        if (ticks < spanRetryCooldownUntilTick) return
        BoatPilotSpanHelpers.findEngageableSpan(
            upcoming = upcoming,
            player = player,
            currentGoal = currentGoal,
            worldView = worldView,
            config = config,
        )?.let { engaged ->
            activeSpan = engaged
            activeSpanGoal = currentGoal
        }
    }

    private fun buildMachineInputs(player: LocalPlayer, config: BoatConfig): BoatMachineInputs =
        BoatPilotSpanHelpers.buildMachineInputs(
            player = player,
            config = config,
            targetBoatId = machine.targetBoatId,
            activeSpan = activeSpan,
            lastSimResult = lastSimResult,
        )

    private fun executeStep(
        player: LocalPlayer,
        worldView: BoatWorldView,
        config: BoatConfig,
        step: BoatMachineStep
    ) {
        if (SurvivalSupervisor.requiresVehicleDismount()) {
            handleSurvivalPreemption(player)
            return
        }
        if (BaritonePauseArbiter.isPaused) {
            clearPausedOutputs(player)
            return
        }
        val ownsControl = step.phase != BoatPhase.IDLE && !step.yieldToBaritoneWalk
        if (ownsControl && !acquireBoatLeases(step.phase)) {
            clearPausedOutputs(player)
            lastStep = step.copy(yieldToBaritoneWalk = true)
            return
        }
        if (!ownsControl) releaseBoatLeases()
        walkTowardTarget = if (step.yieldToBaritoneWalk) null else step.walkTarget
        forceDismount = step.dismount
        brakeForDismount = step.brakeForDismount
        if (!forceDismount) dismountSneakTicks = 0
        desiredYaw = null
        desiredPitch = null
        if (step.phase != BoatPhase.RIDE) {
            currentDriveInput = null
            prevBoatYaw = null
            lastTrackYaw = null
        }

        when (step.phase) {
            BoatPhase.IDLE -> Unit
            BoatPhase.DISMOUNT -> if (step.brakeForDismount && !step.dismount) applyDismountBrake(player)
            BoatPhase.STEAL_WALK, BoatPhase.COLLECT -> {
                if (!step.yieldToBaritoneWalk) {
                    step.walkTarget?.let { aimHorizontallyAt(player, it.x + 0.5, it.z + 0.5) }
                }
            }
            BoatPhase.PLACE -> tryPlaceBoat(player, step.placeTarget)
            BoatPhase.MOUNT -> tryMountBoat(player, step.targetBoatId)
            BoatPhase.RIDE -> driveBoat(player, worldView, config)
            BoatPhase.BREAK -> tryBreakBoat(player, step.attackBoatId)
        }
    }

    private fun handleSurvivalPreemption(player: LocalPlayer) {
        clearPausedOutputs(player)
        prevBoatYaw = null
        lastTrackYaw = null
        if (player.vehicle is AbstractBoat) {
            forceDismount = true
            lastStep = BoatMachineStep(phase = BoatPhase.DISMOUNT, dismount = true, yieldToBaritoneWalk = true)
        } else {
            machine.reset()
            lastStep = BoatMachineStep(phase = BoatPhase.IDLE, yieldToBaritoneWalk = true)
        }
    }

    private fun clearPausedOutputs(player: LocalPlayer) {
        releaseBoatLeases()
        walkTowardTarget = null
        forceDismount = false
        brakeForDismount = false
        dismountSneakTicks = 0
        currentDriveInput = null
        desiredYaw = null
        desiredPitch = null
        (player.vehicle as? AbstractBoat)?.setInput(false, false, false, false)
    }

    private fun applyDismountBrake(player: LocalPlayer) {
        val boat = player.vehicle as? AbstractBoat ?: return
        val brakeInput = BoatInput(up = false, down = true, left = false, right = false, targetYaw = boat.yRot)
        currentDriveInput = brakeInput
        boat.setInput(false, false, false, true)
        desiredYaw = boat.yRot
        desiredPitch = 0f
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
        val (waypoints, nextTrackYaw) = BoatPilotSpanHelpers.resolveDriveWaypoints(
            activeSpan = activeSpan,
            boat = boat,
            yaw = yaw,
            lastTrackYaw = lastTrackYaw,
            worldView = worldView,
            config = config,
        )
        lastTrackYaw = nextTrackYaw
        val (drive, sim) = computeBoatDriveDecision(
            boat = boat,
            state = state,
            waypoints = waypoints,
            worldView = worldView,
            config = config,
            activeSpan = activeSpan,
            forceBrake = lastStep.brakeForDismount,
        )
        lastSimResult = sim
        currentDriveInput = drive
        boat.setInput(drive.left, drive.right, drive.up, drive.down)
        desiredYaw = boat.yRot
        desiredPitch = 0f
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
        if (BaritonePauseArbiter.isPaused || SurvivalSupervisor.requiresVehicleDismount()) return@handler
        if (isBoatLeaseBlocked(ConflictMonitor.Resource.ROTATION)) return@handler
        val yaw = desiredYaw ?: return@handler
        val player = mc.player ?: return@handler
        val target = BoatPilotSpanHelpers.buildRotationTarget(player, yaw, desiredPitch ?: 0f)
        RotationManager.setRotationTarget(target, Priority.IMPORTANT_FOR_USAGE_3, ModuleBaritone)
    }

    @Suppress("unused")
    private val movementInputHandler = handler<MovementInputEvent> { event ->
        if (forceDismount && SurvivalSupervisor.requiresVehicleDismount()) {
            handleForceDismountInput(event)
            return@handler
        }
        if (BaritonePauseArbiter.isPaused) {
            (mc.player?.vehicle as? AbstractBoat)?.setInput(false, false, false, false)
            return@handler
        }
        if (isBoatLeaseBlocked(ConflictMonitor.Resource.MOVEMENT)) return@handler
        if (forceDismount) {
            handleForceDismountInput(event)
            return@handler
        }
        dismountSneakTicks = 0
        if (phase == BoatPhase.DISMOUNT && brakeForDismount) {
            event.directionalInput = DirectionalInput.BACKWARDS
            event.sneak = false
            event.jump = false
            (mc.player?.vehicle as? AbstractBoat)?.setInput(false, false, false, true)
            return@handler
        }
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
        if (lastStep.yieldToBaritoneWalk) return@handler
        applyDirectWalkInput(event)
    }

    private fun handleForceDismountInput(event: MovementInputEvent) {
        val player = mc.player
        if (player == null || !player.isPassenger) {
            forceDismount = false
            dismountSneakTicks = 0
            return
        }
        event.directionalInput = DirectionalInput.NONE
        event.sneak = true
        event.jump = false
        (player.vehicle as? AbstractBoat)?.setInput(false, false, false, false)
        dismountSneakTicks++
        // Send sneak = true for 1 full tick so the server receives the dismount input before local stopRiding()
        if (dismountSneakTicks >= 2) {
            player.stopRiding()
        }
    }

    private fun applyDirectWalkInput(event: MovementInputEvent) {
        val walk = walkTowardTarget ?: return
        if (phase != BoatPhase.STEAL_WALK && phase != BoatPhase.COLLECT && phase != BoatPhase.BREAK) return
        val player = mc.player ?: return
        val dist = hypot((walk.x + 0.5) - player.x, (walk.z + 0.5) - player.z)
        if ((phase == BoatPhase.BREAK && dist <= 1.8) || (phase == BoatPhase.COLLECT && dist > BoatMachine.MAX_COLLECT_REACH)) {
            event.directionalInput = DirectionalInput.NONE
            return
        }
        if (!BoatDirectWalkSafety.isStepAheadSafe(player, walk)) {
            event.directionalInput = DirectionalInput.NONE
            return
        }
        if (phase != BoatPhase.BREAK) {
            aimHorizontallyAt(player, walk.x + 0.5, walk.z + 0.5)
        }
        event.directionalInput = DirectionalInput.FORWARDS
        event.jump = player.horizontalCollision || player.isInWater
        event.sneak = false
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        stop()
    }
}

private const val BOAT_LEASE_OWNER = "boat_pilot"
private const val BOAT_LEASE_TTL_TICKS = 3

private fun acquireBoatLeases(phase: BoatPhase): Boolean {
    val resources = if (phase == BoatPhase.PLACE) {
        listOf(
            ConflictMonitor.Resource.MOVEMENT,
            ConflictMonitor.Resource.ROTATION,
            ConflictMonitor.Resource.HOTBAR,
        )
    } else {
        listOf(ConflictMonitor.Resource.MOVEMENT, ConflictMonitor.Resource.ROTATION)
    }
    return ConflictMonitor.leases.acquireAll(
        resources = resources,
        owner = BOAT_LEASE_OWNER,
        priority = LeasePriority.AUTONOMOUS_ACTION,
        reason = "boat:${phase.name}",
        ttlTicks = BOAT_LEASE_TTL_TICKS,
    )
}

private fun releaseBoatLeases() {
    ConflictMonitor.leases.releaseOwner(BOAT_LEASE_OWNER)
}

private fun isBoatLeaseBlocked(resource: ConflictMonitor.Resource): Boolean =
    ConflictMonitor.leases.isBlockedFor(resource, BOAT_LEASE_OWNER, LeasePriority.AUTONOMOUS_ACTION)

private object BoatPilotSpanHelpers {

    private const val SPAN_ENGAGE_MAX_INDEX = 4
    private const val SPAN_ENGAGE_MAX_DIST = 5.0
    private const val RACECAR_SCAN_STEPS = 48

    fun buildCostContext(
        player: LocalPlayer,
        worldView: BoatWorldView,
        config: BoatConfig,
        goalX: Int,
        goalZ: Int,
    ): BoatBaritoneBridge.CostContext {
        val boatAvailable = (player.vehicle is AbstractBoat) ||
            BoatItems.hasBoat(player) ||
            BoatItems.scanNearbyBoats(player, config.stealRadius.toDouble()).any { !it.occupied }
        return BoatBaritoneBridge.CostContext(
            goalX = goalX,
            goalZ = goalZ,
            config = config,
            boatAvailable = boatAvailable,
            world = worldView,
        )
    }

    fun buildRotationTarget(player: LocalPlayer, yaw: Float, pitch: Float): RotationTarget {
        val curRot = RotationManager.currentRotation
        val curYaw = curRot?.yaw ?: player.yRot
        val curPitch = curRot?.pitch ?: player.xRot
        val (maxYawStep, maxPitchStep) = adaptBoatRotationLimits(AntiCheatService.strictness)
        val smoothed = smoothBoatRotation(
            currentYaw = curYaw,
            currentPitch = curPitch,
            targetYaw = yaw,
            targetPitch = pitch,
            adaptEnabled = AntiCheatService.adaptEnabled,
            maxYawStep = maxYawStep,
            maxPitchStep = maxPitchStep,
        )
        return RotationTarget(
            smoothed,
            ticksUntilReset = 2,
            resetThreshold = 2f,
            movementCorrection = MovementCorrection.CHANGE_LOOK,
        )
    }

    fun buildMachineInputs(
        player: LocalPlayer,
        config: BoatConfig,
        targetBoatId: Int?,
        activeSpan: BoatSpan?,
        lastSimResult: BoatSimResult?,
    ): BoatMachineInputs {
        val vehicleBoat = player.vehicle as? AbstractBoat
        val scanRadius = maxOf(config.stealRadius.toDouble(), 8.0)
        val nearby = BoatItems.scanNearbyBoats(player, scanRadius)
        val trackedBoat = targetBoatId?.let { BoatItems.findBoatById(player, it, scanRadius) }
        val targetPos = trackedBoat?.let {
            PathPoint(floor(it.x).toInt(), floor(it.y).toInt(), floor(it.z).toInt())
        }
        val boatCount = BoatItems.countBoats(player)
        val speedBpt = vehicleBoat?.let { hypot(it.deltaMovement.x, it.deltaMovement.z) } ?: 0.0
        val stoppingDist = lastSimResult?.stoppingDistanceBlocks ?: 0.0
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
            inventoryBoatCount = boatCount,
            speedBlocksPerTick = speedBpt,
            stoppingDistanceBlocks = stoppingDist,
        )
    }

    fun resolveDriveWaypoints(
        activeSpan: BoatSpan?,
        boat: AbstractBoat,
        yaw: Float,
        lastTrackYaw: Float?,
        worldView: BoatWorldView,
        config: BoatConfig,
    ): Pair<List<PathPoint>, Float?> {
        if (activeSpan != null) return activeSpan.waypoints to lastTrackYaw
        if (!config.racecarMode) return emptyList<PathPoint>() to lastTrackYaw
        val upcoming = BaritoneService.upcomingPath(64)
        if (upcoming.size >= 2) {
            return upcoming.map { PathPoint(it.x, it.y, it.z) } to lastTrackYaw
        }
        var updatedTrackYaw = lastTrackYaw
        val pts = TrackScanner.scanCorridor(
            x = boat.x,
            z = boat.z,
            headingYaw = lastTrackYaw ?: yaw,
            world = worldView,
            maxRange = RACECAR_SCAN_STEPS,
            floorY = floor(boat.y).toInt(),
        )
        if (pts.size >= 2) {
            val dx = (pts[1].x + 0.5) - boat.x
            val dz = (pts[1].z + 0.5) - boat.z
            if (hypot(dx, dz) > 1.0) {
                updatedTrackYaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
            }
        }
        return pts to updatedTrackYaw
    }

    fun tryExtendActiveSpan(
        existing: BoatSpan,
        upcoming: List<BlockPos>,
        player: LocalPlayer,
        currentGoal: BlockPos?,
        worldView: BoatWorldView,
        config: BoatConfig,
    ): BoatSpan? {
        val points = upcoming.map { PathPoint(it.x, it.y, it.z) }
        val goalPt = currentGoal?.let { PathPoint(it.x, it.y, it.z) } ?: points.last()
        val extended = BoatSpanScanner.tryExtendSpan(
            current = existing,
            upcoming = points,
            playerX = player.x,
            playerZ = player.z,
            goal = goalPt,
            config = config,
            world = worldView,
        )
        return extended.takeIf { it !== existing }
    }

    fun findEngageableSpan(
        upcoming: List<BlockPos>,
        player: LocalPlayer,
        currentGoal: BlockPos?,
        worldView: BoatWorldView,
        config: BoatConfig,
    ): BoatSpan? {
        val points = upcoming.map { PathPoint(it.x, it.y, it.z) }
        val goalPt = currentGoal?.let { PathPoint(it.x, it.y, it.z) } ?: points.last()
        val first = BoatSpanScanner.findNextSpan(points, 0, goalPt, config, worldView) ?: return null
        val startPt = first.waypoints.first()
        val dist = hypot((startPt.x + 0.5) - player.x, (startPt.z + 0.5) - player.z)
        val playerSurf = worldView.surfaceAt(player.blockX, floor(player.y + 0.5).toInt(), player.blockZ)
        val canEngageHere = BoatSpanScanner.canEngageSpanAtPlayer(player.y, playerSurf, startPt.y)
        val closeEnough = first.startIndex <= SPAN_ENGAGE_MAX_INDEX || dist <= SPAN_ENGAGE_MAX_DIST
        return first.takeIf { canEngageHere && closeEnough }
    }
}

@Suppress("LongParameterList")
private fun buildBoatStatusMap(
    cfg: BoatConfig,
    boat: AbstractBoat?,
    active: Boolean,
    phase: BoatPhase,
    targetBoatId: Int?,
    inventoryBoats: Int,
    activeSpan: BoatSpan?,
    lastSimResult: BoatSimResult?,
): Map<String, Any?> {
    val curSpeedBps = boat?.let { hypot(it.deltaMovement.x, it.deltaMovement.z) * BoatVelocitySimulator.TICKS_PER_SECOND } ?: 0.0
    val surf = activeSpan?.primarySurface ?: lastSimResult?.finalState?.surface ?: BoatSurface.WATER_SOURCE
    return mapOf(
        "enabled" to cfg.enabled,
        "racecarMode" to cfg.racecarMode,
        "active" to active,
        "phase" to phase.name,
        "targetBoatId" to targetBoatId,
        "inventoryBoats" to inventoryBoats,
        "spanSurface" to activeSpan?.primarySurface?.name,
        "spanLength" to (activeSpan?.waypoints?.size ?: 0),
        "speedBps" to curSpeedBps,
        "terminalSpeedBps" to BoatVelocitySimulator.terminalSpeedBps(surf),
        "predictedPeakSpeedBps" to (lastSimResult?.peakSpeedBps ?: curSpeedBps),
        "stoppingDistanceBlocks" to (lastSimResult?.stoppingDistanceBlocks ?: 0.0),
        "stoppingTicks" to (lastSimResult?.stoppingTicks ?: 0),
        "slipAngleDeg" to (lastSimResult?.frames?.firstOrNull()?.slipAngleDeg ?: 0f),
        "waterTriggerBlocks" to cfg.waterTriggerBlocks,
        "iceTriggerBlocks" to cfg.iceTriggerBlocks,
        "detourPercent" to cfg.detourPercent,
        "lowerWaterSwitchBlocks" to cfg.lowerWaterSwitchBlocks,
        "stealRadius" to cfg.stealRadius,
        "autoBreakCollect" to cfg.autoBreakCollect,
        "driftAggression" to cfg.driftAggression
    )
}

internal fun shouldOwnBoatMovement(isActive: Boolean, yieldToBaritoneWalk: Boolean): Boolean =
    isActive && !yieldToBaritoneWalk

internal fun isSafeDirectWalkAhead(
    stepIsHazard: Boolean,
    dropDepth: Int,
    landingIsWater: Boolean,
    blockedWall: Boolean,
): Boolean = !stepIsHazard && !blockedWall && (dropDepth <= 2 || landingIsWater)

private val DIRECT_WALK_HAZARDS = setOf(
    Blocks.MAGMA_BLOCK,
    Blocks.CAMPFIRE,
    Blocks.SOUL_CAMPFIRE,
    Blocks.CACTUS,
    Blocks.SWEET_BERRY_BUSH,
    Blocks.WITHER_ROSE,
    Blocks.POWDER_SNOW,
)

private object BoatDirectWalkSafety {
    private fun isHazardBlock(state: net.minecraft.world.level.block.state.BlockState): Boolean =
        state.fluidState.`is`(FluidTags.LAVA) || state.`is`(BlockTags.FIRE) || state.block in DIRECT_WALK_HAZARDS

    private fun isDropSafe(
        level: net.minecraft.client.multiplayer.ClientLevel,
        stepX: Int,
        feetY: Int,
        stepZ: Int,
    ): Boolean {
        var dropDepth = 0
        var foundFloor = false
        var landingWater = false
        var hazard = false
        while (dropDepth <= 3 && !foundFloor && !hazard) {
            val checkPos = BlockPos(stepX, feetY - 1 - dropDepth, stepZ)
            val checkState = level.getBlockState(checkPos)
            when {
                isHazardBlock(checkState) -> hazard = true
                checkState.fluidState.`is`(FluidTags.WATER) -> {
                    landingWater = true
                    foundFloor = true
                }
                !checkState.getCollisionShape(level, checkPos).isEmpty -> foundFloor = true
                else -> dropDepth++
            }
        }
        return isSafeDirectWalkAhead(
            stepIsHazard = hazard,
            dropDepth = dropDepth,
            landingIsWater = landingWater,
            blockedWall = false,
        )
    }

    fun isStepAheadSafe(player: LocalPlayer, target: PathPoint): Boolean {
        val level = mc.level ?: return true
        val dx = (target.x + 0.5) - player.x
        val dz = (target.z + 0.5) - player.z
        val dist = hypot(dx, dz)
        if (dist < 0.25) return true
        val stepX = floor(player.x + (dx / dist) * 0.9).toInt()
        val stepZ = floor(player.z + (dz / dist) * 0.9).toInt()
        val feetY = floor(player.y + 0.1).toInt()
        if (!level.hasChunk(stepX shr 4, stepZ shr 4)) return false
        val feetPos = BlockPos(stepX, feetY, stepZ)
        val headPos = BlockPos(stepX, feetY + 1, stepZ)
        val feetState = level.getBlockState(feetPos)
        val headState = level.getBlockState(headPos)
        val stepHazard = isHazardBlock(feetState) || isHazardBlock(headState)
        val twoHighWall = !feetState.getCollisionShape(level, feetPos).isEmpty &&
            !headState.getCollisionShape(level, headPos).isEmpty
        if (stepHazard || twoHighWall) return false
        return isDropSafe(level, stepX, feetY, stepZ)
    }
}

internal fun adaptBoatRotationLimits(strictness: AdaptStrictness): Pair<Float, Float> = when (strictness) {
    AdaptStrictness.CONSERVATIVE -> 22f to 16f
    AdaptStrictness.BALANCED -> 35f to 24f
    AdaptStrictness.ANARCHY_LOOSE -> 55f to 36f
}

/**
 * Clamps per-tick boat yaw and pitch deltas along the shortest arc when Anti-Cheat Active Adapt is ON.
 */
@Suppress("LongParameterList")
internal fun smoothBoatRotation(
    currentYaw: Float,
    currentPitch: Float,
    targetYaw: Float,
    targetPitch: Float,
    adaptEnabled: Boolean,
    maxYawStep: Float = 35f,
    maxPitchStep: Float = 24f,
): Rotation {
    val safeTargetPitch = targetPitch.coerceIn(-89f, 89f)
    if (!adaptEnabled) return Rotation(targetYaw, safeTargetPitch)
    val yawDelta = BoatModel.wrapDegrees(targetYaw - currentYaw).coerceIn(-maxYawStep, maxYawStep)
    val pitchDelta = (safeTargetPitch - currentPitch).coerceIn(-maxPitchStep, maxPitchStep)
    val nextYaw = BoatModel.wrapDegrees(currentYaw + yawDelta)
    val nextPitch = (currentPitch + pitchDelta).coerceIn(-89f, 89f)
    return Rotation(nextYaw, nextPitch)
}

private fun simulateBoatAtPlayer(
    player: LocalPlayer,
    level: net.minecraft.client.multiplayer.ClientLevel,
    ticks: Int,
): BoatSimResult {
    val boat = player.vehicle as? AbstractBoat
    val x = boat?.x ?: player.x
    val y = boat?.y ?: player.y
    val z = boat?.z ?: player.z
    val vx = boat?.deltaMovement?.x ?: player.deltaMovement.x
    val vz = boat?.deltaMovement?.z ?: player.deltaMovement.z
    val yaw = boat?.yRot ?: player.yRot
    val refY = floor(y + 0.55).toInt()
    val worldView = BoatWorldView(level, refY)
    val rawSurf = worldView.surfaceAt(floor(x).toInt(), refY, floor(z).toInt())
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
    return BoatVelocitySimulator.simulateForward(state, yaw, ticks.coerceIn(1, 200), simWorld)
}

@Suppress("LongParameterList")
private fun computeBoatDriveDecision(
    boat: AbstractBoat,
    state: BoatPhysicsState,
    waypoints: List<PathPoint>,
    worldView: BoatWorldView,
    config: BoatConfig,
    activeSpan: BoatSpan?,
    forceBrake: Boolean,
): Pair<BoatInput, BoatSimResult> {
    val mppi = TungstenEngine.stepBoatMppi(boat, state.deltaRotation, state.surface, waypoints)
    val brakeAtEnd = !config.racecarMode && activeSpan != null
    val distToSpanEnd = activeSpan?.waypoints?.lastOrNull()?.let {
        hypot((it.x + 0.5) - boat.x, (it.z + 0.5) - boat.z)
    } ?: Double.MAX_VALUE
    val (_, brakeDist) = if (brakeAtEnd) {
        BoatVelocitySimulator.simulateBraking(
            initial = state,
            world = worldView,
            safeSpeedBlocksPerTick = BoatMachine.SAFE_DISMOUNT_SPEED_BPT,
            maxTicks = 120,
        )
    } else {
        0 to 0.0
    }
    val inTerminalApproach = brakeAtEnd && (forceBrake || distToSpanEnd <= maxOf(12.0, brakeDist + 4.0))
    val fallback = BoatDriftController(config.driftAggression, brakeAtSpanEnd = brakeAtEnd)
        .control(state, waypoints, worldView)
    val rawDrive = if (!inTerminalApproach && mppi != null && !mppi.allUnsafe) {
        val ctrl = mppi.action
        BoatInput(
            up = ctrl.forward > 0,
            down = ctrl.forward < 0,
            left = ctrl.paddleLeft || ctrl.strafe < 0,
            right = ctrl.paddleRight || ctrl.strafe > 0,
            targetYaw = state.yaw + ctrl.yawDelta,
        )
    } else {
        fallback
    }
    val drive = if (forceBrake) rawDrive.copy(up = false, down = true) else rawDrive
    val sim = BoatVelocitySimulator.simulateForward(state, drive.targetYaw, 20, worldView)
    val finalSim = if (brakeDist > sim.stoppingDistanceBlocks) {
        sim.copy(stoppingDistanceBlocks = brakeDist)
    } else {
        sim
    }
    return drive to finalSim
}
