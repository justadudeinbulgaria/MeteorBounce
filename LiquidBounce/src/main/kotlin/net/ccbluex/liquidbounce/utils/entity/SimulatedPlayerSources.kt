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

package net.ccbluex.liquidbounce.utils.entity

import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativePlayerTickSimulator
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeSimulationGate
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.LocalInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.PredictionInputTracker
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.Trajectory
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.legacySnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.physicsState
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.simulatedInputOf
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.player
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3

/** Where a [SimulatedPlayerCache]'s snapshots come from. Called under the cache's write lock. */
internal interface SnapshotSource {
    /** Appends to [steps] (index 0 = the start) until it holds index [ticks]. */
    fun extend(steps: MutableList<SimulatedPlayerSnapshot>, ticks: Int)
}

/** A longer rollout of the same subject and phase on request; null when none can be had (then the JVM continues). */
internal fun interface TrajectoryProvider {
    fun fetch(ticks: Int): Trajectory?
}

/** The JVM side of a legacy cache: today's simulation from scratch, or continuing where a rollout ended. */
internal interface LegacyJvm {
    /**
     * What, besides subject, phase and generations, the game-thread simulation depends on (its per-epoch memo key);
     * null when nothing else.
     */
    val memoKey: Any? get() = null

    /**
     * Game thread, local player: this simulation over the service's resolved [input] for the asked phase, the same
     * control and movement yaw the service's own JVM rollout uses. Subjects without a resolved input return this.
     */
    fun resolved(input: LocalInput): LegacyJvm = this

    /** [allowNative] false: the JVM simulator only, even where the native path is available. */
    fun cache(allowNative: Boolean): SimulatedPlayerCache?

    /** A simulator standing in [state], [ticksAdvanced] ticks into the rollout; null when there is no player. */
    fun continueFrom(state: PlayerPhysicsSnapshot, ticksAdvanced: Int): SimulatedPlayer?
}

/**
 * The local player as `PlayerSimulationCache` simulates it on the JVM. On the game thread the legacy predictor binds
 * it to the service's resolved input ([resolved], [ResolvedLocalJvm]); unbound it is the off-thread simulation.
 */
internal object LocalPlayerJvm : LegacyJvm {
    override fun resolved(input: LocalInput): LegacyJvm = ResolvedLocalJvm(input)

    /**
     * Off the game thread (spec §6.4) nothing is dispatched and `player.input` is not read, as with the cache the game
     * thread used to build at MovementInputEvent: the input the last MovementInputEvent ended with, sprint and safe
     * walk from the game thread's final input capture. Unbound on the game thread (no resolved input: not reached
     * through the legacy predictor) it is today's `fromClientPlayer` over `player.input`.
     */
    internal fun input(onGameThread: Boolean): SimulatedPlayer.SimulatedPlayerInput {
        if (onGameThread) {
            val wasd = PredictionInputTracker.inInputDirectional ?: DirectionalInput(player.input)
            return SimulatedPlayer.SimulatedPlayerInput.fromClientPlayer(wasd)
        }
        val last = PredictionInputTracker.lastInput
        val final = PredictionInputTracker.finalControl
        return SimulatedPlayer.SimulatedPlayerInput(
            last?.directional ?: DirectionalInput.NONE, last?.jump == true, final?.sprint == true, last?.sneak == true,
        ).also { it.forceSafeWalk = final?.forceSafeWalk == true }
    }

    private fun simulator(): SimulatedPlayer? {
        mc.player ?: return null
        return SimulatedPlayer.fromClientPlayer(input(mc.isSameThread))
    }

    override fun cache(allowNative: Boolean): SimulatedPlayerCache? =
        simulator()?.let { SimulatedPlayerCache(PlayerSnapshotSource(it, allowNative)) }

    override fun continueFrom(state: PlayerPhysicsSnapshot, ticksAdvanced: Int): SimulatedPlayer? =
        simulator()?.also { it.adoptNativeState(state, ticksAdvanced) }
}

/**
 * The local player simulated with the service's resolved [local] input (spec §5.1, defect 3): WASD, jump, sneak,
 * sprint and forceSafeWalk as `GameJvmPrediction.local` maps them, moving along the resolved movement yaw rather
 * than the camera yaw; no event is dispatched and `player.input` is not read. The start stays today's live player in
 * double precision. Memoised per control and yaw bits.
 */
internal class ResolvedLocalJvm(private val local: LocalInput) : LegacyJvm {
    override val memoKey: Any = Key(local.control, local.yaw.toRawBits())

    private data class Key(val control: NativeControlInput, val yawBits: Int)

    /** The simulator input for [local] (pure). */
    val input: SimulatedPlayer.SimulatedPlayerInput get() = simulatedInputOf(local.control)

    /** The yaw the simulator moves along. */
    val yaw: Float get() = local.yaw

    private fun simulator(): SimulatedPlayer? {
        mc.player ?: return null
        return SimulatedPlayer.fromClientPlayer(input).also { it.yRot = local.yaw }
    }

    override fun cache(allowNative: Boolean): SimulatedPlayerCache? =
        simulator()?.let { SimulatedPlayerCache(PlayerSnapshotSource(it, allowNative)) }

    override fun continueFrom(state: PlayerPhysicsSnapshot, ticksAdvanced: Int): SimulatedPlayer? =
        simulator()?.also { it.adoptNativeState(state, ticksAdvanced) }
}

/** Another player with its guessed input, as `getSimulationForOtherPlayers` simulated it before the service. */
internal class OtherPlayerJvm(private val target: Player) : LegacyJvm {
    private fun simulator() =
        SimulatedPlayer.fromOtherPlayer(target, SimulatedPlayer.SimulatedPlayerInput.guessInput(target))

