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
package net.ccbluex.liquidbounce.frankenstein.elytra

import net.ccbluex.liquidbounce.LiquidBounce.logger
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneGoal
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseCounters
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesService
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.world.level.levelgen.Heightmap
import java.util.concurrent.Executors

/** What the status, the HUD and the debug route show about a flight */
data class PilotStatus(
    val phase: Phase,
    val goal: BlockPos,
    val distance: Double,
    val fireworks: Int,
    val durabilityPercent: Int,
    val margin: Int,
    val owner: String,
)

/**
 * MeteorBounce's own elytra flight: [PilotMachine] decides the phase each tick, [FlightController]
 * the look and fireworks, [ElytraRoute] the route, [LandingSearch] where to come down. Baritone only
 * walks to a take-off spot. Supports Overworld, Nether, End, and custom dimensions.
 */
internal object ElytraPilot : EventListener {

    const val OWNER = "elytra"
    private const val CHUNK_PACE_MIN_CUSHION = 12
    /** Ticks of flight without touching ground before take-off attempts count from zero again */
    private const val SETTLED_TICKS = 100
    private const val NEAR_END_REPLAN_TICKS = 20
    private const val MAX_WALKS = 2
    /** Ticks a new take-off walk gets before Baritone's IDLE counts as the walk being over */
    private const val WALK_SETTLE_TICKS = 20
    private const val BUMP_TICKS = 20
    private const val REPLAN_TICKS = 100
    private const val ROUTE_END_REPLAN = 48.0
    private const val WALK_RADIUS = 32
    private const val JUMP_INTERVAL = 10

    private var machine: PilotMachine? = null
    private var feed: ElytraChunkFeed? = null
    private var route: ElytraRoute? = null
    private var profile: DimensionFlightProfile = DimensionProfiles.NETHER_DEFAULT
    private var controller = FlightController()
    private val landing = PilotLanding()

