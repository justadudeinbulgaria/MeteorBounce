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

import net.minecraft.core.BlockPos
import kotlin.math.min

object BoatBaritoneBridge {

    private const val MAX_FORWARD_LOOKAHEAD = 64

    data class CostContext(
        val goalX: Int,
        val goalZ: Int,
        val config: BoatConfig,
        val boatAvailable: Boolean,
        val world: SurfaceQuery
    )

    data class PilotRuntimeState(
        val active: Boolean,
        val playerX: Double,
        val playerZ: Double,
        val playerY: Double = Double.NaN
    )

    @Volatile
    private var costContext: CostContext? = null

    @Volatile
    private var runtimeStateProvider: (() -> PilotRuntimeState)? = null

    @Volatile
    private var testPilotState: PilotRuntimeState? = null

    @JvmStatic
    fun setCostContext(ctx: CostContext?) {
        costContext = ctx
    }

    @JvmStatic
    fun setRuntimeStateProvider(provider: (() -> PilotRuntimeState)?) {
        runtimeStateProvider = provider
    }

    @JvmStatic
    fun setTestPilotState(active: Boolean, playerX: Double, playerZ: Double) {
        testPilotState = PilotRuntimeState(active = active, playerX = playerX, playerZ = playerZ)
    }

    @JvmStatic
    fun clearOverrideState() {
        costContext = null
        testPilotState = null
    }

    @JvmStatic
    fun isCostActive(): Boolean {
        val ctx = costContext ?: return false
        return ctx.config.enabled && ctx.boatAvailable
    }

    @JvmStatic
    fun isPilotControllingInput(): Boolean {
        val state = testPilotState ?: runCatching { runtimeStateProvider?.invoke() }.getOrNull() ?: return false
        return state.active
    }

    @JvmStatic
    @Suppress("LongParameterList")
    fun adjustStepCost(
        prevX: Int,
        prevZ: Int,
        hasPrev: Boolean,
        srcX: Int,
        srcY: Int,
        srcZ: Int,
        destX: Int,
        destY: Int,
        destZ: Int,
        baseCost: Double
    ): Double {
        val ctx = costContext ?: return baseCost
        return runCatching {
            val mult = BoatPathCost.stepMultiplier(
                prevX = prevX,
                prevZ = prevZ,
                hasPrev = hasPrev,
                srcX = srcX,
                srcY = srcY,
                srcZ = srcZ,
                destX = destX,
                destY = destY,
                destZ = destZ,
                goalX = ctx.goalX,
                goalZ = ctx.goalZ,
                config = ctx.config,
                boatAvailable = ctx.boatAvailable,
                world = ctx.world
            )
            baseCost * mult
        }.getOrDefault(baseCost)
    }

    @JvmStatic
    fun overridePathExecutorTick(positions: List<BlockPos>, currentPathPosition: Int): Int {
        val state = testPilotState ?: runCatching { runtimeStateProvider?.invoke() }.getOrNull() ?: return -1
        if (!state.active || positions.size < 2) {
            return -1
        }
        val maxIdx = positions.size - 2
        val startIdx = currentPathPosition.coerceIn(0, maxIdx)
        val endIdx = min(maxIdx, startIdx + MAX_FORWARD_LOOKAHEAD)
        val maxAllowedY = if (!state.playerY.isNaN()) kotlin.math.floor(state.playerY + 0.5).toInt() else Int.MAX_VALUE
        var bestIdx = startIdx
        var bestDistSq = Double.MAX_VALUE
        for (i in startIdx..endIdx) {
            val pos = positions[i]
            if (i > startIdx && pos.y > maxAllowedY) {
                break
            }
            val dx = (pos.x + 0.5) - state.playerX
            val dz = (pos.z + 0.5) - state.playerZ
            val distSq = dx * dx + dz * dz
            if (distSq < bestDistSq) {
                bestDistSq = distSq
                bestIdx = i
            }
        }
        return bestIdx
    }
}
