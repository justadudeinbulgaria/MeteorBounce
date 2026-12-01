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

enum class BoatSurface {
    LAND,
    WATER_SOURCE,
    WATER_FLOWING,
    ICE,
    BLUE_ICE;

    val isIce: Boolean
        get() = this == ICE || this == BLUE_ICE

    val isBoatable: Boolean
        get() = this == WATER_SOURCE || isIce
}

data class BoatConfig(
    val enabled: Boolean = true,
    val racecarMode: Boolean = false,
    val waterTriggerBlocks: Int = 150,
    val iceTriggerBlocks: Int = 75,
    val detourPercent: Int = 25,
    val lowerWaterSwitchBlocks: Int = 75,
    val stealRadius: Int = 50,
    val autoBreakCollect: Boolean = true,
    val driftAggression: Int = 100
)

data class PathPoint(val x: Int, val y: Int, val z: Int)

fun interface SurfaceQuery {
    fun surfaceAt(x: Int, y: Int, z: Int): BoatSurface

    fun lowerWaterRun(x: Int, y: Int, z: Int, goalX: Int, goalZ: Int, maxCheck: Int): Int = 0
}

data class BoatSpan(
    val startIndex: Int,
    val endIndex: Int,
    val waypoints: List<PathPoint>,
    val primarySurface: BoatSurface,
    val endsAtUphillOrCurrent: Boolean
)