    var goal: BlockPos? = null
        private set
    private var explicitTargetY: Int? = null
    private var owner = ""
    private var stopRequested = false
    private var pauseRequested = false
    private val attempts = TakeoffAttempts()
    private val climbOut = ClimbOut()
    private var lastJump = -JUMP_INTERVAL
    private var bumpedUntil = 0
    private var bumpReplanPending = false
    private var ticks = 0
    private var lastReplan = 0
    private val cleanupExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MeteorBounce elytra cleanup").apply { isDaemon = true }
    }
    private var lastFirework = -100
    private var lastSpeed = 0.0
    private var airborneSince = 0
    private var walkTries = 0
    private var walking = false
    private var walkStarted = 0
    private var command: FlightCommand? = null

    val active: Boolean get() = machine != null
    val phase: Phase get() = machine?.phase ?: Phase.DONE
    val margin: Int get() = route?.margin ?: -1
    val routeLength: Int get() = route?.current?.size ?: 0
    val maxQueuedSearches: Int get() = route?.maxPending ?: 0
    val contextOpen: Boolean get() = feed != null
    val landingSpot: BlockPos? get() = landing.spot
    val lastCommand: FlightCommand? get() = command

    /** The current or last flight: unplanned ground contacts while flying, and bumps (debug and tests) */
    var groundContacts = 0
        private set
    var bumps = 0
        private set

    /** While flying: the crash the controller cannot avoid (speed at impact), else 0 */
    val crashSpeed: Double get() = command?.crashSpeed ?: 0.0

    /** Starts a flight to (x, z); null when started, otherwise why not */
    fun start(x: Int, z: Int, owner: String, targetY: Int? = null): String? {
        val player = mc.player ?: return "not in a world"
        val level = mc.level ?: return "not in a world"
        if (!ElytraNative.available) return "elytra flight is not supported on this system"
        // The pilot steers through rotations the Baritone module provides
        if (!ModuleBaritone.enabled) return "the Baritone module is off"
        if (PilotItems.fireworks(player) == 0 && PilotItems.allFireworks(player) > 0) return "fireworks must be in the hotbar or off hand"
        val dimKey = level.dimension().identifier().toString()
        val maxY = level.minY + level.height
        val dimProfile = DimensionProfiles.forDimension(dimKey, level.minY, maxY, player.blockY)
        val (newFeed, feedError) = createFeed(level, dimProfile, player)
        if (newFeed == null) return feedError ?: "elytra pathfinder failed to initialize"
        // A flight still going is superseded only after the new feed initializes: a refused start keeps the active flight
        if (active) end("stopped", failed = false)
        profile = dimProfile
        explicitTargetY = targetY
        controller = FlightController(FlightParams(minSafeY = dimProfile.minSafeY.toDouble()))
        feed = newFeed
        route = ElytraRoute(newFeed, level.minY, dimProfile)
        machine = PilotMachine()
        val surfaceY = if (level.chunkSource.hasChunk(x shr 4, z shr 4)) {
            level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z)
        } else {
            null
        }
        goal = BlockPos(x, DimensionProfiles.resolveGoalY(dimProfile, targetY, surfaceY, player.blockY, maxY), z)
        this.owner = owner
        stopRequested = false
        pauseRequested = BaritonePauseArbiter.isPaused
        bumpReplanPending = false
        attempts.settled()
        groundContacts = 0
        bumps = 0
        landing.reset(dimProfile.minSafeY.toDouble())
        walking = false
        walkTries = 0
        lastReplan = ticks
        replan(player)
        return null
    }

    /** Lands at the nearest safe spot: "stopped" ends the flight there, "paused" waits on the ground and resumes */
    fun requestLand(reason: String) {
        if (!active) return
        if (reason == "paused") pauseRequested = true else stopRequested = true
    }

    fun status(): PilotStatus? {
        val g = goal ?: return null
        val player = mc.player ?: return null
        return PilotStatus(phase, g, horizontalDistance(player, g), PilotItems.fireworks(player), PilotItems.wornPercent(player), margin, owner)
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        // A paused singleplayer game stops the world but not the client's ticks: deciding on the frozen state would
        // count jumps that never happen and use rockets that all fire together when the game goes on
        if (mc.isPaused) return@handler
        ticks++
        val m = machine ?: return@handler
        val player = mc.player ?: return@handler end("left the world", failed = true)
        if (player.isDeadOrDying) return@handler end("died", failed = true)
        if (!ModuleBaritone.running) return@handler end("the Baritone module was switched off", failed = true)
        val before = m.phase
        val step = m.next(inputs(player))
        afterStep(player, before, step)
        when (step.phase) {
            Phase.PREPARE -> Unit
            Phase.WALK_TO_TAKEOFF -> walkToTakeoff(player)
            Phase.TAKEOFF -> takeoff(player)
            Phase.CRUISE, Phase.RECOVER -> cruise(player)
            Phase.LAND -> {
                val c = landing.command(player, goal ?: return@handler, !stopRequested && !pauseRequested, state(player))
                command = c
                // Landing uses the reserve rockets when the spot is out of glide reach or to escape terrain
                if (c?.useFirework == true && player.isFallFlying && PilotItems.useFirework(this)) lastFirework = ticks
            }
            Phase.PAUSED -> command = null
            Phase.DONE -> end(step.reason, failed = false)
            Phase.FAILED -> end(step.reason, failed = true)
        }
    }

    /** Bookkeeping between two phases: contacts, bumps, the take-off rocket, the walk, elytra swaps */
    @Suppress("CognitiveComplexMethod")
    private fun afterStep(player: LocalPlayer, before: Phase, step: PilotStep) {
        val wasFlying = before == Phase.CRUISE || before == Phase.RECOVER
        if (wasFlying && player.onGround() && (step.phase == Phase.TAKEOFF || step.phase == Phase.FAILED)) {
            groundContacts++
            attempts.touched()
            logger.info("[Elytra] ground contact at {} motion {} look {} margin {}", player.blockPosition(),
                player.deltaMovement, command, margin)
        }
        if (before == Phase.CRUISE && step.phase == Phase.RECOVER) bumps++
        if (step.redeploy && player.tryToStartFallFlying()) {
            player.connection.send(ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING))
        }
        // Every landing chooses its own spot (a resumed flight must not return to where it paused)
        if (before != Phase.LAND && step.phase == Phase.LAND) landing.reset(profile.minSafeY.toDouble())
        if (before == Phase.TAKEOFF && step.phase == Phase.CRUISE) {
            // A take-off is jump, deploy, rocket — unless stopping/pausing or the rocket would carry the player into terrain
            val look = command
            val level = mc.level
            val clear = look != null && level != null &&
                controller.boostClear(state(player), look.yaw, look.pitch, PilotWorld.flight(level))
            if (!stopRequested && !pauseRequested && clear && PilotItems.useFirework(this)) {
                lastFirework = ticks
            }
            airborneSince = ticks
            // The jump deployed: a touch from here is no failed take-off
            attempts.deployed()
            climbOut.deployed()
        }
        // Jumps and walks count against attempts until the flight has stayed in the air a while; a resume starts afresh
        if (wasFlying && step.phase != Phase.TAKEOFF && ticks - airborneSince >= SETTLED_TICKS ||
            before == Phase.PAUSED && step.phase != Phase.PAUSED
        ) {
            attempts.settled()
            walkTries = 0
        }
        // Leaving the walk (enough room found, or stopped): Baritone must not keep walking under the flight
        if (before == Phase.WALK_TO_TAKEOFF && step.phase != Phase.WALK_TO_TAKEOFF && walking) {
            walking = false
            BaritoneService.stop(OWNER)
        }
        if (step.swapElytra) PilotItems.spareElytra(player, PilotMachine.WORN_PERCENT)?.let { PilotItems.swapElytra(player, it) }
    }

    @Suppress("unused")
    private val rotationHandler = handler<RotationUpdateEvent> {
        val c = command ?: return@handler
        RotationManager.setRotationTarget(pilotTarget(Rotation(c.yaw, c.pitch)), Priority.IMPORTANT_FOR_USAGE_3, ModuleBaritone)
    }

    @Suppress("unused")
    private val worldHandler = handler<WorldChangeEvent> {
        if (active) end("the world changed", failed = true)
    }

    private fun inputs(player: LocalPlayer): PilotInputs {
        val speed = player.deltaMovement.length()
        if (player.isFallFlying && (player.horizontalCollision || lastSpeed - speed > BUMP_SPEED_LOSS)) {
            bumpedUntil = ticks + BUMP_TICKS
            bumpReplanPending = true
        }
        lastSpeed = speed
        val g = goal ?: BlockPos.ZERO
        // Honor all BaritonePauseArbiter holds (both rule pauses and user `.b pause`) and resume when all clear
        pauseRequested = BaritonePauseArbiter.isPaused
        return PilotInputs(
            onGround = player.onGround(),
            flying = player.isFallFlying,
            headroom = PilotWorld.headroom(player.level() as net.minecraft.client.multiplayer.ClientLevel, player),
            bumped = ticks < bumpedUntil,
            distanceToGoal = horizontalDistance(player, g),
            fireworks = PilotItems.fireworks(player),
            durabilityPercent = PilotItems.wornPercent(player),
            spareElytra = PilotItems.spareElytra(player, PilotMachine.WORN_PERCENT) != null,
            stopRequested = stopRequested,
            paused = pauseRequested,
            landingFound = landing.spot != null,
            // Down on the ground or in water, or (never wanted, but final) in lava once the glide ended
            landed = phase == Phase.LAND &&
                touchedDown(player.onGround(), player.isInWater, player.isInLiquid, player.isFallFlying),
            takeoffTries = attempts.jumps,
            groundContacts = attempts.contacts,
            elytraWorn = PilotItems.elytraWorn(player),
            fallDistance = player.fallDistance,
            heightToGoal = heightToTarget(player.y, explicitTargetY),
            inLiquid = player.isInLiquid,
        )
    }

    private fun walkToTakeoff(player: LocalPlayer) {
        command = null
        if (walking) {
            // Baritone's own state, not the status (which shows the flight while the pilot is active); a new goto
            // reads IDLE for a tick or two while its path is computed
            if (BaritoneService.rawProcess == BaritoneProcess.IDLE && ticks - walkStarted >= WALK_SETTLE_TICKS) walking = false
            return
        }
        if (++walkTries > MAX_WALKS) return end("could not reach a take-off spot", failed = true)
        val level = mc.level ?: return
        val spot = PilotWorld.takeoffSpot(level, player.blockPosition(), WALK_RADIUS)
            ?: return end("no take-off spot within $WALK_RADIUS blocks", failed = true)
        walking = BaritoneService.goto(BaritoneGoal.Block(spot.x, spot.y, spot.z), OWNER)
        walkStarted = ticks
        if (!walking) end("could not walk to a take-off spot", failed = true)
    }

    private fun takeoff(player: LocalPlayer) {
        val g = goal ?: return
        val yaw = FlightController.yawTo(position(player), V3(g.x + 0.5, player.y, g.z + 0.5))
        val level = mc.level
        // In the air before the elytra opens, turn to a look the take-off rocket can fly clear of terrain (the
        // profile's pitch first)
        val clear = if (player.onGround() || level == null) {
            null
        } else {
            TakeoffClimb.look(controller, state(player), yaw, PilotWorld.flight(level), profile.takeoffPitch)
        }
        command = clear?.copy(useFirework = false) ?: FlightCommand(yaw, profile.takeoffPitch, false)
        when {
            player.onGround() && ticks - lastJump >= JUMP_INTERVAL -> {
                player.jumpFromGround()
                lastJump = ticks
                attempts.jumped()
            }
            !player.onGround() && player.deltaMovement.y < 0 && player.tryToStartFallFlying() ->
                player.connection.send(ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING))
        }
    }

    private fun cruise(player: LocalPlayer) {
        val level = mc.level ?: return
        val g = goal ?: return
        val pos = position(player)
        val points = route?.current.orEmpty()
        val nearEnd = points.isNotEmpty() && (points.last() - pos).length() < ROUTE_END_REPLAN &&
            horizontalDistance(player, g) > ROUTE_END_REPLAN
        // One search at a time; near the end of a partial route at most once a second
        val due = isCruiseReplanDue(ticks - lastReplan, nearEnd, bumpReplanPending)
        if (due && route?.searching != true) {
            CruiseCounters.replans.incrementAndGet()
            replan(player)
        }
        val path = points.ifEmpty { listOf(pos, V3(g.x + 0.5, pos.y, g.z + 0.5)) }
        val st = state(player)
        val goalYaw = FlightController.yawTo(pos, V3(g.x + 0.5, pos.y, g.z + 0.5))
        val flightWorld = PilotWorld.flight(level)
        // Just off the ground the climb-out comes first: neither the route (or MPPI's corridor along it) nor the chunk
        // pace may hold the glide a block over the floor it took off from
        val climb = climbOut.command(held = stopRequested || pauseRequested) {
            TakeoffClimb.command(controller, st, goalYaw, flightWorld, profile, ticks - airborneSince)
        }
        val paced = if (climb == null && pos.y > profile.minSafeY + CHUNK_PACE_MIN_CUSHION) {
            DimensionProfiles.chunkPaceCommand(st, goalYaw, aheadChunkLoaded(level, st, goalYaw))
        } else {
            null
        }
        val mppiCmd = if (climb == null && paced == null) {
            TungstenEngine.stepElytraMppi(st, path, profile.minSafeY.toFloat())
                ?.takeIf { !it.allUnsafe }
                ?.let { dec ->
                    val yNext = st.yaw + dec.action.yawDelta
                    val pNext = (st.pitch + dec.action.pitchDelta).coerceIn(-89f, 89f)
                    val boostOk = shouldAllowMppiBoost(dec.action.boost, st, controller.params) &&
                        controller.boostClear(st, yNext, pNext, flightWorld)
                    FlightCommand(yNext, pNext, boostOk)
                }
        } else {
            null
        }
        val cmd = climb ?: paced ?: mppiCmd ?: controller.command(st, path, flightWorld)
        command = cmd
        // A stop or pause asked for in the air goes to LAND or PAUSED next tick: no rocket on the way there
        if (cmd.useFirework && !stopRequested && !pauseRequested && PilotItems.useFirework(this)) lastFirework = ticks
    }

    private fun replan(player: LocalPlayer) {
        val r = route ?: return
        var g = goal ?: return
        val level = player.level() as ClientLevel
        if (explicitTargetY == null && level.chunkSource.hasChunk(g.x shr 4, g.z shr 4)) {
            val surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING, g.x, g.z)
            val resolvedY = DimensionProfiles.resolveGoalY(profile, null, surfaceY, player.blockY, level.minY + level.height)
            if (resolvedY != g.y) {
                g = BlockPos(g.x, resolvedY, g.z)
                goal = g
            }
        }
        lastReplan = ticks
        bumpReplanPending = false
        val zones = if (RulesService.groups.zones) RulesService.activeProfile.rules.zones else emptyList()
        // From the ground the route starts where the climb-out takes the flight, not a block over the floor
        val feet = player.blockPosition()
        val from = if (player.onGround() && TakeoffClimb.climbs(profile)) {
            TakeoffClimb.routeStart(PilotWorld.flight(level), feet, FlightController.yawTo(position(player), V3(g.x + 0.5, player.y, g.z + 0.5)))
        } else {
            feet
        }
        r.request(from, g, ZoneRecords.of(zones, RulesService.dimension, level.minY)) { found ->
            if (!found) logger.info("[Elytra] no route from {} to {}", from, g)
        }
    }

    private fun state(player: LocalPlayer): FlightState {
        val boost = FlightController.boostLeft(ticks - lastFirework, PilotItems.rocketAttached(player))
        val (yaw, pitch) = effectiveFlightRotation(RotationManager.currentRotation, player.yRot, player.xRot)
        return FlightState(
            pos = position(player),
            motion = player.deltaMovement.let { V3(it.x, it.y, it.z) },
            yaw = yaw,
            pitch = pitch,
            boostTicks = boost,
            fireworks = PilotItems.fireworks(player),
        )
    }

    private fun end(reason: String?, failed: Boolean) {
        // Arrived (no reason), cancelled (stopped), or short of the goal: the status and the task queue need to know
        val failure = when {
            failed -> reason
            reason == null || reason == "stopped" -> null
            else -> "landed early: $reason"
        }
        BaritoneService.pilotFinished(reached = !failed && reason == null, failure = failure)
        val wasWalking = walking
        val oldRoute = route
        val oldFeed = feed
        command = null
        machine = null
        route = null
        feed = null
        goal = null
        explicitTargetY = null
        bumpReplanPending = false
        walking = false
        // Mark cancelled and unregister chunk listeners immediately on the game thread so contextOpen is
        // false synchronously, then drain worker threads off-thread without stalling rendering.
        if (oldRoute != null || oldFeed != null) {
            oldRoute?.beginClose()
            oldFeed?.beginClose()
            cleanupExecutor.execute {
                val stopped = runCatching { oldRoute?.awaitClose() ?: true }.getOrDefault(false)
                runCatching { oldFeed?.finishClose(free = stopped) }
            }
        }
        if (wasWalking) BaritoneService.stop(OWNER)
        if (failed && reason != null) {
            logger.info("[Elytra] flight failed: {}", reason)
            chat("§c[Elytra]§7 $reason")
        }
    }

    private const val BUMP_SPEED_LOSS = 0.5
}

