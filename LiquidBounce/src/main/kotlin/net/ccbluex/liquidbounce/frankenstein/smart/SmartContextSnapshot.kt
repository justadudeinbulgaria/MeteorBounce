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

package net.ccbluex.liquidbounce.frankenstein.smart

import net.minecraft.world.phys.Vec3
import java.util.Locale

private const val CRITICAL_HEALTH = 6f
private const val ELEVATED_HEALTH = 12f
private const val STATUS_EFFECT_HEALTH = 10f
private const val LOW_FOOD_LEVEL = 6
private const val CRITICAL_AIR_SUPPLY = 60
private const val ELEVATED_AIR_SUPPLY = 120
private const val CRITICAL_FREEZING = 0.75f
private const val ELEVATED_FREEZING = 0.25f
private const val SAFE_FALL_BLOCKS = 3
private const val ELEVATED_FALL_BLOCKS = 6
private const val CRITICAL_FALL_BLOCKS = 10
private const val CRITICAL_ELYTRA_DURABILITY = 5
private const val ELEVATED_ELYTRA_DURABILITY = 20
private const val CRITICAL_CREEPER_DIST = 5.5
private const val ELEVATED_CREEPER_DIST = 8.5
private const val CRITICAL_EXPLOSIVE_DIST = 6.0
private const val ELEVATED_EXPLOSIVE_DIST = 10.0

/**
 * Unified, immutable per-tick perception snapshot shared by SmartUtility, SmartProfiles,
 * SmartVisuals, SurvivalSupervisor, ConflictMonitor, REST and MCP telemetry.
 */
@Suppress("LongParameterList")
data class SmartContextSnapshot(
    val tick: Long = 0L,
    val timestampMs: Long = 0L,
    val inWorld: Boolean = false,
    val creativeOrSpectator: Boolean = false,
    val activity: SmartContext.Activity = SmartContext.Activity.IDLE,
    val danger: SmartContext.Danger = SmartContext.Danger.NONE,
    val dangerReasons: List<String> = emptyList(),
    val health: Float = 20f,
    val maxHealth: Float = 20f,
    val absorption: Float = 0f,
    val effectiveHealth: Float = health + absorption,
    val foodLevel: Int = 20,
    val saturation: Float = 5f,
    val airSupply: Int = 300,
    val maxAirSupply: Int = 300,
    val isUnderWater: Boolean = false,
    val isInWater: Boolean = false,
    val isInLava: Boolean = false,
    val isOnFire: Boolean = false,
    val hasFireResistance: Boolean = false,
    val isInWall: Boolean = false,
    val freezingFraction: Float = 0f,
    val hasPoison: Boolean = false,
    val hasWither: Boolean = false,
    val isFallFlying: Boolean = false,
    val fallHeight: Int = 0,
    val waterBelow: Boolean = false,
    val fallVoidImminent: Boolean = false,
    val lowestArmorDurabilityPct: Int? = null,
    val elytraDurabilityRemaining: Int? = null,
    val nearbyHostilePlayers: Int = 0,
    val nearbyHostileMobs: Int = 0,
    val nearestCreeperFuseDist: Double? = null,
    val nearestCreeperPos: Vec3? = null,
    val nearestArmedExplosiveDist: Double? = null,
    val nearestExplosivePos: Vec3? = null,
    val predictedLethal: Boolean = false,
    val predictedDamage: Double = 0.0,
    val predictedReasons: List<String> = emptyList(),
) {
    companion object {
        val EMPTY = SmartContextSnapshot()
    }
}

/** Pure vitals and environment inputs for [evaluateSmartDanger]. */
@Suppress("LongParameterList")
data class SmartVitalsInput(
    val inWorld: Boolean = true,
    val creativeOrSpectator: Boolean = false,
    val isDeadOrDying: Boolean = false,
    val health: Float = 20f,
    val maxHealth: Float = 20f,
    val absorption: Float = 0f,
    val foodLevel: Int = 20,
    val saturation: Float = 5f,
    val airSupply: Int = 300,
    val maxAirSupply: Int = 300,
    val isUnderWater: Boolean = false,
    val isInWater: Boolean = false,
    val isInLava: Boolean = false,
    val isOnFire: Boolean = false,
    val hasFireResistance: Boolean = false,
    val isInWall: Boolean = false,
    val freezingFraction: Float = 0f,
    val hasPoison: Boolean = false,
    val hasWither: Boolean = false,
    val isFallFlying: Boolean = false,
    val fallHeight: Int = 0,
    val waterBelow: Boolean = false,
    val fallVoidImminent: Boolean = false,
    val lowestArmorDurabilityPct: Int? = null,
    val elytraDurabilityRemaining: Int? = null,
) {
    val effectiveHealth: Float get() = health + absorption
}

