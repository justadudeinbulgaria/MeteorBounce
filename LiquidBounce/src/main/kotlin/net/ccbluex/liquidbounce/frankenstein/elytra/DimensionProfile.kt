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

import dev.babbaj.pathfinder.NetherPathfinder

/**
 * Per-dimension altitude, hazard band, void floor, and native pathfinder configuration for [ElytraPilot].
 */
data class DimensionFlightProfile(
    val dimensionKey: String,
    val nativeDimension: Int,
    val cruiseY: Int,
    val lowYWorld: Int,
    val lowFactor: Double,
    val minSafeY: Int,
    val takeoffPitch: Float,
)

object DimensionProfiles {

    private const val OVERWORLD_MIN_CRUISE_Y = 140
    private const val OVERWORLD_CLIMB_ABOVE_START = 32
    private const val NETHER_CRUISE_Y = 96
    private const val NETHER_LOW_Y_WORLD = 36
    private const val NETHER_LOW_FACTOR = 4.0
    private const val END_MIN_CRUISE_Y = 96
    private const val END_CLIMB_ABOVE_START = 24
    private const val END_MIN_SAFE_Y = 24
    private const val END_LOW_Y_WORLD = 48
    private const val END_LOW_FACTOR = 8.0
    private const val TOP_MARGIN = 24
    /** Blocks a route approach keeps over the ground at its end (also the take-off climb's clearance) */
    internal const val APPROACH_ABOVE_TARGET = 8
    private const val UNLOADED_APPROACH_ABOVE_START = 12
    private const val CHUNK_PACE_PITCH = -2.5f

    val NETHER_DEFAULT = DimensionFlightProfile(
        dimensionKey = "minecraft:the_nether",
        nativeDimension = NetherPathfinder.DIMENSION_NETHER,
        cruiseY = NETHER_CRUISE_Y,
        lowYWorld = NETHER_LOW_Y_WORLD,
        lowFactor = NETHER_LOW_FACTOR,
        minSafeY = 4,
        takeoffPitch = -30f,
    )

    fun forDimension(dimensionKey: String, minY: Int, maxY: Int, startY: Int): DimensionFlightProfile = when {
        dimensionKey.endsWith("the_nether") -> DimensionFlightProfile(
            dimensionKey = dimensionKey,
            nativeDimension = NetherPathfinder.DIMENSION_NETHER,
            cruiseY = NETHER_CRUISE_Y.coerceIn(minY + 16, minOf(120, maxY - 8)),
            lowYWorld = NETHER_LOW_Y_WORLD,
            lowFactor = NETHER_LOW_FACTOR,
            minSafeY = minY + 4,
            takeoffPitch = -30f,
        )
        dimensionKey.endsWith("the_end") -> DimensionFlightProfile(
            dimensionKey = dimensionKey,
            nativeDimension = NetherPathfinder.DIMENSION_END,
            cruiseY = maxOf(END_MIN_CRUISE_Y, startY + END_CLIMB_ABOVE_START).coerceAtMost(maxY - TOP_MARGIN),
            lowYWorld = END_LOW_Y_WORLD,
            lowFactor = END_LOW_FACTOR,
            minSafeY = END_MIN_SAFE_Y,
            takeoffPitch = -32f,
        )
        dimensionKey.endsWith("overworld") -> DimensionFlightProfile(
            dimensionKey = dimensionKey,
            nativeDimension = NetherPathfinder.DIMENSION_OVERWORLD,
            cruiseY = maxOf(OVERWORLD_MIN_CRUISE_Y, startY + OVERWORLD_CLIMB_ABOVE_START).coerceAtMost(maxY - TOP_MARGIN),
            lowYWorld = minY,
            lowFactor = 1.0,
            minSafeY = minY + 4,
            takeoffPitch = -35f,
        )
        else -> DimensionFlightProfile(
            dimensionKey = dimensionKey,
            nativeDimension = NetherPathfinder.DIMENSION_OVERWORLD,
            cruiseY = maxOf(minY + (maxY - minY) / 2, startY + 24).coerceIn(minY + 16, maxY - 16),
            lowYWorld = minY,
            lowFactor = 1.0,
            minSafeY = minY + 4,
            takeoffPitch = -30f,
        )
    }

    /**
     * Picks the destination Y passed to the 3D octree route search so Overworld/End flights glide
     * straight into `targetY + 8` (or terrain `surfaceY + 8`) rather than climbing 30–60 blocks up
     * to `cruiseY` right over the destination and spiraling back down. Any hills or trees in between
     * are still cleared automatically by the 3D octree A* search.
     */
    fun resolveGoalY(
        profile: DimensionFlightProfile,
        targetY: Int?,
        surfaceY: Int?,
        startY: Int,
        maxY: Int,
    ): Int {
        if (profile.dimensionKey.endsWith("the_nether")) {
            return when {
                targetY != null && startY >= 128 && targetY >= 128 -> targetY + APPROACH_ABOVE_TARGET
                targetY != null -> (targetY + APPROACH_ABOVE_TARGET).coerceIn(profile.minSafeY + 8, minOf(120, maxY - 8))
                startY >= 128 -> startY + APPROACH_ABOVE_TARGET
                else -> profile.cruiseY
            }
        }
        val raw = when {
            targetY != null -> targetY + APPROACH_ABOVE_TARGET
            surfaceY != null -> surfaceY + APPROACH_ABOVE_TARGET
            else -> startY + UNLOADED_APPROACH_ABOVE_START
        }
        return raw.coerceIn(profile.minSafeY + 8, maxY - TOP_MARGIN)
    }

    /**
     * When the chunk ahead has not streamed in yet, holds a shallow glide at `-2.5°` pitch with
     * rockets suppressed so the pilot never boosts blind into unloaded terrain.
     */
    fun chunkPaceCommand(state: FlightState, goalYaw: Float, aheadChunkLoaded: Boolean): FlightCommand? {
        if (aheadChunkLoaded) return null
        val yaw = FlightModel.compensateSlipYaw(state.motion, goalYaw)
        return FlightCommand(yaw = yaw, pitch = CHUNK_PACE_PITCH, useFirework = false, crashSpeed = 0.0)
    }
}