private fun createFeed(
    level: ClientLevel,
    dimProfile: DimensionFlightProfile,
    player: LocalPlayer,
): Pair<ElytraChunkFeed?, String?> = try {
    val created = ElytraChunkFeed(level, dimProfile.nativeDimension).also {
        it.start(mc.options.renderDistance().get() + 1, player.blockX shr 4, player.blockZ shr 4)
    }
    created to null
} catch (e: LinkageError) {
    logger.warn("[Elytra] failed to load native chunk feed", e)
    null to "elytra pathfinder native library failed to load (${e.javaClass.simpleName})"
} catch (e: Exception) {
    logger.warn("[Elytra] failed to initialize native chunk feed", e)
    null to "elytra pathfinder failed to initialize: ${e.message ?: e.javaClass.simpleName}"
}

internal fun isCruiseReplanDue(ticksSinceReplan: Int, nearEnd: Boolean, bumpPending: Boolean): Boolean =
    ticksSinceReplan >= 100 || nearEnd && ticksSinceReplan >= 20 || bumpPending

internal fun shouldAllowMppiBoost(wantBoost: Boolean, state: FlightState, params: FlightParams): Boolean =
    wantBoost &&
        state.boostTicks <= 0 &&
        state.motion.length() < params.cruiseSpeed &&
        state.fireworks > params.reserve

