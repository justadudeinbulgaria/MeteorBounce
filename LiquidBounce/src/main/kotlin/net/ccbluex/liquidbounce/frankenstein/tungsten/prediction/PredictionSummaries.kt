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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenAbi
import net.minecraft.world.phys.Vec3
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

internal enum class LandingKind { SOLID, WATER, SLIME, HAY, COBWEB, POWDER_SNOW, VOID, NONE }

/**
 * The block a fall ends on: its [kind] and the fall damage multiplier its `fallOn` passes. Honey and beds are SOLID
 * kinds with their own multiplier; slime's multiplier applies only when the player suppresses the bounce (sneaking).
 */
internal class LandingSurface(
    val kind: LandingKind,
    val damageMultiplier: Double,
    /** Scales the fall distance before damage (beds pass `fallDistance * 0.5` to `Block.fallOn`). */
    val distanceMultiplier: Double = 1.0,
) {
    companion object {
        val SOLID = LandingSurface(LandingKind.SOLID, 1.0)
        val HAY = LandingSurface(LandingKind.HAY, 0.2)
        val HONEY = LandingSurface(LandingKind.SOLID, 0.2)
        val BED = LandingSurface(LandingKind.SOLID, 1.0, distanceMultiplier = 0.5)
        val SLIME = LandingSurface(LandingKind.SLIME, 1.0)
    }
}

/**
 * The column under a 2*[halfWidth] footprint at ([x], [z]) that supports it: the centre column when [solid], else the
 * solid footprint column nearest the centre; null when none is.
 */
internal fun supportingColumn(x: Double, z: Double, halfWidth: Double, solid: (Int, Int) -> Boolean): Pair<Int, Int>? {
    val cx = floor(x).toInt()
    val cz = floor(z).toInt()
    if (solid(cx, cz)) return cx to cz
    var best: Pair<Int, Int>? = null
    var bestDist = Double.POSITIVE_INFINITY
    for (bx in floor(x - halfWidth).toInt()..floor(x + halfWidth).toInt()) {
        for (bz in floor(z - halfWidth).toInt()..floor(z + halfWidth).toInt()) {
            val dist = hypot(bx + HALF_BLOCK - x, bz + HALF_BLOCK - z)
            if (dist < bestDist && solid(bx, bz)) {
                best = bx to bz
                bestDist = dist
            }
        }
    }
    return best
}

private const val HALF_BLOCK = 0.5

/**
 * Outcome of one candidate plan. Ticks are -1 when the event never happens. [firstStopTick] is the first tick the
 * player is blocked (horizontal collision or ledge clip); [minEdgeDist] is the horizontal distance from the start to
 * where support is lost, infinite when it never is.
 */
internal data class CandidateSummary(
    val firstStopTick: Int,
    val firstHazardTick: Int,
    val hazardBits: Int,
    val leftSupportTick: Int,
    val landingTick: Int,
    val landingPos: Vec3?,
    val minEdgeDist: Double,
    val endPos: Vec3,
)

internal data class Landing(
    val tick: Int,
    val pos: Vec3,
    val kind: LandingKind,
    val fallDistance: Double,
    val expectedFallDamage: Double,
)

/** Reads candidate and landing results off a trajectory; works for native, JVM and fallback sources alike. */
internal object TrajectorySummaries {
    private const val HZ_COBWEB = 1 shl 3
    private const val HZ_POWDER_SNOW = 1 shl 8
    private const val HZ_CLIMB_ENTER = 1 shl 9
    private const val STOP_FLAGS = TungstenAbi.PSF_HORIZ_COLLISION or TungstenAbi.PSF_CLIP_LEDGED
    private const val BASE_SAFE_FALL = 3.0
    /**
     * Vanilla adds 1e-6 to a double fall distance; ours is accumulated in float32 (ulp ~1.5e-5 above y = 128), so
     * exact integer drops land a few ulps short. 1e-3 absorbs that without moving real fractional falls.
     */
    private const val DAMAGE_EPSILON = 1e-3
    private const val LANDING_PROBE_DEPTH = 0.2
    private val NO_DAMAGE_WATER = LandingSurface(LandingKind.WATER, 0.0)
    private val NO_DAMAGE_COBWEB = LandingSurface(LandingKind.COBWEB, 0.0)
    private val NO_DAMAGE_POWDER_SNOW = LandingSurface(LandingKind.POWDER_SNOW, 0.0)

