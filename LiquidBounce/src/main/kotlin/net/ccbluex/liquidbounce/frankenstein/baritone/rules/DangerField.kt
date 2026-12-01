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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import kotlin.math.sqrt

/** A player or hostile mob position and motion at the moment the field was built */
data class EntityPoint(
    val x: Double,
    val y: Double,
    val z: Double,
    val player: Boolean,
    val friend: Boolean,
    val threatLevel: Int = 1,
    val vx: Double = 0.0,
    val vy: Double = 0.0,
    val vz: Double = 0.0,
    val creeper: Boolean = false,
)

/** Keep-away rules ready for lookups: each block's radius (checked up to Planning's [detailRadius]) and cost */
class KeepAwayRules(rules: List<KeepAway>, detailRadius: Int) {

    private class Entry(val radius: Int, val cost: Double)

    private val entries: Map<String, Entry> = rules.associate { it.block to Entry(minOf(it.radius, detailRadius), it.cost) }

    val maxRadius: Int = entries.values.maxOfOrNull { it.radius } ?: 0
    val maxCost: Double = entries.values.maxOfOrNull { it.cost } ?: 1.0
    val isEmpty: Boolean get() = entries.isEmpty()

    /** The radius [block] is kept away from, or -1 when it has no rule */
    fun radius(block: String): Int = entries[block]?.radius ?: -1

    fun cost(block: String): Double = entries[block]?.cost ?: 1.0

    /** The cost of [block] at [distance] blocks: its rule's cost within its radius, otherwise 1 */
    fun costAt(block: String, distance: Int): Double {
        val entry = entries[block] ?: return 1.0
        return if (distance <= entry.radius) entry.cost else 1.0
    }
}

/**
 * The highest keep-away cost at a position: every rule's block counts within its own radius, so
 * magma next to the player does not hide lava a little further away (snapshot data, any thread).
 */
fun interface HazardLookup {
    fun keepAwayCost(x: Int, y: Int, z: Int, rules: KeepAwayRules): Double
}

/**
 * Zones by the 8-block columns they reach, so a lookup tests the zones around its block and not every zone
 * there is (a scan finds hundreds of drop boxes, and Baritone's search asks for every node it opens).
 * A zone over more than [MAX_TILES] columns is tested on every lookup instead. Immutable once built.
 */
private class ZoneIndex(zones: List<Zone>) {
    private val byTile = Long2ObjectOpenHashMap<Array<Zone>>()
    private val wide: Array<Zone>

    val isEmpty: Boolean = zones.isEmpty()

    init {
        val local = HashMap<Long, ArrayList<Zone>>()
        val everywhere = ArrayList<Zone>()
        for (zone in zones) {
            if (zone.minX > zone.maxX || zone.minZ > zone.maxZ) continue
            val xs = (zone.minX shr SHIFT)..(zone.maxX shr SHIFT)
            val zs = (zone.minZ shr SHIFT)..(zone.maxZ shr SHIFT)
            if ((xs.last - xs.first + 1L) * (zs.last - zs.first + 1L) > MAX_TILES) {
                everywhere += zone
            } else {
                for (tx in xs) for (tz in zs) local.getOrPut(key(tx, tz)) { ArrayList() }.add(zone)
            }
        }
        wide = everywhere.toTypedArray()
        for ((tile, list) in local) byTile.put(tile, list.toTypedArray())
    }

    /** The most expensive zone at the block, or 1 */
    fun factor(x: Int, y: Int, z: Int): Double {
        var factor = 1.0
        for (zone in wide) {
            if (zone.contains(x, y, z)) factor = maxOf(factor, zone.factor)
        }
        val local = byTile.get(key(x shr SHIFT, z shr SHIFT)) ?: return factor
        for (zone in local) {
            if (zone.contains(x, y, z)) factor = maxOf(factor, zone.factor)
        }
        return factor
    }

    private companion object {
        const val SHIFT = 3
        const val MAX_TILES = 64

        fun key(tx: Int, tz: Int): Long = (tx.toLong() shl Int.SIZE_BITS) or (tz.toLong() and 0xFFFFFFFFL)
    }
}

/**
 * How costly each block is to walk through, from the active rules: zones, distance to players
 * (friends excluded) and hostile mobs, and keep-away blocks. Immutable: built on the game thread,
 * read by Baritone's search threads. 1.0 is neutral; the product is capped at [FORBID].
 */
