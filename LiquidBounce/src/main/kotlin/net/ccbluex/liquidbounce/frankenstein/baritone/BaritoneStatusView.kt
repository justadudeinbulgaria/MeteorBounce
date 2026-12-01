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

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.EvaluationService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleEngine
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleHold
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesService

/** What the web UI and the bridge API get: the status with its display text and the queue. */
data class BaritoneStatusView(
    val available: Boolean,
    val unavailableReason: String?,
    val source: String,
    val process: String,
    val processLabel: String,
    val headline: String,
    val detail: String?,
    val goalText: String?,
    val goal: Position?,
    val distance: Double?,
    val etaTicks: Int?,
    val eta: String?,
    val progressDone: Int?,
    val progressTotal: Int?,
    val pausedBy: List<String>,
    val lastFailure: String?,
    val owner: String?,
    val pathLength: Int?,
    val queue: QueueView,
    /** Rules: the profile that applies here, the last safety rating, a rule's pause or stop */
    val profile: String? = null,
    val rating: Int? = null,
    val ruleHold: String? = null,
) {
    data class Position(val x: Int, val y: Int, val z: Int)

    data class QueueView(val tasks: List<String>, val current: Int?, val failurePolicy: String)
}

fun BaritoneStatus.view(queue: BaritoneTaskQueue = BaritoneService.queue) = BaritoneStatusView(
    available = available,
    unavailableReason = unavailableReason,
    source = source.name,
    process = process.name,
    processLabel = process.label,
    headline = headline(),
    detail = detail(),
    goalText = goalText,
    goal = goal?.let { BaritoneStatusView.Position(it.x, it.y, it.z) },
    distance = distance,
    etaTicks = etaTicks,
    eta = etaTicks?.let(BaritoneStatus::formatTicks),
    progressDone = progress?.done,
    progressTotal = progress?.total,
    pausedBy = pausedBy,
    lastFailure = lastFailure,
    owner = owner,
    pathLength = pathLength,
    queue = BaritoneStatusView.QueueView(queue.tasks.map { it.command }, queue.currentIndex, queue.failurePolicy.name),
    profile = RulesService.activeProfile.name,
    rating = EvaluationService.latest?.rating,
    // A rule's stop matters only while nothing runs; a running task shows its pauses
    ruleHold = RuleHold.text(pausedBy, RuleEngine.stoppedBy.takeIf { !isActive }),
)