internal fun effectiveFlightRotation(
    currentRotation: Rotation?,
    playerYaw: Float,
    playerPitch: Float,
): Pair<Float, Float> = (currentRotation?.yaw ?: playerYaw) to (currentRotation?.pitch ?: playerPitch)

/**
 * The look as the pilot's Rotations settings ask, except what would take the glide from it: MovementCorrection Off
 * leaves the glide to the camera, and angle smoothing turns later than its simulations assume (it turns at once)
 */
private fun pilotTarget(rotation: Rotation): RotationTarget {
    val user = ModuleBaritone.ElytraPilotSettings.rotations.toRotationTarget(rotation)
    val correction = if (user.movementCorrection == MovementCorrection.OFF) MovementCorrection.CHANGE_LOOK else user.movementCorrection
    return RotationTarget(rotation, ticksUntilReset = user.ticksUntilReset, resetThreshold = user.resetThreshold, movementCorrection = correction)
}

internal fun position(player: LocalPlayer) = V3(player.x, player.y, player.z)

/** The chunk [CHUNK_PACE_LOOKAHEAD] blocks ahead (along the motion, or the goal when slow) has streamed in */
private fun aheadChunkLoaded(level: ClientLevel, st: FlightState, goalYaw: Float): Boolean {
    val horizSpeed = st.motion.horizontalLength()
    val rad = Math.toRadians(goalYaw.toDouble())
    val dirX = if (horizSpeed > 0.15) st.motion.x / horizSpeed else -kotlin.math.sin(rad)
    val dirZ = if (horizSpeed > 0.15) st.motion.z / horizSpeed else kotlin.math.cos(rad)
    val aheadX = kotlin.math.floor(st.pos.x + dirX * CHUNK_PACE_LOOKAHEAD).toInt()
    val aheadZ = kotlin.math.floor(st.pos.z + dirZ * CHUNK_PACE_LOOKAHEAD).toInt()
    return level.chunkSource.hasChunk(aheadX shr 4, aheadZ shr 4)
}

private const val CHUNK_PACE_LOOKAHEAD = 24.0

internal fun horizontalDistance(player: LocalPlayer, g: BlockPos): Double {
    val dx = g.x + 0.5 - player.x
    val dz = g.z + 0.5 - player.z
    return kotlin.math.sqrt(dx * dx + dz * dz)
}