class DangerField(
    rules: RuleSet,
    dimension: String,
    entities: List<EntityPoint>,
    private val hazards: HazardLookup,
    params: PlanningParams,
    /** Where the player stands: a forbidden zone around them only costs medium, so A* finds the way out */
    self: Triple<Int, Int, Int>? = null,
) {

    private val zones = ZoneIndex(
        rules.zones.filter { it.enabled && it.dimension == dimension }.map { zone ->
            if (self != null && zone.contains(self.first, self.second, self.third) && zone.factor > Severity.MEDIUM.cost) {
                zone.copy(mode = ZoneMode.AVOID, cost = Severity.MEDIUM.cost)
            } else {
                zone
            }
        }
    )

    private val players: DoubleArray =
        if (rules.players.enabled) {
            packPlayerCapsules(entities.filter { it.player && !it.friend }, rules.players.radius, rules.players.cost)
        } else {
            DoubleArray(0)
        }

    private val mobs: DoubleArray =
        if (rules.mobs.enabled && params.includeMobs) {
            packMobCapsules(entities.filter { !it.player }, rules.mobs.radius, rules.mobs.cost)
        } else {
            DoubleArray(0)
        }

    private val keepAway = KeepAwayRules(rules.blocks.keepAway, params.hazardDetailRadius)

    val isNeutral: Boolean = zones.isEmpty && players.isEmpty() && mobs.isEmpty() && keepAway.isEmpty

    /**
     * Overlapping zones count the most expensive one (tiles of one hazard overlap, and a product of
     * a few ×20 zones would pass Baritone's 1e6 "impassable" cost); everything short of a forbidden
     * zone is capped at [MAX_COST].
     */
    fun costFactor(x: Int, y: Int, z: Int): Double {
        var factor = zones.factor(x, y, z)
        if (factor >= FORBID) return FORBID
        if (players.isNotEmpty()) factor *= capsuleCost(players, x, y, z)
        if (mobs.isNotEmpty()) factor *= capsuleCost(mobs, x, y, z)
        if (keepAway.maxRadius > 0) factor *= hazards.keepAwayCost(x, y, z, keepAway)
        return minOf(factor, MAX_COST)
    }

    private fun capsuleCost(capsules: DoubleArray, x: Int, y: Int, z: Int): Double {
        val px = x + 0.5
        val py = y.toDouble()
        val pz = z + 0.5
        var best = 1.0
        var i = 0
        while (i < capsules.size) {
            val cost = capsules[i + 7]
            if (cost > best) {
                val rx = px - capsules[i]
                val ry = py - capsules[i + 1]
                val rz = pz - capsules[i + 2]
                val dx = capsules[i + 3]
                val dy = capsules[i + 4]
                val dz = capsules[i + 5]
                val radiusSq = capsules[i + 6]
                val lenSq = dx * dx + dy * dy + dz * dz
                val distSq = if (lenSq <= 1e-9) {
                    rx * rx + ry * ry + rz * rz
                } else {
                    val rawT = (rx * dx + ry * dy + rz * dz) / lenSq
                    val t = if (rawT < 0.0) 0.0 else if (rawT > 1.0) 1.0 else rawT
                    val cx = rx - t * dx
                    val cy = ry - t * dy
                    val cz = rz - t * dz
                    cx * cx + cy * cy + cz * cz
                }
                if (distSq <= radiusSq) best = cost
            }
            i += CAPSULE_STRIDE
        }
        return best
    }

    companion object {
        /** The most anything short of a forbidden zone costs per block */
        const val MAX_COST = 1_000.0

        private const val CAPSULE_STRIDE = 8
        private const val PLAYER_LOOKAHEAD_TICKS = 30.0
        private const val PLAYER_MAX_PROJECTION = 12.0
        private const val MOB_LOOKAHEAD_TICKS = 20.0
        private const val MOB_MAX_PROJECTION = 8.0
        private const val CREEPER_RADIUS_SCALE = 1.5

        private val PLAYER_RADIUS_SCALE = doubleArrayOf(0.75, 1.0, 1.25, 1.5)
        private val PLAYER_COST_SCALE = doubleArrayOf(0.5, 1.0, 1.75, 2.5)

        val NEUTRAL = DangerField(Profiles.OFF.rules, "", emptyList(), { _, _, _, _ -> 1.0 }, Planning.params(Planning.DEFAULT))

        internal fun pointNearEntity(px: Double, py: Double, pz: Double, entity: EntityPoint, baseRadius: Int): Boolean {
            val radius = if (entity.player) {
                baseRadius * PLAYER_RADIUS_SCALE[entity.threatLevel.coerceIn(0, 3)]
            } else {
                baseRadius * if (entity.creeper) CREEPER_RADIUS_SCALE else 1.0
            }
            val ticks = if (entity.player) PLAYER_LOOKAHEAD_TICKS else MOB_LOOKAHEAD_TICKS
            val maxProj = if (entity.player) PLAYER_MAX_PROJECTION else MOB_MAX_PROJECTION
            val (dx, dz) = clampedDisplacement(entity.vx, entity.vz, ticks, maxProj)
            val rx = px - entity.x
            val ry = py - entity.y
            val rz = pz - entity.z
            val lenSq = dx * dx + dz * dz
            val distSq = if (lenSq <= 1e-9) {
                rx * rx + ry * ry + rz * rz
            } else {
                val t = ((rx * dx + rz * dz) / lenSq).coerceIn(0.0, 1.0)
                val cx = rx - t * dx
                val cz = rz - t * dz
                cx * cx + ry * ry + cz * cz
            }
            return distSq <= radius * radius
        }

        private fun packPlayerCapsules(points: List<EntityPoint>, baseRadius: Int, baseCost: Double): DoubleArray {
            if (points.isEmpty()) return DoubleArray(0)
            return DoubleArray(points.size * CAPSULE_STRIDE).also { out ->
                points.forEachIndexed { idx, p ->
                    val tier = p.threatLevel.coerceIn(0, 3)
                    val radius = baseRadius * PLAYER_RADIUS_SCALE[tier]
                    val scaledCost = if (baseCost <= 1.0) {
                        baseCost
                    } else {
                        1.0 + (baseCost - 1.0) * PLAYER_COST_SCALE[tier]
                    }
                    val (dx, dz) = clampedDisplacement(p.vx, p.vz, PLAYER_LOOKAHEAD_TICKS, PLAYER_MAX_PROJECTION)
                    val base = idx * CAPSULE_STRIDE
                    out[base] = p.x
                    out[base + 1] = p.y
                    out[base + 2] = p.z
                    out[base + 3] = dx
                    out[base + 4] = 0.0
                    out[base + 5] = dz
                    out[base + 6] = radius * radius
                    out[base + 7] = scaledCost
                }
            }
        }

        private fun packMobCapsules(points: List<EntityPoint>, baseRadius: Int, baseCost: Double): DoubleArray {
            if (points.isEmpty()) return DoubleArray(0)
            return DoubleArray(points.size * CAPSULE_STRIDE).also { out ->
                points.forEachIndexed { idx, p ->
                    val radius = baseRadius * if (p.creeper) CREEPER_RADIUS_SCALE else 1.0
                    val (dx, dz) = clampedDisplacement(p.vx, p.vz, MOB_LOOKAHEAD_TICKS, MOB_MAX_PROJECTION)
                    val base = idx * CAPSULE_STRIDE
                    out[base] = p.x
                    out[base + 1] = p.y
                    out[base + 2] = p.z
                    out[base + 3] = dx
                    out[base + 4] = 0.0
                    out[base + 5] = dz
                    out[base + 6] = radius * radius
                    out[base + 7] = baseCost
                }
            }
        }

        private fun clampedDisplacement(vx: Double, vz: Double, ticks: Double, maxBlocks: Double): Pair<Double, Double> {
            val svx = if (vx.isFinite()) vx else 0.0
            val svz = if (vz.isFinite()) vz else 0.0
            var dx = svx * ticks
            var dz = svz * ticks
            val lenSq = dx * dx + dz * dz
            if (lenSq > maxBlocks * maxBlocks) {
                val scale = maxBlocks / sqrt(lenSq)
                dx *= scale
                dz *= scale
            }
            return dx to dz
        }
    }
}

/** The field Baritone's search reads; replaced as a whole, never changed in place */
object DangerFields {
    @Volatile
    var current: DangerField = DangerField.NEUTRAL
        private set

    fun publish(field: DangerField) {
        current = field
    }

    /** Diagnostics: Baritone searches that consulted the field */
    val searches = java.util.concurrent.atomic.AtomicLong()

    fun countSearch() {
        searches.incrementAndGet()
    }
}
