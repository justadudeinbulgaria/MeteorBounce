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
package net.ccbluex.liquidbounce.frankenstein.cruise

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone.CruiseSettings
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenExecutor
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.player.LocalPlayer
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket
import net.minecraft.world.item.BlockItem

/**
 * Runs the cruise: follows the phase machine every tick, keeps the view angles and gives the view
 * back to the body when the user gets the controls. It never steers and never sends a rotation.
 */
internal object CruiseController : EventListener {

    /** Who has the view now. Set by the tick handler; a test may put it in a holding phase. */
    @Volatile
    var phase: CruisePhase = CruisePhase.OFF

    /** Where the user looks while the view is held. */
    val angles = CruiseAngles()

    /** The feature that keeps Cruise off although it is switched on (FreeLook, FreeCam), or null. */
    @Volatile
    var blockedBy: String? = null
        private set

    private var phaseSince = 0L

    /**
     * Time spent in the phase as of the end of the last tick. The phase machine and [suppressesEatPause]
     * both read this one value, so they agree on the tick a stopped task is taken back whichever runs first.
     */
    @Volatile
    private var phaseMs = 0L

    @Volatile
    private var disengagePending = false

    /** [BaritoneService.taskEpoch] observed when the user disengaged; a newer epoch breaks out of STOPPED immediately. */
    @Volatile
    private var stoppedAtTaskEpoch: Long = -1L

    /** The view left a holding phase and waits to be written into the body, or dropped. */
    @Volatile
    private var handBackPending = false
    private var ticksWaited = 0

    /** Game thread only, like everything that reads it. */
    private val tripTracker = CruiseTrip()

    /** The cruise that began last started a trip of its own. Game thread only. */
    private var newTrip = true
    private val chaseCamera = ChaseCamera()
    private val chaseHeading = ChaseHeading()

    /** The trip so far; null while no cruise runs. Game thread only. */
    val trip: TripView?
        get() = tripTracker.takeIf { phase != CruisePhase.OFF }?.view()

    /** True while the mouse moves the cruise view and the camera is drawn from it. */
    val viewHeld: Boolean
        get() = phase.holdsView || handBackPending

    private val isNewTaskSinceStop: Boolean
        get() = phase == CruisePhase.STOPPED &&
            stoppedAtTaskEpoch >= 0L &&
            BaritoneService.taskEpoch != stoppedAtTaskEpoch

    /**
     * True while eating must not pause the trip, from the tick on which cruise takes it.
     * False with Cruise off, so the eat pauses work as before.
     */
    val suppressesEatPause: Boolean
        get() = CruiseMachine.suppressesEatPause(CruiseDrive.enabled, phase) ||
            CruiseMachine.engagesThisTick(
                enabled = CruiseDrive.enabled,
                blocked = CruiseDrive.blocker != null,
                driving = CruiseDrive.driving,
                phase = phase,
                phaseMs = phaseMs,
                newTaskStarted = isNewTaskSinceStop,
            )

    /** Ends the trip as `.b stop` does. [source] names what asked: the key, the button or a movement key. */
    fun requestDisengage(source: String) {
        if (phase == CruisePhase.OFF || phase == CruisePhase.STOPPED) return
        stoppedAtTaskEpoch = BaritoneService.taskEpoch
        BaritoneService.queue.stop()
        BaritoneService.stop(BaritoneService.OWNER_USER)
        disengagePending = true
        logger.info("[Cruise] Disengaged by {}", source)
    }

    /** What the card and the REST route show. Game thread only. */
    fun view(): CruiseView = cruiseView(phase, blockedBy, trip, angles)

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player ?: return@handler
        val now = System.currentTimeMillis()
        val inputs = CruiseDrive.read(disengagePending, phaseMs, isNewTaskSinceStop)
        disengagePending = false
        blockedBy = inputs.blockedBy.takeIf { inputs.enabled }

