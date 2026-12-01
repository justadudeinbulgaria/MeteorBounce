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

/** What the Planning slider (1 fast … 5 thorough) sets; sub-project B reads it too */
data class PlanningParams(
    /** Danger field rebuilds per second */
    val rebuildsPerSecond: Int,
    /** Hostile mobs count in the danger field (players always do) */
    val includeMobs: Boolean,
    /** Keep-away radii are checked up to this many blocks */
    val hazardDetailRadius: Int,
    /** Deeper drops cost more */
    val weightDropDepth: Boolean,
    val evaluationRadius: Int,
    /** Also evaluate along the planned route */
    val evaluateRoute: Boolean,
    /** Multiplier on Baritone's search time limits */
    val searchTimeFactor: Double,
    /** A more exact (slower) A* heuristic */
    val exactHeuristic: Boolean,
    val replanPlayers: Boolean,
    val replanMobs: Boolean,
    /** Zone evaluation budget per tick */
    val evaluationSliceMicros: Int,
    /** Allowed fall height with NoFall on */
    val noFallHeight: Int,
)

object Planning {

    const val DEFAULT = 3

    private val LEVELS = listOf(
        PlanningParams(2, false, 2, false, 48, false, 1.0, false, false, false, 500, 8),
        PlanningParams(3, false, 3, false, 72, false, 1.5, false, false, false, 750, 14),
        PlanningParams(4, true, 4, false, 96, false, 2.0, false, true, false, 1_000, 20),
        PlanningParams(7, true, 6, true, 128, false, 3.0, false, true, false, 1_500, 30),
        PlanningParams(10, true, 8, true, 160, true, 4.0, true, true, true, 2_000, 40),
    )

    fun params(level: Int): PlanningParams = LEVELS[level.coerceIn(1, 5) - 1]
}
