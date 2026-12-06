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

import net.minecraft.core.BlockPos
import kotlin.math.roundToInt

enum class BaritoneProcess(val label: String) {
    IDLE("Idle"),
    GOTO("Going to"),
    MINE("Mining"),
    FOLLOW("Following"),
    EXPLORE("Exploring"),
    FARM("Farming"),
    BUILD("Building"),
    ELYTRA("Flying"),
    CUSTOM("Working")
}

/** [total] is null when the task has no target count (mine everything, explore). */
data class BaritoneProgress(val done: Int, val total: Int?)

/**
 * What Baritone is doing, rebuilt once per client tick by [BaritoneService]. Everything that shows
 * Baritone's state (HUD, notifications, screen, bridge API) reads this snapshot instead of asking
 * Baritone itself.
 */
data class BaritoneStatus(
    val available: Boolean,
    val unavailableReason: String?,
    val source: Source,
    val process: BaritoneProcess,
    /** Short goal description: "100 64 -200", "diamond_ore", "Steve" */
    val goalText: String?,
    val goal: BlockPos?,
    /** Metres from the player to [goal] */
    val distance: Double?,
    val etaTicks: Int?,
    val progress: BaritoneProgress?,
    /** Owners holding a pause, in the order they paused */
    val pausedBy: List<String>,
    val lastFailure: String?,
    /** Who started the current task: "user", "screen", "queue", "Meteor InfinityMiner", ... */
    val owner: String?,
    val pathLength: Int?,
    /** Baritone reported arriving at the goal since the last task started */
    val reachedGoal: Boolean = false,
    /** The elytra pilot's phase while it flies ("taking off", "cruising", …) */
    val phase: String? = null,
    /** Stopped explicitly via [BaritoneService.stop] rather than arriving or failing */
    val explicitlyStopped: Boolean = false,
) {

    /** BUNDLED: our nested baritone-meteor. STANDALONE: the user's own Baritone mod. */
    enum class Source { BUNDLED, STANDALONE, NONE }

    val isActive: Boolean
        get() = available && process != BaritoneProcess.IDLE

    fun headline(): String {
        if (!available) return "Baritone unavailable: ${unavailableReason ?: "unknown reason"}"
        if (process == BaritoneProcess.IDLE) return process.label

        val target = goalText?.let { " $it" }.orEmpty()
        val count = progress?.let { p -> p.total?.let { ": ${p.done}/$it" } ?: ": ${p.done}" }.orEmpty()
        return "${process.label}$target$count"
    }

    /** Second line: pause reason, failure, or distance and ETA. */
    fun detail(): String? {
        if (!available) return null
        if (pausedBy.isNotEmpty()) return "Paused by ${pausedBy.joinToString()}"
        if (process == BaritoneProcess.IDLE) return lastFailure?.let { "Failed: $it" }

        val parts = ArrayList<String>(3)
        phase?.let { parts += it }
        distance?.let { parts += "${it.roundToInt()} m" }
        etaTicks?.let { parts += "ETA ${formatTicks(it)}" }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    companion object {
        val IDLE = BaritoneStatus(
            available = false,
            unavailableReason = null,
            source = Source.NONE,
            process = BaritoneProcess.IDLE,
            goalText = null,
            goal = null,
            distance = null,
            etaTicks = null,
            progress = null,
            pausedBy = emptyList(),
            lastFailure = null,
            owner = null,
            pathLength = null
        )

        fun unavailable(reason: String) = IDLE.copy(available = false, unavailableReason = reason)

        /** 600 → "0:30", 74500 → "1:02:05" */
        fun formatTicks(ticks: Int): String {
            val total = ticks / 20
            val hours = total / 3600
            val minutes = total % 3600 / 60
            val seconds = total % 60
            return if (hours > 0) {
                "%d:%02d:%02d".format(hours, minutes, seconds)
            } else {
                "%d:%02d".format(minutes, seconds)
            }
        }
    }
}
