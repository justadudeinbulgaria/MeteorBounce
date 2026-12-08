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
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * Per-dimension altitude, hazard band, void floor, and native pathfinder configuration for [ElytraPilot].
 */
@Suppress("LongParameterList")
data class DimensionFlightProfile(
    val dimensionKey: String,
    val nativeDimension: Int,
    val cruiseY: Int,
    val lowYWorld: Int,
    val lowFactor: Double,
    val minSafeY: Int,
    val takeoffPitch: Float,
    val openSky: Boolean = !dimensionKey.endsWith("the_nether"),
)

object DimensionProfiles {

    private const val OVERWORLD_MIN_CRUISE_Y = 140
    private const val OVERWORLD_CLIMB_ABOVE_START = 32
    private const val NETHER_CRUISE_Y = 96
    private const val NETHER_LOW_Y_WORLD = 36
    private const val NETHER_LOW_FACTOR = 4.0
    const val NETHER_ROOF_Y = 128
    private const val NETHER_ROOF_MIN_CRUISE_Y = 144
    private const val NETHER_ROOF_CLIMB_ABOVE_START = 16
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
    internal const val MIN_CHUNK_PACE_LOOKAHEAD = 24.0
    internal const val CHUNK_PACE_LOOKAHEAD_TICKS = 30.0
    private const val CHUNK_SAMPLE_STEP = 16.0
    private const val CHUNK_PACE_MIN_SPEED = 0.15
    internal const val CHUNK_PACE_ORBIT_CUSHION = 16.0
    private const val ORBIT_BANK_DEG = 55f
    private const val ORBIT_CLIMB_PITCH = -20f
    private const val ORBIT_HOLD_PITCH = -10f

    val NETHER_DEFAULT = DimensionFlightProfile(
        dimensionKey = "minecraft:the_nether",
        nativeDimension = NetherPathfinder.DIMENSION_NETHER,
        cruiseY = NETHER_CRUISE_Y,
        lowYWorld = NETHER_LOW_Y_WORLD,
        lowFactor = NETHER_LOW_FACTOR,
        minSafeY = 4,
        takeoffPitch = -30f,
        openSky = false,
    )

    fun forDimension(dimensionKey: String, minY: Int, maxY: Int, startY: Int): DimensionFlightProfile = when {
        dimensionKey.endsWith("the_nether") -> netherProfile(dimensionKey, minY, maxY, startY)
        dimensionKey.endsWith("the_end") -> DimensionFlightProfile(
            dimensionKey = dimensionKey,
            nativeDimension = NetherPathfinder.DIMENSION_END,
            cruiseY = maxOf(END_MIN_CRUISE_Y, startY + END_CLIMB_ABOVE_START).coerceAtMost(maxY - TOP_MARGIN),
            lowYWorld = END_LOW_Y_WORLD,
            lowFactor = END_LOW_FACTOR,
            minSafeY = END_MIN_SAFE_Y,
            takeoffPitch = -32f,
            openSky = true,
        )
        dimensionKey.endsWith("overworld") -> DimensionFlightProfile(
            dimensionKey = dimensionKey,
            nativeDimension = NetherPathfinder.DIMENSION_OVERWORLD,
            cruiseY = maxOf(OVERWORLD_MIN_CRUISE_Y, startY + OVERWORLD_CLIMB_ABOVE_START).coerceAtMost(maxY - TOP_MARGIN),
            lowYWorld = minY,
            lowFactor = 1.0,
            minSafeY = minY + 4,
            takeoffPitch = -35f,
            openSky = true,
        )
        else -> DimensionFlightProfile(
            dimensionKey = dimensionKey,
            nativeDimension = NetherPathfinder.DIMENSION_OVERWORLD,
            cruiseY = maxOf(minY + (maxY - minY) / 2, startY + 24).coerceIn(minY + 16, maxY - 16),
            lowYWorld = minY,
            lowFactor = 1.0,
            minSafeY = minY + 4,
            takeoffPitch = -30f,
            openSky = true,
        )
    }

    private fun netherProfile(dimensionKey: String, minY: Int, maxY: Int, startY: Int): DimensionFlightProfile {
        val onNetherRoof = startY >= NETHER_ROOF_Y && maxY > NETHER_ROOF_Y + TOP_MARGIN
        if (onNetherRoof) {
            val roofCruise = maxOf(NETHER_ROOF_MIN_CRUISE_Y, startY + NETHER_ROOF_CLIMB_ABOVE_START)
                .coerceIn(NETHER_ROOF_Y + APPROACH_ABOVE_TARGET, maxY - TOP_MARGIN)
            return DimensionFlightProfile(
                dimensionKey = dimensionKey,
                nativeDimension = NetherPathfinder.DIMENSION_OVERWORLD,
                cruiseY = roofCruise,
                lowYWorld = NETHER_ROOF_Y,
                lowFactor = 1.0,
                minSafeY = NETHER_ROOF_Y,
                takeoffPitch = -35f,
                openSky = true,
            )
        }
        return DimensionFlightProfile(
            dimensionKey = dimensionKey,
            nativeDimension = NetherPathfinder.DIMENSION_NETHER,
            cruiseY = NETHER_CRUISE_Y.coerceIn(minY + 16, minOf(120, maxY - 8)),
            lowYWorld = NETHER_LOW_Y_WORLD,
            lowFactor = NETHER_LOW_FACTOR,
            minSafeY = minY + 4,
            takeoffPitch = -30f,
            openSky = false,
        )
    }

