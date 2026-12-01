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

import it.unimi.dsi.fastutil.objects.ObjectArrayList
import it.unimi.dsi.fastutil.objects.ObjectImmutableList
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.PredictionInputTracker
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.PredictionPhase
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.Trajectory
import net.ccbluex.liquidbounce.frankenstein.tungsten.prediction.gameLegacyPredictor
import net.minecraft.world.entity.player.Player
import net.minecraft.world.phys.Vec3
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Legacy entry point for player simulations, served by the Tungsten prediction service (spec §6.2). Epoch-keyed memo
 * entries in the service replace the old per-tick clear and the three `MovementInputEvent` rebuilds; each call hands
 * out a fresh [SimulatedPlayerCache] over the service's (memoised) trajectory.
 *
 * On the game thread every call declares prediction interest for what it asked. Off the game thread a call reads the
 * published snapshot, and keeps the JVM simulation it always used while the snapshot does not carry the entry.
 */
object PlayerSimulationCache: EventListener {

    fun getSimulationForOtherPlayers(player: Player): SimulatedPlayerCache =
        gameLegacyPredictor.entityCache(player.id, OtherPlayerJvm(player))

    /**
     * IN_INPUT while a `MovementInputEvent` is being dispatched (the input as it stands when asked), FINAL_INPUT once
     * this tick's final input was captured, PRE_TICK (the live start, last tick's final input) before.
     */
    fun getSimulationForLocalPlayer(): SimulatedPlayerCache =
        gameLegacyPredictor.localCache(PredictionInputTracker.legacyPhase, LocalPlayerJvm)

    /** The local player from the live tick start with its real input (spec §6.1, `PositionExtrapolation`). */
    internal fun getPreTickSimulationForLocalPlayer(): SimulatedPlayerCache =
        gameLegacyPredictor.localCache(PredictionPhase.PRE_TICK, LocalPlayerJvm)
}

class SimulatedPlayerCache internal constructor(private val source: SnapshotSource) {

    /** Today's path: native fast path decided once, else the JVM [SimulatedPlayer]. */
    constructor(simulatedPlayer: SimulatedPlayer) : this(PlayerSnapshotSource(simulatedPlayer))

    /** A finished service rollout; with no game to continue on, its last state is held past the end. */
    internal constructor(trajectory: Trajectory) : this(TrajectorySnapshotSource(trajectory, null, null))

    private val simulationSteps = ObjectArrayList<SimulatedPlayerSnapshot>()
    private val lock = ReentrantReadWriteLock()

    @Volatile
    private var currentSimulationStep = -1

    init {
        lock.write { advance(0) }
    }

    /** Under the write lock. */
    private fun advance(ticks: Int) {
        if (simulationSteps.size > ticks) return
        source.extend(simulationSteps, ticks)
        currentSimulationStep = simulationSteps.size - 1
    }

    fun simulateUntil(ticks: Int) {
        check(ticks >= 0) { "ticks may not be negative" }

        if (currentSimulationStep >= ticks) {
            return
        }

        lock.write { advance(ticks) }
    }

    fun getSnapshotAt(ticks: Int): SimulatedPlayerSnapshot {
        simulateUntil(ticks)

        lock.read {
            return simulationSteps[ticks]
        }
    }

    fun simulate(): Sequence<SimulatedPlayerSnapshot> = sequence {
        var idx = 0

        while (true) {
            yield(getSnapshotAt(idx))

            idx++
        }
    }

    fun getSnapshotsBetween(tickRange: IntRange): List<SimulatedPlayerSnapshot> {
        check(tickRange.last < 60 * 20) { "tried to simulate a player for more than a minute!" }

        simulateUntil(tickRange.last + 1)

        return lock.read {
            ObjectImmutableList(simulationSteps.subList(tickRange.first, tickRange.last + 1))
        }
    }

    fun simulateBetween(tickRange: IntRange): Sequence<SimulatedPlayerSnapshot> {
        check(tickRange.last < 60 * 20) { "tried to simulate a player for more than a minute!" }

        simulateUntil(tickRange.last + 1)

        return sequence {
            for (i in tickRange) {
                yield(getSnapshotAt(i))
            }
        }
    }

}

data class SimulatedPlayerSnapshot(
    val pos: Vec3,
    val fallDistance: Double,
    val velocity: Vec3,
    val onGround: Boolean,
    val clipLedged: Boolean
) {
    constructor(s: SimulatedPlayer): this(
        s.pos,
        s.fallDistance,
        s.deltaMovement,
        s.onGround,
        s.clipLedged
    )
}

/**
 * Yes, this name sucks as [SimulatedPlayerCache] already exists, but I don't know a better name :/
 */
class CachedPlayerSimulation(val simulatedPlayer: SimulatedPlayerCache): PlayerSimulation {
    override val pos: Vec3
        get() = this.simulatedPlayer.getSnapshotAt(this.ticks).pos

    private var ticks = 0

    override fun tick() {
        this.ticks++
    }
}
