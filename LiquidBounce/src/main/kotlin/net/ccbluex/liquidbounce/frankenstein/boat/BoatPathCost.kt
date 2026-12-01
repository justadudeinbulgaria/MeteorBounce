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

object BoatPathCost {

    private const val TURN_PENALTY_ICE = 0.35
    private const val UPHILL_REPOSITION_PENALTY = 1.65
    private const val FLOWING_CURRENT_PENALTY = 1.85
    private const val ICE_SPEED_DISCOUNT = 0.85

    @Suppress("LongParameterList")
    fun stepMultiplier(
        prevX: Int,
        prevZ: Int,
        hasPrev: Boolean,
        srcX: Int,
        srcY: Int,
        srcZ: Int,
        destX: Int,
        destY: Int,
        destZ: Int,
        goalX: Int,
        goalZ: Int,
        config: BoatConfig,
        boatAvailable: Boolean,
        world: SurfaceQuery
    ): Double {
        if (!config.enabled || !boatAvailable) return 1.0
        val destSurf = world.surfaceAt(destX, destY, destZ)
        if (destSurf == BoatSurface.LAND) return 1.0

        val srcSurf = world.surfaceAt(srcX, srcY, srcZ)
        val detourFactor = 1.0 + config.detourPercent.coerceAtLeast(0) / 100.0

        if (destSurf == BoatSurface.WATER_FLOWING) {
            return detourFactor * FLOWING_CURRENT_PENALTY
        }

        var factor = if (destSurf.isIce) ICE_SPEED_DISCOUNT else detourFactor
        if (destSurf.isIce && hasPrev && isDirectionChange(prevX, prevZ, srcX, srcZ, destX, destZ)) {
            factor += TURN_PENALTY_ICE
        }
        if (destY > srcY && (srcSurf.isBoatable || destSurf.isBoatable)) {
            factor *= UPHILL_REPOSITION_PENALTY
        }
        if (switchesToLowerWater(srcSurf, destSurf, srcY, destY, destX, destZ, goalX, goalZ, config, world)) {
            factor = ICE_SPEED_DISCOUNT * 0.9
        }
        return factor
    }

    private fun isDirectionChange(
        prevX: Int,
        prevZ: Int,
        srcX: Int,
        srcZ: Int,
        destX: Int,
        destZ: Int
    ): Boolean = (srcX - prevX) != (destX - srcX) || (srcZ - prevZ) != (destZ - srcZ)

    @Suppress("LongParameterList")
    private fun switchesToLowerWater(
        srcSurf: BoatSurface,
        destSurf: BoatSurface,
        srcY: Int,
        destY: Int,
        destX: Int,
        destZ: Int,
        goalX: Int,
        goalZ: Int,
        config: BoatConfig,
        world: SurfaceQuery
    ): Boolean {
        if (!srcSurf.isIce || destSurf != BoatSurface.WATER_SOURCE || destY >= srcY) return false
        return world.lowerWaterRun(destX, destY, destZ, goalX, goalZ, config.lowerWaterSwitchBlocks) >=
            config.lowerWaterSwitchBlocks
    }
}
