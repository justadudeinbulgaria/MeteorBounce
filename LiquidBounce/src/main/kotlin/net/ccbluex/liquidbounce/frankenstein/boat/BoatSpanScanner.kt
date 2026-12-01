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

import kotlin.math.hypot

object BoatSpanScanner {

    private val CARDINAL_OFFSETS = arrayOf(
        intArrayOf(1, 0),
        intArrayOf(-1, 0),
        intArrayOf(0, 1),
        intArrayOf(0, -1)
    )

    fun findNextSpan(
        path: List<PathPoint>,
        fromIndex: Int,
        goal: PathPoint,
        config: BoatConfig,
        world: SurfaceQuery
    ): BoatSpan? {
        if (!config.enabled || fromIndex >= path.size) return null
        var idx = fromIndex.coerceAtLeast(0)
        while (idx < path.size) {
            val firstSurf = world.surfaceAt(path[idx].x, path[idx].y, path[idx].z)
            if (!firstSurf.isBoatable) {
                idx++
                continue
            }
            val span = collectSpan(path, idx, goal, config, world)
            if (span != null) return span
            idx++
        }
        return null
    }

    private fun collectSpan(
        path: List<PathPoint>,
        startIdx: Int,
        goal: PathPoint,
        config: BoatConfig,
        world: SurfaceQuery
    ): BoatSpan? {
        val waypoints = ArrayList<PathPoint>()
        var waterCount = 0
        var iceCount = 0
        var blueIceCount = 0
        var switchedToLowerWater = false
        var endsAtUphillOrCurrent = false
        var endIdx = startIdx

        for (i in startIdx until path.size) {
            val pt = path[i]
            val surf = world.surfaceAt(pt.x, pt.y, pt.z)
            if (isUphillOrCurrentBoundary(surf, i, startIdx, path)) {
                endsAtUphillOrCurrent = true
                break
            }
            if (!surf.isBoatable) {
                break
            }
            val adjusted = adjustIceVsWater(pt, surf, goal, config, world, switchedToLowerWater)
            val adjSurf = world.surfaceAt(adjusted.x, adjusted.y, adjusted.z).takeIf { it.isBoatable } ?: surf
            if (surf.isIce && adjSurf == BoatSurface.WATER_SOURCE) {
                switchedToLowerWater = true
            }
            if (adjSurf.isIce) {
                iceCount++
                if (adjSurf == BoatSurface.BLUE_ICE) blueIceCount++
            } else {
                waterCount++
            }
            waypoints += adjusted
            endIdx = i
        }

        if (!meetsThreshold(waterCount, iceCount, switchedToLowerWater, config)) return null
        val primary = primarySurface(waterCount, iceCount, blueIceCount)
        return BoatSpan(
            startIndex = startIdx,
            endIndex = endIdx,
            waypoints = waypoints,
            primarySurface = primary,
            endsAtUphillOrCurrent = endsAtUphillOrCurrent
        )
    }

    private fun isUphillOrCurrentBoundary(
        surf: BoatSurface,
        index: Int,
        startIdx: Int,
        path: List<PathPoint>
    ): Boolean = surf == BoatSurface.WATER_FLOWING ||
        (surf.isBoatable && index > startIdx && path[index].y > path[index - 1].y)

    private fun meetsThreshold(
        waterCount: Int,
        iceCount: Int,
        switchedToLowerWater: Boolean,
        config: BoatConfig
    ): Boolean {
        val total = waterCount + iceCount
        return iceCount >= config.iceTriggerBlocks ||
            waterCount >= config.waterTriggerBlocks ||
            (switchedToLowerWater && total >= config.lowerWaterSwitchBlocks) ||
            (iceCount > 0 && waterCount > 0 && total >= config.waterTriggerBlocks)
    }

    private fun primarySurface(waterCount: Int, iceCount: Int, blueIceCount: Int): BoatSurface = when {
        blueIceCount > 0 && iceCount >= waterCount -> BoatSurface.BLUE_ICE
        iceCount >= waterCount && iceCount > 0 -> BoatSurface.ICE
        else -> BoatSurface.WATER_SOURCE
    }

    private fun adjustIceVsWater(
        pt: PathPoint,
        surf: BoatSurface,
        goal: PathPoint,
        config: BoatConfig,
        world: SurfaceQuery,
        alreadySwitchedToLowerWater: Boolean = false
    ): PathPoint = when {
        surf == BoatSurface.WATER_SOURCE -> findAdjacentIce(pt, world) ?: pt
        surf.isIce -> findLowerWaterSwitch(pt, goal, config, world, alreadySwitchedToLowerWater) ?: pt
        else -> pt
    }

    private fun findAdjacentIce(pt: PathPoint, world: SurfaceQuery): PathPoint? {
        for (off in CARDINAL_OFFSETS) {
            val nx = pt.x + off[0]
            val nz = pt.z + off[1]
            if (world.surfaceAt(nx, pt.y, nz).isIce) {
                return PathPoint(nx, pt.y, nz)
            }
        }
        return null
    }

    private fun findLowerWaterSwitch(
        pt: PathPoint,
        goal: PathPoint,
        config: BoatConfig,
        world: SurfaceQuery,
        alreadySwitchedToLowerWater: Boolean
    ): PathPoint? {
        val lowerY = pt.y - 1
        for (off in CARDINAL_OFFSETS) {
            val nx = pt.x + off[0]
            val nz = pt.z + off[1]
            if (world.surfaceAt(nx, pt.y, nz) == BoatSurface.WATER_SOURCE) continue
            if (world.surfaceAt(nx, lowerY, nz) != BoatSurface.WATER_SOURCE) continue
            val run = if (alreadySwitchedToLowerWater) {
                config.lowerWaterSwitchBlocks
            } else {
                maxOf(
                    world.lowerWaterRun(nx, lowerY, nz, goal.x, goal.z, config.lowerWaterSwitchBlocks),
                    world.lowerWaterRun(nx, lowerY, nz, goal.x + off[0], goal.z + off[1], config.lowerWaterSwitchBlocks)
                )
            }
            if (run >= config.lowerWaterSwitchBlocks) {
                return PathPoint(nx, lowerY, nz)
            }
        }
        return null
    }

    fun canEngageSpanAtPlayer(
        playerY: Double,
        playerSurface: BoatSurface,
        spanStartY: Int
    ): Boolean {
        if (playerSurface == BoatSurface.WATER_FLOWING) return false
        val currentY = kotlin.math.floor(playerY + 0.5).toInt()
        return currentY >= spanStartY
    }

    fun spanDistance(waypoints: List<PathPoint>): Double {
        if (waypoints.size < 2) return waypoints.size.toDouble()
        var sum = 0.0
        for (i in 1 until waypoints.size) {
            val a = waypoints[i - 1]
            val b = waypoints[i]
            sum += hypot((b.x - a.x).toDouble(), (b.z - a.z).toDouble())
        }
        return sum
    }
}
