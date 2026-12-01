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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.EventState
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.PlayerNetworkMovementTickEvent
import net.ccbluex.liquidbounce.event.events.PlayerSafeWalkEvent
import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativePlayerTickSimulator
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.minecraft.world.phys.Vec3

/** Local player's observed position after this tick's move (Compare mode / telemetry only, never a start). */
internal data class PostMoveSample(val epoch: Long, val pos: Vec3, val velocity: Vec3, val onGround: Boolean)

/**
 * FINAL_INPUT bookkeeping (spec §5.1), apart from the event wiring so the capture rule and the snapshot B hook are
 * testable headless. Game thread only.
 */
internal class FinalInputState {
    /** Runs right after every capture with its source: the service publishes snapshot B here (spec §5.4). */
    var listener: ((String) -> Unit)? = null

    private var epoch = 0L
    private var inputEpoch = -1L
    private var finalEpoch = -1L

    /** The newest capture, possibly from an earlier epoch. Written on the game thread, readable from any. */
    @Volatile var control: NativeControlInput? = null
        private set
    var yaw: Float = 0f
        private set
    /** "sprint-event", "network-tick" (Baritone owns the input) or "none" before the first capture. */
    var source: String = "none"
        private set

    /** [control] when it was captured this epoch. */
    val current: NativeControlInput? get() = control.takeIf { finalEpoch == epoch }

    /** No MovementInputEvent fired and nothing was captured this epoch: the network tick must capture it. */
    val networkFallbackDue: Boolean get() = inputEpoch != epoch && finalEpoch != epoch

    fun beginEpoch(newEpoch: Long) {
        epoch = newEpoch
    }

    /** A MovementInputEvent is being dispatched this epoch. */
    fun markInput() {
        inputEpoch = epoch
    }

    fun publish(c: NativeControlInput, movementYaw: Float, from: String) {
        control = c
        yaw = movementYaw
        source = from
        finalEpoch = epoch
        listener?.invoke(from)
    }
}

/** The input a `MovementInputEvent` ended with (spec §6.4: what off-thread legacy JVM fallbacks simulate). */
internal data class LegacyLocalInput(val directional: DirectionalInput, val jump: Boolean, val sneak: Boolean)

/** Called on the game thread with each POST_MOVE sample (Compare mode). */
internal fun interface PostMoveListener {
    fun onPostMove(sample: PostMoveSample)
}

/**
 * Captures the local player's start state and input at each phase of the tick (spec §5.1). Game thread only;
 * [phase] and the published values are read by the service on the game thread.
 */
internal object PredictionInputTracker : EventListener {

    const val IN_INPUT_PRIORITY: Short = EventPriorityConvention.FIRST_PRIORITY
    const val FINAL_INPUT_PRIORITY: Short = EventPriorityConvention.READ_FINAL_STATE
    /** Runs after every other MovementInputEvent handler: closes the IN_INPUT window. */
    private val IN_INPUT_END_PRIORITY: Short = (EventPriorityConvention.READ_FINAL_STATE - 1).toShort()

    @Volatile var phase: PredictionPhase = PredictionPhase.PRE_TICK
        private set

    private var epoch = 0L
    private var liveInput: MovementInputEvent? = null
    /** FINAL_INPUT capture; its listener publishes snapshot B. */
    val capture = FinalInputState()
    var postMoveListener: PostMoveListener? = null
    private var lastJump = false
    private var lastSneak = false
    private var safeWalkEpoch = -1L
    private var safeWalk = false

    /** Live local start captured at the epoch bump (position also kept in double). */
    var preTickStart: PlayerPhysicsSnapshot? = null
        private set
    var preTickPos: Vec3? = null
        private set

    /** The last FINAL_INPUT of an earlier epoch: what PRE_TICK assumes the player keeps doing. */
    var preTickControl: NativeControlInput? = null
        private set
    /** The movement yaw [preTickControl] was captured with; null before the first FINAL_INPUT. */
    var preTickYaw: Float? = null
        private set

    val finalControl: NativeControlInput? get() = capture.control

    /** [finalControl] when it was captured this epoch; a value from an earlier epoch does not count. */
    val currentFinalControl: NativeControlInput? get() = capture.current

    val finalYaw: Float get() = capture.yaw
    /** "sprint-event" or "network-tick" (Baritone owns the input). */
    val finalInputSource: String get() = capture.source
    var postMove: PostMoveSample? = null
        private set

    /** True while a MovementInputEvent is being dispatched. */
    val inInputActive: Boolean get() = liveInput != null

    /** The phase `PlayerSimulationCache.getSimulationForLocalPlayer` asks for right now (spec §6.2). */
    val legacyPhase: PredictionPhase get() = legacyLocalPhase(inInputActive, currentFinalControl != null)

    /** The dispatching MovementInputEvent's WASD as it stands; null outside the IN_INPUT window. */
    val inInputDirectional: DirectionalInput? get() = liveInput?.directionalInput

