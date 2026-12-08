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

import net.ccbluex.liquidbounce.frankenstein.bridge.EngineGuard
import net.ccbluex.liquidbounce.frankenstein.bridge.ModuleCostTracker
import net.ccbluex.liquidbounce.frankenstein.goals.GoalTaskManager
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalSessionState
import net.ccbluex.liquidbounce.frankenstein.goals.planner.ChestMemoryStore
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalSupervisor
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.utils.client.MessageMetadata
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import java.util.Locale

/**
 * Chat reports for `.mb smart` and `.mb perf`.
 */
object SmartReports {

    fun reportSmart(metadata: MessageMetadata) {
        val snap = SmartContext.snapshot
        chat(regular("=== Smart Layer ==="), metadata = metadata)
        val reasonsText = snap.dangerReasons
            .takeIf { it.isNotEmpty() }
            ?.joinToString(prefix = " (", postfix = ")")
            .orEmpty()
        chat(
            regular("Activity: ").append(variable(snap.activity.displayName))
                .append(regular("  Danger: ")).append(variable(snap.danger.name))
                .append(regular(reasonsText)),
            metadata = metadata,
        )
        if (snap.inWorld) reportVitalsAndThreats(snap, metadata)
        reportSurvivalAndSafeguard(metadata)
        reportGoalPlanner(metadata)
        reportLeases(metadata)
        reportConflicts(metadata)
    }

    private fun reportVitalsAndThreats(snap: SmartContextSnapshot, metadata: MessageMetadata) {
        val hp = String.format(Locale.ROOT, "%.1f/%.1f", snap.health, snap.maxHealth)
        val abs = if (snap.absorption > 0f) String.format(Locale.ROOT, " (+%.1f abs)", snap.absorption) else ""
        val armorText = snap.lowestArmorDurabilityPct?.let { "  Armor min: $it%" }.orEmpty()
        val elytraText = snap.elytraDurabilityRemaining?.let { "  Elytra: $it" }.orEmpty()
        chat(
            regular("Vitals: ").append(variable("$hp$abs"))
                .append(regular("  Food: ")).append(variable("${snap.foodLevel}"))
                .append(regular("  Air: ")).append(variable("${snap.airSupply}/${snap.maxAirSupply}"))
                .append(regular("$armorText$elytraText")),
            metadata = metadata,
        )

        val extras = ArrayList<String>(4)
        snap.nearestCreeperFuseDist?.let { extras += String.format(Locale.ROOT, "creeper %.1fm", it) }
        snap.nearestArmedExplosiveDist?.let { extras += String.format(Locale.ROOT, "explosive %.1fm", it) }
        if (snap.predictedLethal) extras += String.format(Locale.ROOT, "lethal %.1f dmg", snap.predictedDamage)
        val extraSuffix = if (extras.isEmpty()) "" else " (${extras.joinToString(", ")})"
        chat(
            regular("Threats: ").append(variable("${snap.nearbyHostilePlayers} players, ${snap.nearbyHostileMobs} mobs"))
                .append(regular(extraSuffix)),
            metadata = metadata,
        )
    }

    private fun reportSurvivalAndSafeguard(metadata: MessageMetadata) {
        val survival = SurvivalSupervisor.statusSnapshot()
        val survivalState = if (survival.enabled) "ON" else "OFF"
        val actionLabel = survival.activeAction?.let { action ->
            val reasonPart = survival.reason?.let { " ($it)" }.orEmpty()
            "$action$reasonPart"
        } ?: "idle"
        chat(
            regular("SurvivalSupervisor: ").append(variable(survivalState))
                .append(regular("  Action: ")).append(variable(actionLabel))
                .append(regular("  Tungsten sync: ")).append(variable(if (survival.tungstenSynced) "yes" else "no"))
                .append(regular("  Rescues: ")).append(variable("${survival.rescuesCompleted}")),
            metadata = metadata,
        )

        val safeguard = runCatching { TungstenEngine.safeguardSnapshot() }.getOrNull()
        val guardLabel = when {
            safeguard == null -> "unavailable"
            safeguard.tripped ->
                "TRIPPED (${safeguard.circuitRemainingTicks}t left: ${safeguard.lastFailureReason ?: "unknown"})"
            else -> "OK"
        }
        chat(
            regular("TungstenSafeguard: ").append(variable(guardLabel))
                .append(regular("  Failures: ")).append(variable("${safeguard?.consecutiveFailures ?: 0}"))
                .append(regular("  Trips: ")).append(variable("${safeguard?.totalTrips ?: 0}")),
            metadata = metadata,
        )
    }