        val next = CruiseMachine.next(phase, inputs)
        if (next != phase) {
            enter(next, player.yRot, player.xRot, now)
        }
        if (handBackPending) {
            handBack(player, next, inputs.driving)
        }
        chase(next)
        // A paused game (the singleplayer menu) still ticks here but moves nothing: the view rests too
        if (!mc.isPaused) {
            angles.follow(heading(player, next), CruiseSettings.chaseCameraDelay * TICKS_PER_SECOND)
        }
        if (next != CruisePhase.OFF) {
            sample(player, next, now)
        }
        phaseMs = now - phaseSince
    }

    @Suppress("unused")
    private val worldHandler = handler<WorldChangeEvent> {
        reset(System.currentTimeMillis())
        chase(CruisePhase.OFF)
    }

    /**
     * The chase camera: third person from behind when a cruise takes the view in first person, and first
     * person again after it. Only the perspective option changes, as V changes it.
     */
    private fun chase(phase: CruisePhase) {
        val options = mc.options
        val inputs = ChaseInputs(CruiseSettings.chaseCamera, phase, newTrip, options.cameraType, CruiseDrive.driving)
        chaseCamera.tick(inputs)?.let { options.cameraType = it }
    }

    /**
     * Where the chase camera looks: along the averaged travel of the player (or the boat it sits in).
     * The travel is sampled on every tick the view is held, so the heading is ready when it is wanted;
     * it is given only while the trip runs (ENGAGED) in third person behind, whoever chose that
     * perspective. In first person, from the front, while landing or waiting, the view follows nothing.
     */
    private fun heading(player: LocalPlayer, phase: CruisePhase): Float? {
        if (!phase.holdsView) return null
        val body = player.vehicle ?: player
        val travel = chaseHeading.sample(body.x - body.xo, body.z - body.zo)
        return travel.takeIf { chaseFollows(CruiseSettings.chaseCamera, phase, mc.options.cameraType) }
    }

    /** Ends the cruise at once. The body of the old world is gone: nothing to hand back to. */
    internal fun reset(now: Long) {
        if (phase != CruisePhase.OFF) {
            tripTracker.end(now)
        }
        phase = CruisePhase.OFF
        handBackPending = false
        disengagePending = false
        stoppedAtTaskEpoch = -1L
        blockedBy = null
        chaseHeading.reset()
    }

    /**
     * Counts the blocks the automation breaks and places; while the user has the controls nothing counts.
     * A block that breaks at once (creative mode, plants, an instant-mine tool) sends no stop action and
     * is not counted.
     */
    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (event.origin != TransferOrigin.OUTGOING || !phase.holdsView) return@handler
        when (val packet = event.packet) {
            is ServerboundUseItemOnPacket ->
                if (mc.player?.getItemInHand(packet.hand)?.item is BlockItem) CruiseCounters.blocksPlaced.incrementAndGet()

            is ServerboundPlayerActionPacket ->
                if (packet.action == ServerboundPlayerActionPacket.Action.STOP_DESTROY_BLOCK) {
                    CruiseCounters.blocksBroken.incrementAndGet()
                }
        }
    }

    /** One reading of the trip per tick while a cruise runs. */
    private fun sample(player: LocalPlayer, phase: CruisePhase, now: Long) {
        val status = BaritoneService.status
        tripTracker.sample(
            TripSample(
                nowMs = now,
                x = player.x,
                y = player.y,
                z = player.z,
                paused = phase == CruisePhase.PAUSED,
                remaining = status.distance,
                etaTicks = status.etaTicks,
                counters = CruiseCounters.read(),
            )
        )
    }

    /**
     * Takes the view when a holding phase begins, and starts the hand-back when one ends. The trip
     * begins when a cruise starts and ends when it is over; after a disengage it ends for good, so the
     * next task is a new trip. Everything a phase change does happens here;
     * it takes the body's [yaw] and [pitch] as plain values, so a test can drive it without a player.
     * It changes no Baritone setting (see [CruiseDrive]).
     */
    internal fun enter(next: CruisePhase, yaw: Float, pitch: Float, now: Long) {
        val held = phase.holdsView
        when {
            phase == CruisePhase.OFF -> newTrip = !tripTracker.begin(BaritoneService.status.owner, now)
            phase == CruisePhase.STOPPED && next == CruisePhase.ENGAGED -> {
                tripTracker.end(now, final = true)
                newTrip = !tripTracker.begin(BaritoneService.status.owner, now)
            }
            next == CruisePhase.OFF -> tripTracker.end(now, final = CruiseMachine.endsTrip(phase))
        }
        if (next == CruisePhase.STOPPED && stoppedAtTaskEpoch < 0L) {
            stoppedAtTaskEpoch = BaritoneService.taskEpoch
        } else if (next != CruisePhase.STOPPED && next != CruisePhase.LANDING) {
            stoppedAtTaskEpoch = -1L
        }
        phase = next
        phaseSince = now
        phaseMs = 0
        when {
            next.holdsView && !held ->
                // With a hand-back still pending the view never left: keep the angles
                if (handBackPending) {
                    handBackPending = false
                } else {
                    angles.seed(yaw, pitch)
                    chaseHeading.reset()
                }

            !next.holdsView && held -> {
                handBackPending = true
                ticksWaited = 0
            }
        }
    }

    /**
     * Gives the view back. It is written into the body only when the user gets the controls; while an
     * automation still steers, the camera simply returns to the body and the body keeps its heading.
     * The write waits for a steering rotation and for a last tick of automation input to end.
     */
    private fun handBack(player: LocalPlayer, phase: CruisePhase, driving: Boolean) {
        val steered = RotationManager.currentRotation != null
        // With the yaw locked the automation moves along the user's own heading: nothing to wait for
        val fed = TungstenExecutor.lastDecision.let { it.shouldOverrideInputs && !it.lockYaw }
        when {
            phase.holdsView -> handBackPending = false
            !CruiseMachine.handBackWrites(phase, driving) -> handBackPending = false
            CruiseAngles.handBackDue(steered, fed, ticksWaited) -> {
                player.yRot = angles.yaw
                player.yRotO = angles.yaw
                player.xRot = angles.pitch
                player.xRotO = angles.pitch
                handBackPending = false
            }

            else -> ticksWaited++
        }
    }

    private const val TICKS_PER_SECOND = 20
}
