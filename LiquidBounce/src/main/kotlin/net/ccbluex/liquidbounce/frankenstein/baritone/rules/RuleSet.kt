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

/** Cost factor of a forbidden area: so high no route uses it, finite so a route can still leave it */
const val FORBID = 1_000_000.0

enum class Shape { BOX, SPHERE }

enum class ZoneMode { AVOID, FORBID }

enum class ZoneSource { USER, EVALUATED }

enum class Severity(val cost: Double) { LOW(4.0), MEDIUM(20.0), HIGH(FORBID) }

/**
 * An area in one dimension that routes avoid (cost factor [cost]) or never enter. A sphere is
 * stored as its bounding box plus [radius]; [contains] tests the real shape.
 */
data class Zone(
    val id: String,
    val name: String,
    val dimension: String,
    val shape: Shape,
    val minX: Int,
    val minY: Int,
    val minZ: Int,
    val maxX: Int,
    val maxY: Int,
    val maxZ: Int,
    val radius: Int,
    val mode: ZoneMode,
    val cost: Double,
    val source: ZoneSource = ZoneSource.USER,
    val severity: Severity? = null,
    val enabled: Boolean = true,
) {
    /** Cost factor inside the zone */
    val factor: Double get() = if (mode == ZoneMode.FORBID) FORBID else cost

    fun contains(x: Int, y: Int, z: Int): Boolean {
        if (!inBounds(x, y, z)) return false
        if (shape == Shape.BOX) return true
        val dx = x - (minX + radius)
        val dy = y - (minY + radius)
        val dz = z - (minZ + radius)
        return dx * dx + dy * dy + dz * dz <= radius * radius
    }

    private fun inBounds(x: Int, y: Int, z: Int): Boolean =
        x in minX..maxX && y in minY..maxY && z in minZ..maxZ

    companion object {
        @Suppress("LongParameterList")
        fun box(
            id: String, name: String, dimension: String,
            x1: Int, y1: Int, z1: Int, x2: Int, y2: Int, z2: Int,
            mode: ZoneMode, cost: Double = FORBID,
            source: ZoneSource = ZoneSource.USER, severity: Severity? = null,
        ) = Zone(
            id, name, dimension, Shape.BOX,
            minOf(x1, x2), minOf(y1, y2), minOf(z1, z2), maxOf(x1, x2), maxOf(y1, y2), maxOf(z1, z2),
            0, mode, cost, source, severity,
        )

        @Suppress("LongParameterList")
        fun sphere(
            id: String, name: String, dimension: String,
            cx: Int, cy: Int, cz: Int, radius: Int,
            mode: ZoneMode, cost: Double = FORBID,
            source: ZoneSource = ZoneSource.USER, severity: Severity? = null,
        ) = Zone(
            id, name, dimension, Shape.SPHERE,
            cx - radius, cy - radius, cz - radius, cx + radius, cy + radius, cz + radius,
            radius, mode, cost, source, severity,
        )
    }
}

/** Keep [radius] blocks away from [block] (registry id), at cost factor [cost] */
data class KeepAway(val block: String, val radius: Int, val cost: Double)

data class BlockRules(
    /** Never broken (Baritone `blocksToDisallowBreaking`) */
    val neverBreak: List<String>,
    /** Never placed as building blocks (removed from Baritone's throwaway items) */
    val neverBuildWith: List<String>,
    val keepAway: List<KeepAway>,
)

/** Keep [radius] blocks from players (friends excluded) or hostile mobs, at cost factor [cost] */
data class EntityAvoidance(val enabled: Boolean, val radius: Int, val cost: Double)

/** What a trigger reacts to; groups nest */
sealed class Condition {
    data class All(val conditions: List<Condition>) : Condition()
    data class AnyOf(val conditions: List<Condition>) : Condition()
    data class Not(val condition: Condition) : Condition()

    /** [condition] held without a break for at least [ms] */
    data class For(val condition: Condition, val ms: Long) : Condition()

    /** [condition] became true [times] times within [withinMs] */
    data class Times(val condition: Condition, val times: Int, val withinMs: Long) : Condition()

    data class HealthAtMost(val health: Float) : Condition()
    data class FoodAtMost(val food: Int) : Condition()
    data class HealthFallingFaster(val perSecond: Float, val forMs: Long) : Condition()
    data class HitWithin(val ms: Long) : Condition()

    /** A player (never a friend) within [radius] with threat ≥ [minThreat], optionally approaching for [approachingForMs] */
    data class PlayerWithin(val radius: Int, val minThreat: Int, val approachingForMs: Long? = null) : Condition()
    data class MobsWithin(val radius: Int, val count: Int) : Condition()
    data object DeathPredicted : Condition()
    /** No keyboard or mouse input for [ms] */
    data class Away(val ms: Long = 60_000) : Condition()
    data class TotemsLeft(val atMost: Int) : Condition()
    data object InCombat : Condition()
    data object OnFire : Condition()
    data object InLava : Condition()
    data object Falling : Condition()
    data class FreeSlots(val atMost: Int) : Condition()
    data class ToolBelow(val percent: Int) : Condition()
    data class ArmourBelow(val percent: Int) : Condition()
    data class NearZone(val minSeverity: Severity) : Condition()
    data class NoProgress(val ms: Long) : Condition()
    data class TaskLonger(val ms: Long) : Condition()
    data class InDimension(val dimension: String) : Condition()
    data class HeightBelow(val y: Int) : Condition()
    data class HeightAbove(val y: Int) : Condition()
}

/** What a trigger does, in order */
sealed class Action {
    /** Disconnect and show the reason screen until the player is back */
    data object Leave : Action()
    data class Pause(val resumeDelayMs: Long = 0) : Action()
    data object StopTask : Action()
    data object Notify : Action()
    data class RunCommand(val command: String) : Action()
    data class SwitchProfile(val profile: String) : Action()
    data class ToggleModule(val module: String, val on: Boolean) : Action()

    /** A zone here, or around the most threatening player with [aroundThreat] */
    data class MarkZone(val radius: Int, val cost: Double, val aroundThreat: Boolean = false) : Action()
}

data class Trigger(
    val name: String,
    val condition: Condition,
    val actions: List<Action>,
    val enabled: Boolean = true,
    val cooldownMs: Long = 5_000,
    /** Shipped with a built-in profile: Safe mode decides whether its Leave really leaves */
    val builtIn: Boolean = false,
)

data class RuleSet(
    val zones: List<Zone>,
    val blocks: BlockRules,
    val players: EntityAvoidance,
    val mobs: EntityAvoidance,
    val triggers: List<Trigger>,
)

data class Profile(val name: String, val builtIn: Boolean, val rules: RuleSet)

/** Why the client left a server; shown on the reason screen and kept in the leave log */
data class LeaveRecord(
    val timeMs: Long,
    val reason: String,
    val details: List<String>,
    val players: List<ThreatEntry>,
    val health: Float,
    val totems: Int,
    val position: String,
    val dimension: String,
    val task: String?,
)

data class ThreatEntry(val name: String, val threat: Int)

data class RulesState(
    val profiles: List<Profile>,
    val active: String,
    /** Dimension id → profile name used there instead of [active] */
    val perDimension: Map<String, String>,
    /** Evaluated zones the player dismissed (see ZoneEvaluator keys) */
    val dismissed: Set<String>,
    val leaveLog: List<LeaveRecord>,
)