/** Pure threat and DeathPredictor forecast inputs for [evaluateSmartDanger]. */
@Suppress("LongParameterList")
data class SmartThreatsInput(
    val inCombat: Boolean = false,
    val nearbyHostilePlayers: Int = 0,
    val nearbyHostileMobs: Int = 0,
    val nearestCreeperFuseDist: Double? = null,
    val nearestArmedExplosiveDist: Double? = null,
    val predictedLethal: Boolean = false,
    val predictedDamage: Double = 0.0,
    val predictedReasons: List<String> = emptyList(),
)

/** Result of [evaluateSmartDanger]. */
data class SmartDangerEvaluation(
    val danger: SmartContext.Danger,
    val reasons: List<String>,
)

private class DangerAccumulator {
    var danger: SmartContext.Danger = SmartContext.Danger.NONE
        private set
    val reasons: MutableList<String> = ArrayList(6)

    fun raise(to: SmartContext.Danger, reason: String) {
        reasons += reason
        if (to > danger) danger = to
    }
}

/**
 * Pure danger evaluator for [SmartContextSnapshot]. Creative and Spectator modes are always
 * immune and yield [SmartContext.Danger.NONE] with no reasons.
 */
fun evaluateSmartDanger(vitals: SmartVitalsInput, threats: SmartThreatsInput): SmartDangerEvaluation {
    if (!vitals.inWorld || vitals.creativeOrSpectator || vitals.isDeadOrDying || vitals.health <= 0f) {
        return SmartDangerEvaluation(SmartContext.Danger.NONE, emptyList())
    }
    val acc = DangerAccumulator()
    evaluateHealthAndStatus(vitals, acc)
    evaluateSuffocationAndCold(vitals, acc)
    evaluateLavaFireAndFall(vitals, acc)
    evaluateElytraDurability(vitals, acc)
    evaluateThreats(threats, acc)
    return SmartDangerEvaluation(acc.danger, acc.reasons)
}

private fun evaluateHealthAndStatus(vitals: SmartVitalsInput, acc: DangerAccumulator) {
    val effective = vitals.effectiveHealth
    when {
        effective <= CRITICAL_HEALTH -> acc.raise(SmartContext.Danger.CRITICAL, "low health")
        effective <= ELEVATED_HEALTH -> acc.raise(SmartContext.Danger.ELEVATED, "health below 12")
    }
    when {
        vitals.foodLevel <= 0 -> acc.raise(SmartContext.Danger.CRITICAL, "starving")
        vitals.foodLevel <= LOW_FOOD_LEVEL -> acc.raise(SmartContext.Danger.ELEVATED, "low food")
    }
    if (vitals.hasWither) {
        val level = if (effective <= STATUS_EFFECT_HEALTH) SmartContext.Danger.CRITICAL else SmartContext.Danger.ELEVATED
        acc.raise(level, "wither")
    }
    if (vitals.hasPoison && effective <= STATUS_EFFECT_HEALTH) {
        acc.raise(SmartContext.Danger.ELEVATED, "poison")
    }
}

private fun evaluateSuffocationAndCold(vitals: SmartVitalsInput, acc: DangerAccumulator) {
    if (vitals.isUnderWater) {
        when {
            vitals.airSupply <= CRITICAL_AIR_SUPPLY -> acc.raise(SmartContext.Danger.CRITICAL, "drowning")
            vitals.airSupply <= ELEVATED_AIR_SUPPLY -> acc.raise(SmartContext.Danger.ELEVATED, "low air")
        }
    }
    if (vitals.isInWall) acc.raise(SmartContext.Danger.CRITICAL, "suffocating in wall")
    when {
        vitals.freezingFraction >= CRITICAL_FREEZING -> acc.raise(SmartContext.Danger.CRITICAL, "freezing")
        vitals.freezingFraction >= ELEVATED_FREEZING -> acc.raise(SmartContext.Danger.ELEVATED, "cold in powder snow")
    }
}

