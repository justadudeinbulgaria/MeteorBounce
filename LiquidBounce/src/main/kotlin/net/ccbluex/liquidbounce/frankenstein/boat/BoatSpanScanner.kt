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
            val span = collectSpan(
                path = path,
                startIdx = idx,
                goal = goal,
                config = config,
                world = world,
                requireThreshold = true,
            )
            if (span != null) return span
            idx++
        }
        return null
    }

    /**
     * Dynamically advances/extends [current] along [upcoming] as new chunks stream in while riding.
     *
     * Aborts if the anchored node at the player is non-boatable (`LAND` / `WATER_FLOWING`) or steps
     * uphill relative to [current], never skips across barrier nodes, and compares remaining distance
     * from the player's position symmetrically before accepting the extension.
     */
    @Suppress("ReturnCount")
    fun tryExtendSpan(
        current: BoatSpan,
        upcoming: List<PathPoint>,
        playerX: Double,
        playerZ: Double,
        goal: PathPoint,
        config: BoatConfig,
        world: SurfaceQuery,
    ): BoatSpan {
        if (!config.enabled || upcoming.isEmpty()) return current
        val anchorIdx = findNearestAnchorIndex(upcoming, playerX, playerZ) ?: return current
        val anchorPt = upcoming[anchorIdx]
        if (!world.surfaceAt(anchorPt.x, anchorPt.y, anchorPt.z).isBoatable) return current
        val currentAnchor = findNearestWaypoint(current.waypoints, playerX, playerZ)
        if (currentAnchor != null && anchorPt.y > currentAnchor.y) return current
        val continuation = collectSpan(
            path = upcoming,
            startIdx = anchorIdx,
            goal = goal,
            config = config,
            world = world,
            requireThreshold = false,
        ) ?: return current
        if (continuation.waypoints.size < 2) return current
        if (current.waypoints.lastOrNull() == continuation.waypoints.last()) return current
        val remainingOld = remainingSpanDistance(current.waypoints, playerX, playerZ)
        val remainingNew = remainingSpanDistance(continuation.waypoints, playerX, playerZ)
        return if (remainingNew > remainingOld + EXTEND_MIN_GAIN_BLOCKS) continuation else current
    }

    private fun collectSpan(
        path: List<PathPoint>,
        startIdx: Int,
        goal: PathPoint,
        config: BoatConfig,
        world: SurfaceQuery,
        requireThreshold: Boolean = true,
    ): BoatSpan? {
        val builder = SpanBuilder(startIdx)
        for (i in startIdx until path.size) {
            val pt = path[i]
            val surf = world.surfaceAt(pt.x, pt.y, pt.z)
            if (isUphillOrCurrentBoundary(surf, i, startIdx, path)) {
                builder.endsAtUphillOrCurrent = true
                break
            }
            if (!surf.isBoatable) break
            val adjusted = adjustIceVsWater(pt, surf, goal, config, world, builder.switchedToLowerWater)
            val adjSurf = world.surfaceAt(adjusted.x, adjusted.y, adjusted.z).takeIf { it.isBoatable } ?: surf
            builder.record(surf, adjusted, adjSurf, i)
        }
        if (builder.isEmpty) return null
        val ok = !requireThreshold || meetsThreshold(
            waterCount = builder.waterCount,
            iceCount = builder.iceCount,
            switchedToLowerWater = builder.switchedToLowerWater,
            config = config,
        )
        return if (ok) builder.build() else null
    }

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

private const val EXTEND_ANCHOR_WINDOW = 32
private const val EXTEND_MAX_ANCHOR_DIST = 10.0
private const val EXTEND_MIN_GAIN_BLOCKS = 1.0

private class SpanBuilder(private val startIdx: Int) {
    private val waypoints = ArrayList<PathPoint>()
    var waterCount: Int = 0
        private set
    var iceCount: Int = 0
        private set
    private var blueIceCount: Int = 0
    var switchedToLowerWater: Boolean = false
        private set
    var endsAtUphillOrCurrent: Boolean = false
    private var endIdx: Int = startIdx

    val isEmpty: Boolean
        get() = waypoints.isEmpty()

    fun record(surf: BoatSurface, adjusted: PathPoint, adjSurf: BoatSurface, index: Int) {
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
        endIdx = index
    }

    fun build(): BoatSpan = BoatSpan(
        startIndex = startIdx,
        endIndex = endIdx,
        waypoints = waypoints,
        primarySurface = resolvePrimarySurface(waterCount, iceCount, blueIceCount),
        endsAtUphillOrCurrent = endsAtUphillOrCurrent,
    )
}

private fun findNearestWaypoint(waypoints: List<PathPoint>, playerX: Double, playerZ: Double): PathPoint? =
    waypoints.minByOrNull { hypot((it.x + 0.5) - playerX, (it.z + 0.5) - playerZ) }

private fun isUphillOrCurrentBoundary(
    surf: BoatSurface,
    index: Int,
    startIdx: Int,
    path: List<PathPoint>
): Boolean = surf == BoatSurface.WATER_FLOWING ||
    (surf.isBoatable && index > startIdx && path[index].y > path[index - 1].y)

private fun resolvePrimarySurface(waterCount: Int, iceCount: Int, blueIceCount: Int): BoatSurface = when {
    blueIceCount > 0 && iceCount >= waterCount -> BoatSurface.BLUE_ICE
    iceCount >= waterCount && iceCount > 0 -> BoatSurface.ICE
    else -> BoatSurface.WATER_SOURCE
}

private fun findNearestAnchorIndex(upcoming: List<PathPoint>, playerX: Double, playerZ: Double): Int? {
    val limit = minOf(upcoming.size, EXTEND_ANCHOR_WINDOW)
    var bestIdx = -1
    var bestDist = Double.MAX_VALUE
    for (i in 0 until limit) {
        val pt = upcoming[i]
        val d = hypot((pt.x + 0.5) - playerX, (pt.z + 0.5) - playerZ)
        if (d < bestDist) {
            bestDist = d
            bestIdx = i
        }
    }
    return if (bestIdx >= 0 && bestDist <= EXTEND_MAX_ANCHOR_DIST) bestIdx else null
}

private fun remainingSpanDistance(waypoints: List<PathPoint>, playerX: Double, playerZ: Double): Double {
    if (waypoints.isEmpty()) return 0.0
    var nearestIdx = 0
    var nearestDist = Double.MAX_VALUE
    for (i in waypoints.indices) {
        val pt = waypoints[i]
        val d = hypot((pt.x + 0.5) - playerX, (pt.z + 0.5) - playerZ)
        if (d < nearestDist) {
            nearestDist = d
            nearestIdx = i
        }
    }
    var sum = 0.0
    for (i in (nearestIdx + 1) until waypoints.size) {
        val a = waypoints[i - 1]
        val b = waypoints[i]
        sum += hypot((b.x - a.x).toDouble(), (b.z - a.z).toDouble())
    }
    return sum
}