    override fun cache(allowNative: Boolean): SimulatedPlayerCache =
        SimulatedPlayerCache(PlayerSnapshotSource(simulator(), allowNative))

    override fun continueFrom(state: PlayerPhysicsSnapshot, ticksAdvanced: Int): SimulatedPlayer =
        simulator().also { it.adoptNativeState(state, ticksAdvanced) }
}

/**
 * Snapshots of a service [Trajectory] (spec §6.2). Past its end a longer one is fetched from [provider]; when that
 * fails (another epoch, off-thread without a long enough snapshot entry, the 1200-tick cap, or a rollout that no
 * longer continues the snapshots handed out) the JVM continues from the last state, as [PlayerSnapshotSource] does
 * when the native path is lost. Without a JVM either, the last snapshot is held.
 */
internal class TrajectorySnapshotSource(
    private var trajectory: Trajectory,
    private val provider: TrajectoryProvider?,
    private val jvm: LegacyJvm?,
) : SnapshotSource {
    private var onJvm = false
    private var continuation: SimulatedPlayer? = null

    override fun extend(steps: MutableList<SimulatedPlayerSnapshot>, ticks: Int) {
        if (!onJvm) fromTrajectory(steps, ticks)
        if (steps.size > ticks) return
        if (!onJvm) {
            onJvm = true
            continuation = jvm?.continueFrom(trajectory.physicsState(steps.size - 1), steps.size - 1)
        }
        val sim = continuation
        while (steps.size <= ticks) {
            if (sim == null) {
                steps.add(steps.last())
            } else {
                sim.tick()
                steps.add(SimulatedPlayerSnapshot(sim))
            }
        }
    }

    private fun fromTrajectory(steps: MutableList<SimulatedPlayerSnapshot>, ticks: Int) {
        if (trajectory.ticks < ticks && steps.isNotEmpty()) {
            provider?.fetch(ticks)?.takeIf { it.ticks > trajectory.ticks && continues(it, steps) }?.let { trajectory = it }
        }
        val end = minOf(ticks, trajectory.ticks)
        for (i in steps.size..end) steps.add(trajectory.legacySnapshot(i))
    }

    /** [t] repeats the snapshots already handed out (checked at the last one). */
    private fun continues(t: Trajectory, steps: List<SimulatedPlayerSnapshot>): Boolean =
        t.pos(steps.size - 1) == steps.last().pos
}

/**
 * Today's [SimulatedPlayer] path. Native fast path, decided once (never when not [allowNative]): the whole remaining
 * horizon is rolled forward in one `tungsten_simulate_player_ticks` call through the mirrored world + scene;
 * otherwise the JVM simulator.
 */
internal class PlayerSnapshotSource(
    private val simulatedPlayer: SimulatedPlayer,
    allowNative: Boolean = true,
) : SnapshotSource {
    private val nativeCtx: Long =
        if (allowNative && NativeSimulationGate.canUseForPlayer(simulatedPlayer.simulatedEntity)) {
            TungstenWorldSync.simulationContext()
        } else {
            0L
        }
    private var nativeState: PlayerPhysicsSnapshot? = if (nativeCtx != 0L) simulatedPlayer.nativeState() else null
    private val nativeControl: NativeControlInput? = if (nativeCtx != 0L) simulatedPlayer.nativeControl() else null
    private val start = SimulatedPlayerSnapshot(simulatedPlayer)

    override fun extend(steps: MutableList<SimulatedPlayerSnapshot>, ticks: Int) {
        if (steps.isEmpty()) steps.add(start)
        if (steps.size > ticks || simulateNativeUntil(steps, ticks)) return
        while (steps.size <= ticks) {
            simulatedPlayer.tick()
            steps.add(SimulatedPlayerSnapshot(simulatedPlayer))
        }
    }

    /**
     * Appends native snapshots up to [ticks] (batched at least [NATIVE_MIN_BATCH] ahead). Only on the game
     * thread and only while the context it started with is alive; otherwise the JVM simulator adopts the
     * last native state and continues, so callers always get a gap-free trajectory.
     */
    private fun simulateNativeUntil(steps: MutableList<SimulatedPlayerSnapshot>, ticks: Int): Boolean {
        val start = nativeState ?: return false
        val control = nativeControl ?: return false
        val current = steps.size - 1
        if (!mc.isSameThread || TungstenWorldSync.simulationContext() != nativeCtx) {
            abandonNative(start, current)
            return false
        }
        val batch = maxOf(ticks - current, NATIVE_MIN_BATCH).coerceAtMost(MAX_SIMULATION_TICKS - current)
        val states = NativePlayerTickSimulator.simulateTicks(
            nativeCtx, start, control, batch, ignoreEntityId = simulatedPlayer.simulatedEntity.id,
        )
        if (states.size < batch) {
            abandonNative(start, current)
            return false
        }
        for (s in states) {
            steps.add(
                SimulatedPlayerSnapshot(
                    pos = Vec3(s.x.toDouble(), s.y.toDouble(), s.z.toDouble()),
                    fallDistance = s.fallDistance.toDouble(),
                    velocity = Vec3(s.vx.toDouble(), s.vy.toDouble(), s.vz.toDouble()),
                    onGround = s.onGround,
                    clipLedged = s.clipLedged,
                ),
            )
        }
        nativeState = states.last()
        return steps.size > ticks
    }

    private fun abandonNative(last: PlayerPhysicsSnapshot, current: Int) {
        if (current > 0) {
            simulatedPlayer.adoptNativeState(last, current)
        }
        nativeState = null
    }

    private companion object {
        /** Modules usually ask for 1..20 ticks one at a time; one FFM call covers them all. */
        const val NATIVE_MIN_BATCH = 20
        const val MAX_SIMULATION_TICKS = 60 * 20
    }
}