    /**
     * The input the newest MovementInputEvent ended with; null before the first. Written on the game thread,
     * readable from any: off-thread legacy JVM fallbacks simulate it without dispatching anything (spec §6.4).
     */
    @Volatile var lastInput: LegacyLocalInput? = null
        private set

    /** The input as it stands in the dispatching MovementInputEvent; null outside the IN_INPUT window. */
    val inInputControl: NativeControlInput?
        get() {
            val ev = liveInput ?: return null
            return control(ev.directionalInput, ev.jump, ev.sneak, mc.player?.isSprinting == true)
        }

    /** The yaw the [inInputControl] keys move along (spec §5.1 movement yaw pairing). */
    val inInputYaw: Float
        get() {
            val camera = mc.player?.yRot ?: 0f
            return runCatching {
                inInputMovementYaw(
                    camera, RotationManager.currentRotation?.yaw ?: Float.NaN,
                    RotationManager.activeRotationTarget?.movementCorrection,
                )
            }.getOrDefault(camera)
        }

    /** Called by [PredictionEpoch] right after the epoch bump. */
    fun beginEpoch(newEpoch: Long) {
        epoch = newEpoch
        capture.beginEpoch(newEpoch)
        phase = PredictionPhase.PRE_TICK
        liveInput = null
        preTickControl = finalControl
        preTickYaw = finalControl?.let { finalYaw }
        val player = mc.player
        preTickStart = player?.let { NativePlayerTickSimulator.snapshotFromPlayer(it, isLocalPlayer = true) }
        preTickPos = player?.position()
    }

    @Suppress("unused")
    private val inputStart = handler<MovementInputEvent>(priority = IN_INPUT_PRIORITY) { ev ->
        liveInput = ev
        capture.markInput()
        phase = PredictionPhase.IN_INPUT
    }

    @Suppress("unused")
    private val inputEnd = handler<MovementInputEvent>(priority = IN_INPUT_END_PRIORITY) { ev ->
        lastJump = ev.jump
        lastSneak = ev.sneak
        lastInput = LegacyLocalInput(ev.directionalInput, ev.jump, ev.sneak)
        liveInput = null
    }

    @Suppress("unused")
    private val finalInput = handler<SprintEvent>(priority = FINAL_INPUT_PRIORITY) { ev ->
        if (ev.source != SprintEvent.Source.INPUT) return@handler
        publishFinal(control(ev.directionalInput, lastJump, lastSneak, ev.sprint), "sprint-event")
    }

    /** Baritone fallback (no MovementInputEvent this epoch) at PRE; POST_MOVE sample at POST. */
    @Suppress("unused")
    private val networkTick = handler<PlayerNetworkMovementTickEvent> { ev ->
        val player = mc.player ?: return@handler
        if (ev.state == EventState.PRE) {
            if (capture.networkFallbackDue) {
                val k = player.input.keyPresses
                publishFinal(
                    control(DirectionalInput(k.forward, k.backward, k.left, k.right), k.jump, k.shift, player.isSprinting),
                    "network-tick",
                )
            }
        } else {
            val sample = PostMoveSample(epoch, player.position(), player.deltaMovement, player.onGround())
            postMove = sample
            phase = PredictionPhase.POST_MOVE
            postMoveListener?.onPostMove(sample)
        }
    }

    /** The phase moves first, so the snapshot B the listener publishes sees this capture as FINAL_INPUT. */
    private fun publishFinal(c: NativeControlInput, source: String) {
        val yaw = runCatching { RotationManager.movementYaw }.getOrElse { mc.player?.yRot ?: 0f }
        phase = PredictionPhase.FINAL_INPUT
        capture.publish(c, yaw, source)
    }

    private fun control(d: DirectionalInput, jump: Boolean, sneak: Boolean, sprint: Boolean): NativeControlInput =
        NativePlayerTickSimulator.controlFromKeys(
            d.forwards, d.backwards, d.left, d.right, jump, sneak, sprint, forceSafeWalk = safeWalkThisEpoch(),
        )

    /**
     * One `PlayerSafeWalkEvent` evaluation per epoch. The epoch is marked before dispatching, so a handler that asks
     * for a prediction gets the cached value instead of recursing.
     */
    private fun safeWalkThisEpoch(): Boolean {
        if (safeWalkEpoch != epoch) {
            safeWalkEpoch = epoch
            safeWalk = evaluateSafeWalk()
        }
        return safeWalk
    }

    /**
     * Fired unguarded, exactly as `SimulatedPlayerInput.fromClientPlayer` and the real movement path do: wrapping it
     * in [net.ccbluex.liquidbounce.frankenstein.modules.SafeWalkReentrancyGuard] would make every handler that uses
     * that guard (SmartUtility's SafeWalkAssist) skip itself.
     */
    internal fun evaluateSafeWalk(): Boolean = EventManager.callEvent(PlayerSafeWalkEvent()).isSafeWalk
}
