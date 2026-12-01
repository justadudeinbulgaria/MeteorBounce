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

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Severity
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Shape
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Zone
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneMode
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneSource
import net.minecraft.core.BlockPos

/**
 * Picks the rule zones the native planner gets: the enabled ones in [dimension], forbidden first,
 * then nearest to the player, capped at the snapshot's size, with evaluated drop boxes kept from
 * crowding out the rest.
 */
internal object DangerZoneSelection {

    /**
     * The [max] zones native gets: forbidden ones first, then the nearest. A scan can find hundreds of drop
     * boxes around the player, so the evaluated drops take at most half the places while other zones (lava,
     * traps, spawners, the user's own) want them, and the other way round.
     */
    fun select(zones: List<Zone>, dimension: String, x: Int, y: Int, z: Int, max: Int): List<Zone> {
        val order = compareBy<Zone> { it.mode != ZoneMode.FORBID }.thenBy { distanceSq(it, x, y, z) }
        val sorted = zones.filter { it.enabled && it.dimension == dimension }.sortedWith(order)
        if (sorted.size <= max) return sorted
        val (drops, others) = sorted.partition { isEvaluatedDrop(it) }
        val forDrops = minOf(drops.size, maxOf(max / 2, max - others.size))
        return (others.take(max - forDrops) + drops.take(forDrops)).sortedWith(order)
    }

    private fun isEvaluatedDrop(zone: Zone): Boolean =
        zone.source == ZoneSource.EVALUATED && zone.id.startsWith(EVALUATED_DROP)

    private const val EVALUATED_DROP = "eval-DROP@"

    /**
     * The zone's cost for native, softened to medium while the player stands in it so the start is never stuck.
     *
     * An avoid zone that the current [route] itself crosses costs nothing: the planner has already paid for
     * crossing it, and the controller charges every tick spent inside, so with the goal in the zone it would
     * stand still before the zone's edge for good. Without a plan the route is empty and the full cost counts,
     * so the next plan still goes around where it can. A forbidden zone is never softened by the route.
     */
    fun nativeFactor(zone: Zone, x: Int, y: Int, z: Int, route: List<BlockPos> = emptyList()): Double = when {
        zone.mode != ZoneMode.FORBID && route.any { zone.contains(it.x, it.y, it.z) } -> 1.0
        zone.contains(x, y, z) && zone.factor > Severity.MEDIUM.cost -> Severity.MEDIUM.cost
        else -> zone.factor
    }

    /** The planner's view of the zones: no route, so every zone keeps its full cost for the next plan */
    val PLANNER_ROUTE: List<BlockPos> = emptyList()

    /**
     * The route the controller's view is softened along: the next [limit] waypoints of [plan] from [index] on.
     * Empty unless Tungsten owns ground movement, so a ground plan left over during a boat or elytra leg
     * softens nothing.
     */
    fun controllerRoute(plan: MacroPlanData?, index: Int, limit: Int, ownsGround: Boolean): List<BlockPos> {
        val wps = plan?.waypoints.orEmpty()
        if (!ownsGround || wps.isEmpty()) return emptyList()
        val start = index.coerceIn(0, wps.lastIndex)
        return wps.subList(start, minOf(wps.size, start + limit)).map { BlockPos(it.x, it.y, it.z) }
    }

    /**
     * The six ints native's DangerZone reads. A box sends its corners; native reads a sphere's
     * minX..Z as its centre and maxX as its radius, while [Zone] stores the bounding-box corners.
     */
    fun nativeBounds(zone: Zone): IntArray =
        if (zone.shape == Shape.SPHERE) {
            val r = zone.radius
            intArrayOf(zone.minX + r, zone.minY + r, zone.minZ + r, r, zone.maxY, zone.maxZ)
        } else {
            intArrayOf(zone.minX, zone.minY, zone.minZ, zone.maxX, zone.maxY, zone.maxZ)
        }

    private fun distanceSq(zone: Zone, x: Int, y: Int, z: Int): Long {
        val dx = axisGap(x, zone.minX, zone.maxX)
        val dy = axisGap(y, zone.minY, zone.maxY)
        val dz = axisGap(z, zone.minZ, zone.maxZ)
        return dx * dx + dy * dy + dz * dz
    }

    private fun axisGap(v: Int, min: Int, max: Int): Long = when {
        v < min -> (min - v).toLong()
        v > max -> (v - max).toLong()
        else -> 0L
    }
}
