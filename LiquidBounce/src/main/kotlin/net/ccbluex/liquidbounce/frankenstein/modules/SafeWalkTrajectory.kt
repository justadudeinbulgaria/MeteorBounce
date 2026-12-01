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
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativePlayerTickSimulator
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeSimulationGate
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenWorldSync
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.minecraft.client.player.LocalPlayer
import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative

/**
 * Guards `PlayerSafeWalkEvent` handlers against re-entry: building simulated input
 * (`SimulatedPlayerInput.fromClientPlayer`) fires that same event, so a handler that simulates must
 * never be able to recurse into itself (Review Focus #4). Game thread only.
 */
internal object SafeWalkReentrancyGuard {
    private var entered = false

    /** Runs [block] unless a guarded evaluation is already running; returns null when skipped. */
    fun <T> runIfNotEntered(block: () -> T): T? {
        if (entered) return null
        entered = true
        try {
            return block()
        } finally {
            entered = false
        }
    }
}

/**
 * Momentum-aware SafeWalk lookahead: rolls the current keys forward natively for a few ticks (no ledge
 * clamping) and, if that leaves the ground, follows the fall to its landing.
 */
internal object SafeWalkTrajectoryEvaluator {

    /** Falls longer than this many blocks hurt (vanilla safe fall distance). */
    private const val SAFE_FALL_DISTANCE = 3.0f
    private const val FALL_FOLLOW_TICKS = 30

    private val IDLE = NativeControlInput(0, 0, false, false, false, false, false, false, 0f, 0f)

    fun wouldEnterLethalDropOrHazard(
        ctx: Long,
        start: PlayerPhysicsSnapshot,
        control: NativeControlInput,
        minY: Int,
        lookaheadTicks: Int = 6,
    ): Boolean {
        val drive = TungstenNative.simulatePlayerTicks(ctx, start, listOf(control), lookaheadTicks)
        if (drive.isEmpty()) return false
        if (drive.any { isDangerous(it, minY) }) return true
        val last = drive.last()
        if (last.onGround || last.touchingWater) return false
        // Airborne when the lookahead ends: release the keys and see how the fall lands
        val fall = TungstenNative.simulatePlayerTicks(ctx, last, listOf(IDLE), FALL_FOLLOW_TICKS)
        return fall.any { isDangerous(it, minY) }
    }

    /**
     * SmartUtility SafeWalkAssist: 6-tick lookahead with the local player's keys and momentum (e.g. sliding
     * on blue ice), catching edges the static 0.35 / 0.65 m probe is still too close to see. Builds the input
     * directly so no further PlayerSafeWalkEvent is fired.
     */
    fun isLocalMomentumCarryingOffLedge(player: LocalPlayer, minY: Int, input: DirectionalInput): Boolean {
        if (!NativeSimulationGate.canUseForPlayer(player, isLocalPlayer = true)) return false
        val ctx = TungstenWorldSync.simulationContext()
        if (ctx == 0L) return false
        val control = NativePlayerTickSimulator.controlFromKeys(
            forward = input.forwards, backward = input.backwards, left = input.left, right = input.right,
            jump = false, sneak = false, sprint = player.isSprinting, ignoreLedgeClip = true,
        )
        val start = NativePlayerTickSimulator.snapshotFromPlayer(player, isLocalPlayer = true)
        return wouldEnterLethalDropOrHazard(ctx, start, control, minY, lookaheadTicks = 6)
    }

    private fun isDangerous(s: PlayerPhysicsSnapshot, minY: Int): Boolean =
        s.y < minY || s.hitLethalHazard || s.touchedLava || s.fallDamaged ||
            (s.fallDistance > SAFE_FALL_DISTANCE && !s.touchingWater)
}
