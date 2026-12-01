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

import net.minecraft.world.entity.player.Player

/**
 * Thin Kotlin facade over `tungsten_simulate_player_ticks` shared by Tier 1 ([net.ccbluex.liquidbounce.utils.entity.PlayerSimulationCache])
 * and Tier 2 ([net.ccbluex.liquidbounce.frankenstein.thunder.ThunderPredictUtility]).
 */
internal object NativePlayerTickSimulator {

    /** Physics state of [player]; the local player's own velocity is exact, others use their position delta. */
    fun snapshotFromPlayer(player: Player, isLocalPlayer: Boolean): PlayerPhysicsSnapshot =
        WorldScenePacker.observedSnapshot(player, useOwnVelocity = isLocalPlayer)

    /** Movement keys inferred from motion for players whose input is not known. */
    fun guessControl(player: Player): NativeControlInput = WorldScenePacker.guessedControl(player)

    @Suppress("LongParameterList")
    fun controlFromKeys(
        forward: Boolean,
        backward: Boolean,
        left: Boolean,
        right: Boolean,
        jump: Boolean,
        sneak: Boolean,
        sprint: Boolean,
        forceSafeWalk: Boolean = false,
        ignoreLedgeClip: Boolean = false,
    ): NativeControlInput = NativeControlInput(
        forward = (if (forward) 1 else 0) - (if (backward) 1 else 0),
        // Native ABI: -1 = left, +1 = right
        strafe = (if (right) 1 else 0) - (if (left) 1 else 0),
        jump = jump,
        sneak = sneak,
        sprint = sprint,
        paddleLeft = false,
        paddleRight = false,
        boost = false,
        yawDelta = 0f,
        pitchDelta = 0f,
        forceSafeWalk = forceSafeWalk,
        ignoreLedgeClip = ignoreLedgeClip,
    )

    /** Holds [control] for [ticks] ticks; [ignoreEntityId] is the simulated player's own id (no self-push). */
    fun simulateTicks(
        ctx: Long,
        initial: PlayerPhysicsSnapshot,
        control: NativeControlInput,
        ticks: Int,
        ignoreEntityId: Int,
    ): List<PlayerPhysicsSnapshot> =
        TungstenNative.simulatePlayerTicks(ctx, initial, listOf(control), ticks, constantInput = true, ignoreEntityId)
}