    private fun reportGoalPlanner(metadata: MessageMetadata) {
        val goal = GoalTaskManager.statusSnapshot()
        val chests = ChestMemoryStore.count()
        val summary = if (goal.state == GoalSessionState.IDLE) {
            "idle"
        } else {
            buildString {
                append(goal.state.name)
                if (goal.goalLabel.isNotBlank()) append(" (${goal.goalLabel})")
                if (goal.totalSteps > 0) append(" ${goal.completedSteps}/${goal.totalSteps}")
                goal.activeStepLabel?.let { append(" -> $it") }
            }
        }
        chat(
            regular("GoalPlanner: ").append(variable(summary))
                .append(regular("  Remembered chests: ")).append(variable("$chests")),
            metadata = metadata,
        )
    }

    private fun reportLeases(metadata: MessageMetadata) {
        val active = ConflictMonitor.leases.activeLeases()
        val preemptions = ConflictMonitor.leases.totalPreemptions
        if (active.isEmpty()) {
            chat(regular("Resource leases: none (preemptions: $preemptions)"), metadata = metadata)
            return
        }
        chat(regular("Resource leases (${active.size}, preemptions: $preemptions):"), metadata = metadata)
        for (lease in active) {
            val detail = if (lease.reason.isNotEmpty()) " - ${lease.reason}" else ""
            chat(
                variable("  ${lease.resource.displayName}: ")
                    .append(regular("${lease.owner} [${lease.priority.name}]$detail")),
                metadata = metadata,
            )
        }
    }

    private fun reportConflicts(metadata: MessageMetadata) {
        val conflicts = ConflictMonitor.conflicts
        val keybinds = ConflictMonitor.keybindConflicts
        if (conflicts.isEmpty() && keybinds.isEmpty()) {
            chat(regular("No conflicts between modules."), metadata = metadata)
        }
        for (conflict in conflicts) {
            chat(
                variable("${conflict.resource.displayName}: ").append(regular(conflict.modules.joinToString(", ")))
                    .append(regular(" - ${conflict.resource.effect}")),
                metadata = metadata,
            )
        }
        for (conflict in keybinds) {
            val effect = if (conflict.togglesTwice) "toggles the same module twice" else "toggles all of them"
            chat(
                variable("Key ${conflict.key}: ").append(regular(conflict.bindings.joinToString(", ")))
                    .append(regular(" - $effect")),
                metadata = metadata,
            )
        }
        for ((module, reason) in EngineGuard.quarantined) {
            chat(variable("Disabled $module: ").append(regular("kept crashing ($reason)")), metadata = metadata)
        }
    }

    fun reportCosts(metadata: MessageMetadata) {
        val costs = ModuleCostTracker.snapshot(10)
        chat(regular("=== Meteor/Wurst handler time (ms per second, last ~5s) ==="), metadata = metadata)
        if (costs.isEmpty()) {
            chat(regular("No samples yet; run it again in a few seconds."), metadata = metadata)
        }
        for (cost in costs) {
            chat(
                variable("%.2f ms/s".format(cost.msPerSecond))
                    .append(regular("  ${cost.module} (${cost.calls} calls)")),
                metadata = metadata,
            )
        }
    }
}