    /**
     * Picks the destination Y passed to the 3D octree route search so Overworld/End/Nether-roof flights
     * glide straight into `targetY + 8` (or terrain `surfaceY + 8`) rather than climbing 30–60 blocks up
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
            return resolveNetherGoalY(profile, targetY, startY, maxY)
        }
        val raw = when {
            targetY != null -> targetY + APPROACH_ABOVE_TARGET
            surfaceY != null -> surfaceY + APPROACH_ABOVE_TARGET
            else -> startY + UNLOADED_APPROACH_ABOVE_START
        }
        return raw.coerceIn(profile.minSafeY + 8, maxY - TOP_MARGIN)
    }

    private fun resolveNetherGoalY(
        profile: DimensionFlightProfile,
        targetY: Int?,
        startY: Int,
        maxY: Int,
    ): Int {
        if (profile.openSky) {
            val raw = if (targetY != null && targetY >= NETHER_ROOF_Y) {
                targetY + APPROACH_ABOVE_TARGET
            } else {
                maxOf(profile.cruiseY, startY + APPROACH_ABOVE_TARGET)
            }
            return raw.coerceIn(profile.minSafeY + APPROACH_ABOVE_TARGET, maxY - TOP_MARGIN)
        }
        return when {
            targetY != null && startY >= NETHER_ROOF_Y && targetY >= NETHER_ROOF_Y -> targetY + APPROACH_ABOVE_TARGET
            targetY != null -> (targetY + APPROACH_ABOVE_TARGET).coerceIn(profile.minSafeY + 8, minOf(120, maxY - 8))
            startY >= NETHER_ROOF_Y -> startY + APPROACH_ABOVE_TARGET
            else -> profile.cruiseY
        }
    }

    /**
     * Scales unloaded-chunk lookahead distance by horizontal speed (`max(24.0, speedBpt * 30.0)`)
     * so fast gliding or boosted flight detects chunk boundaries well before hitting them.
     */
    fun chunkPaceLookaheadBlocks(horizSpeedBpt: Double): Double {
        val safeSpeed = if (horizSpeedBpt.isFinite() && horizSpeedBpt > 0.0) horizSpeedBpt else 0.0
        return maxOf(MIN_CHUNK_PACE_LOOKAHEAD, safeSpeed * CHUNK_PACE_LOOKAHEAD_TICKS)
    }

    /**
     * Checks that every chunk along the speed-scaled lookahead ray (from 16 blocks out to
     * [chunkPaceLookaheadBlocks]) is loaded.
     */
    fun areAheadChunksLoaded(
        state: FlightState,
        goalYaw: Float,
        isChunkLoaded: (chunkX: Int, chunkZ: Int) -> Boolean,
    ): Boolean {
        val horizSpeed = state.motion.horizontalLength()
        val lookahead = chunkPaceLookaheadBlocks(horizSpeed)
        val rad = Math.toRadians(goalYaw.toDouble())
        val dirX = if (horizSpeed > CHUNK_PACE_MIN_SPEED) state.motion.x / horizSpeed else -sin(rad)
        val dirZ = if (horizSpeed > CHUNK_PACE_MIN_SPEED) state.motion.z / horizSpeed else cos(rad)
        var dist = CHUNK_SAMPLE_STEP
        while (dist < lookahead) {
            val sx = floor(state.pos.x + dirX * dist).toInt()
            val sz = floor(state.pos.z + dirZ * dist).toInt()
            if (!isChunkLoaded(sx shr 4, sz shr 4)) return false
            dist += CHUNK_SAMPLE_STEP
        }
        val endX = floor(state.pos.x + dirX * lookahead).toInt()
        val endZ = floor(state.pos.z + dirZ * lookahead).toInt()
        return isChunkLoaded(endX shr 4, endZ shr 4)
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

    /**
     * Holds a safe orbiting glide inside already-loaded chunks while waiting for chunks ahead to load.
     * When altitude approaches `profile.minSafeY + 16`, climbs gently along the loaded orbit heading
     * (optionally using a firework if [allowClimbBoost] confirms clear space) instead of dropping
     * out of chunk pacing and boosting blind toward unloaded terrain.
     */
    fun chunkPaceOrbitCommand(
        state: FlightState,
        goalYaw: Float,
        aheadChunkLoaded: Boolean,
        profile: DimensionFlightProfile,
        orbitClockwise: Boolean = true,
        allowClimbBoost: Boolean = true,
    ): FlightCommand? {
        if (aheadChunkLoaded) return null
        val horizSpeed = state.motion.horizontalLength()
        val headingYaw = if (horizSpeed > CHUNK_PACE_MIN_SPEED) {
            Math.toDegrees(atan2(-state.motion.x, state.motion.z)).toFloat()
        } else {
            goalYaw
        }
        val bank = if (orbitClockwise) ORBIT_BANK_DEG else -ORBIT_BANK_DEG
        val orbitYaw = FlightModel.wrapDegrees(headingYaw + bank)
        val safeFloorY = profile.minSafeY + CHUNK_PACE_ORBIT_CUSHION
        if (state.pos.y <= safeFloorY) {
            val useBoost = allowClimbBoost && state.boostTicks <= 0 && state.fireworks > PilotMachine.DEFAULT_RESERVE
            val pitch = if (useBoost || state.boostTicks > 0) ORBIT_CLIMB_PITCH else ORBIT_HOLD_PITCH
            return FlightCommand(yaw = orbitYaw, pitch = pitch, useFirework = useBoost, crashSpeed = 0.0)
        }
        return FlightCommand(yaw = orbitYaw, pitch = CHUNK_PACE_PITCH, useFirework = false, crashSpeed = 0.0)
    }
}