private fun evaluateLavaFireAndFall(vitals: SmartVitalsInput, acc: DangerAccumulator) {
    if (vitals.isInLava) {
        if (vitals.hasFireResistance) {
            acc.raise(SmartContext.Danger.ELEVATED, "in lava (fire resistance)")
        } else {
            acc.raise(SmartContext.Danger.CRITICAL, "in lava")
        }
    } else if (vitals.isOnFire && !vitals.hasFireResistance) {
        acc.raise(SmartContext.Danger.ELEVATED, "on fire")
    }
    if (vitals.fallVoidImminent) acc.raise(SmartContext.Danger.CRITICAL, "falling into the void")
    evaluateFallHeight(vitals, acc)
}

private fun evaluateFallHeight(vitals: SmartVitalsInput, acc: DangerAccumulator) {
    if (vitals.isFallFlying || vitals.waterBelow || vitals.fallHeight < ELEVATED_FALL_BLOCKS) return
    val estimatedFallDmg = (vitals.fallHeight - SAFE_FALL_BLOCKS).toFloat()
    val lethal = vitals.fallHeight >= CRITICAL_FALL_BLOCKS || estimatedFallDmg >= vitals.effectiveHealth
    if (lethal) {
        acc.raise(SmartContext.Danger.CRITICAL, "lethal fall (${vitals.fallHeight}m)")
    } else {
        acc.raise(SmartContext.Danger.ELEVATED, "high fall (${vitals.fallHeight}m)")
    }
}

private fun evaluateElytraDurability(vitals: SmartVitalsInput, acc: DangerAccumulator) {
    val remaining = vitals.elytraDurabilityRemaining ?: return
    if (!vitals.isFallFlying) return
    when {
        remaining <= CRITICAL_ELYTRA_DURABILITY ->
            acc.raise(SmartContext.Danger.CRITICAL, "elytra critical ($remaining left)")
        remaining <= ELEVATED_ELYTRA_DURABILITY ->
            acc.raise(SmartContext.Danger.ELEVATED, "low elytra durability ($remaining left)")
    }
}

private fun evaluateThreats(threats: SmartThreatsInput, acc: DangerAccumulator) {
    if (threats.predictedLethal) {
        acc.raise(SmartContext.Danger.CRITICAL, "predicted lethal (${formatOneDecimal(threats.predictedDamage)} dmg)")
    }
    val creeperDist = threats.nearestCreeperFuseDist
    if (creeperDist != null) {
        when {
            creeperDist <= CRITICAL_CREEPER_DIST ->
                acc.raise(SmartContext.Danger.CRITICAL, "fusing creeper (${formatOneDecimal(creeperDist)}m)")
            creeperDist <= ELEVATED_CREEPER_DIST ->
                acc.raise(SmartContext.Danger.ELEVATED, "fusing creeper nearby (${formatOneDecimal(creeperDist)}m)")
        }
    }
    val explosiveDist = threats.nearestArmedExplosiveDist
    if (explosiveDist != null) {
        when {
            explosiveDist <= CRITICAL_EXPLOSIVE_DIST ->
                acc.raise(SmartContext.Danger.CRITICAL, "armed explosive (${formatOneDecimal(explosiveDist)}m)")
            explosiveDist <= ELEVATED_EXPLOSIVE_DIST ->
                acc.raise(SmartContext.Danger.ELEVATED, "armed explosive nearby (${formatOneDecimal(explosiveDist)}m)")
        }
    }
    if (threats.nearbyHostilePlayers > 0 && threats.inCombat) {
        acc.raise(SmartContext.Danger.ELEVATED, "${threats.nearbyHostilePlayers} player(s) nearby")
    }
}

private fun formatOneDecimal(value: Double): String = String.format(Locale.ROOT, "%.1f", value)
