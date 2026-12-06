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

package net.ccbluex.liquidbounce.frankenstein.baritone

enum class BaritoneTransition { STARTED, GOAL_REACHED, FAILED, PAUSED, RESUMED, CANCELLED }

/** Within this distance of the goal a finished task counts as having reached it */
private const val REACHED_DISTANCE = 1.5

/** What changed between two consecutive [BaritoneStatus] snapshots. */
fun transitions(old: BaritoneStatus, new: BaritoneStatus): List<BaritoneTransition> {
    if (!old.available && !new.available) return emptyList()
    val result = ArrayList<BaritoneTransition>(2)

    val wasActive = old.isActive
    val isActive = new.isActive
    when {
        !wasActive && isActive -> result += BaritoneTransition.STARTED
        wasActive && isActive && (old.process != new.process || old.goalText != new.goalText) ->
            result += BaritoneTransition.STARTED
        wasActive && !isActive -> result += finishOf(old, new)
    }

    if (old.pausedBy.isEmpty() && new.pausedBy.isNotEmpty()) result += BaritoneTransition.PAUSED
    if (old.pausedBy.isNotEmpty() && new.pausedBy.isEmpty()) result += BaritoneTransition.RESUMED
    return result
}

private fun finishOf(old: BaritoneStatus, new: BaritoneStatus): BaritoneTransition {
    if (new.explicitlyStopped) return BaritoneTransition.CANCELLED
    if (new.lastFailure != null) return BaritoneTransition.FAILED

    val nearGoal = old.distance?.let { it <= REACHED_DISTANCE } == true
    val countReached = old.progress?.let { p -> p.total?.let { p.done >= it } } == true
    return if (new.reachedGoal || nearGoal || countReached) {
        BaritoneTransition.GOAL_REACHED
    } else {
        BaritoneTransition.CANCELLED
    }
}