    fun summarize(t: Trajectory): CandidateSummary {
        var hazardBits = 0
        var firstHazard = -1
        var leftSupport = -1
        for (i in 1..t.ticks) {
            hazardBits = hazardBits or t.hazardBits(i)
            if (firstHazard < 0 && isHazard(t, i)) firstHazard = i
            if (leftSupport < 0 && t.flags(i) and TungstenAbi.PSF_SUPPORTED == 0) leftSupport = i
        }
        val landing = landingTick(t)
        return CandidateSummary(
            firstStopTick = t.firstTick(STOP_FLAGS),
            firstHazardTick = firstHazard,
            hazardBits = hazardBits,
            leftSupportTick = leftSupport,
            landingTick = landing,
            landingPos = if (landing >= 0) t.pos(landing) else null,
            minEdgeDist = if (leftSupport >= 0) horizontalDistance(t.pos(0), t.pos(leftSupport)) else Double.POSITIVE_INFINITY,
            endPos = t.pos(t.ticks),
        )
    }

    fun landing(t: Trajectory, world: PredictionWorld, jumpBoostAmp: Int): Landing {
        val tick = landingTick(t)
        if (tick < 0) return noLanding(t, world.minY())
        val pos = t.pos(tick)
        val fall = t.fallDistance(tick - 1) + max(0.0, t.pos(tick - 1).y - pos.y)
        val surface = kindAt(t, tick, pos, world)
        // Slime bounces (no damage) unless the bounce is suppressed, which for players is holding sneak.
        val sneaking = (t.flags(tick) or t.flags(tick - 1)) and TungstenAbi.PSF_SNEAKING != 0
        val multiplier = if (surface.kind == LandingKind.SLIME && !sneaking) 0.0 else surface.damageMultiplier
        return Landing(tick, pos, surface.kind, fall, fallDamage(fall * surface.distanceMultiplier, multiplier, jumpBoostAmp))
    }

    /**
     * Vanilla 26.2 `LivingEntity.calculateFallDamage`: `floor((fall + eps - safe) * multiplier)` with the default
     * fall damage multiplier attribute of 1 and safe = 3 + (jump boost amplifier + 1), the amplifier -1 without the
     * effect.
     */
    fun fallDamage(fall: Double, multiplier: Double, jumpBoostAmp: Int): Double {
        val safe = BASE_SAFE_FALL + (jumpBoostAmp + 1)
        return max(0.0, floor((fall + DAMAGE_EPSILON - safe) * multiplier))
    }

    /** No landing found and nothing read from the world. */
    fun unknownLanding(t: Trajectory): Landing =
        Landing(-1, t.pos(t.ticks), LandingKind.NONE, t.fallDistance(t.ticks).toDouble(), 0.0)

    private fun isHazard(t: Trajectory, i: Int): Boolean =
        t.hazardBits(i) and HZ_CLIMB_ENTER.inv() != 0 || t.flags(i) and TungstenAbi.PSF_HIT_LETHAL_HAZARD != 0

    private fun isContact(t: Trajectory, i: Int): Boolean =
        t.flags(i) and (TungstenAbi.PSF_ON_GROUND or TungstenAbi.PSF_TOUCHING_WATER) != 0 ||
            t.hazardBits(i) and (HZ_COBWEB or HZ_POWDER_SNOW) != 0

    /** First tick in contact after having been airborne, whether from the start or by leaving the ground. */
    private fun landingTick(t: Trajectory): Int {
        var airborne = !isContact(t, 0)
        for (i in 1..t.ticks) {
            val contact = isContact(t, i)
            if (airborne && contact) return i
            if (!contact) airborne = true
        }
        return -1
    }

    private fun kindAt(t: Trajectory, tick: Int, pos: Vec3, world: PredictionWorld): LandingSurface = when {
        t.flags(tick) and TungstenAbi.PSF_TOUCHING_WATER != 0 -> NO_DAMAGE_WATER
        t.hazardBits(tick) and HZ_COBWEB != 0 -> NO_DAMAGE_COBWEB
        t.hazardBits(tick) and HZ_POWDER_SNOW != 0 -> NO_DAMAGE_POWDER_SNOW
        else -> world.landingSurface(pos.x, pos.y - LANDING_PROBE_DEPTH, pos.z)
    }

    private fun noLanding(t: Trajectory, minY: Int): Landing {
        val end = t.ticks
        for (i in 0..end) {
            val pos = t.pos(i)
            if (pos.y < minY) return Landing(i, pos, LandingKind.VOID, t.fallDistance(i).toDouble(), 0.0)
        }
        return Landing(-1, t.pos(end), LandingKind.NONE, t.fallDistance(end).toDouble(), 0.0)
    }

    private fun horizontalDistance(a: Vec3, b: Vec3) = hypot(b.x - a.x, b.z - a.z)
}
