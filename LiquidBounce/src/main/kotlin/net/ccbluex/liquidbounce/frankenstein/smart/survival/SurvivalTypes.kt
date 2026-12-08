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
package net.ccbluex.liquidbounce.frankenstein.smart.survival

/**
 * Immutable status snapshot exposed to telemetry (`.mb smart`, REST `/api/v1/client/bridge/status`,
 * MCP `getSmartStatus`) and sibling automation modules.
 */
@Suppress("LongParameterList")
data class SurvivalStatusSnapshot(
    val enabled: Boolean,
    val activeAction: String?,
    val reason: String?,
    val tungstenSynced: Boolean,
    val rescueFeasible: Boolean,
    val rescuesCompleted: Int,
    val lastAction: String?,
    val lastActionAtMs: Long,
)

/**
 * 7-tier preemptive survival rescue ladder. Water-bucket clutches and unsolicited water-bucket
 * fire placements are explicitly excluded by design.
 */
enum class SurvivalAction(
    val priority: Int,
    val label: String,
    val maxDurationTicks: Int,
    val cooldownTicks: Int,
) {
    ARM_TOTEM(priority = 1, label = "Arm Totem", maxDurationTicks = 10, cooldownTicks = 4),
    ELYTRA_FALL_DEPLOY(priority = 2, label = "Elytra Fall Deploy", maxDurationTicks = 30, cooldownTicks = 6),
    LAVA_ESCAPE(priority = 3, label = "Lava Escape", maxDurationTicks = 120, cooldownTicks = 20),
    BLAST_RETREAT(priority = 4, label = "Blast Retreat", maxDurationTicks = 60, cooldownTicks = 15),
    SUFFOCATE_DIG(priority = 5, label = "Suffocate Dig", maxDurationTicks = 60, cooldownTicks = 15),
    DROWN_SURFACE(priority = 6, label = "Drown Surface", maxDurationTicks = 100, cooldownTicks = 15),
    EAT_RECOVERY(priority = 7, label = "Eat Recovery", maxDurationTicks = 55, cooldownTicks = 20),
}

enum class SurvivalActionDetail {
    NONE,
    EQUIP_TOTEM,
    DEPLOY_ELYTRA,
    DRINK_FIRE_RES,
    ESCAPE_LAVA_MOVE,
    RETREAT_BLAST,
    DIG_SUFFOCATE,
    SURFACE_WATER,
    EAT_GOLDEN_APPLE,
    EAT_FOOD,
}

enum class SurvivalExecutionMode {
    NONE,
    TUNGSTEN_DIRECTIVE,
    DIRECT_FALLBACK,
    LOCAL_ACTION,
}

enum class RescueFeasibility {
    NOT_NEEDED,
    FEASIBLE,
    UNRECOVERABLE,
    EXHAUSTED,
}

data class SurvivalToggleConfig(
    val autoTotemRescue: Boolean = true,
    val elytraFallRescue: Boolean = true,
    val lavaFireRescue: Boolean = true,
    val blastRetreat: Boolean = true,
    val suffocateRescue: Boolean = true,
    val drownRescue: Boolean = true,
    val autoEatRescue: Boolean = true,
)

data class SurvivalConfig(
    val deferRuleEngineDuringRescue: Boolean = true,
    val toggles: SurvivalToggleConfig = SurvivalToggleConfig(),
    val minEatFoodLevel: Int = 10,
    val criticalEatHealth: Float = 12f,
)

data class SurvivalVitals(
    val effectiveHealth: Float = 20f,
    val foodLevel: Int = 20,
    val airSupply: Int = 300,
    val maxAirSupply: Int = 300,
    val isUnderWater: Boolean = false,
    val isDeadOrDying: Boolean = false,
    val creativeOrSpectator: Boolean = false,
)

data class SurvivalHazardState(
    val isInLava: Boolean = false,
    val isOnFire: Boolean = false,
    val hasFireResistance: Boolean = false,
    val isInWall: Boolean = false,
    val freezingFraction: Float = 0f,
    val fallHeight: Int = 0,
    val waterBelow: Boolean = false,
)

data class SurvivalFallState(
    val fallVoidImminent: Boolean = false,
    val isFallFlying: Boolean = false,
    val onGround: Boolean = true,
    val predictedLethal: Boolean = false,
    val lethalReason: String? = null,
    val hasCriticalDanger: Boolean = false,
)

data class SurvivalInventoryState(
    val hasTotemInOffhand: Boolean = false,
    val hasTotemInInventory: Boolean = false,
    val elytraEquippedUsable: Boolean = false,
    val elytraInHotbarOrInvUsable: Boolean = false,
    val hasFireResistancePotionInHotbar: Boolean = false,
    val hasGoldenAppleInHotbar: Boolean = false,
    val hasFoodInHotbar: Boolean = false,
)

data class SurvivalBlastThreat(
    val distance: Double,
    val x: Double,
    val y: Double,
    val z: Double,
    val label: String,
    val isCreeper: Boolean = false,
)

data class SurvivalInput(
    val tick: Long = 0L,
    val vitals: SurvivalVitals = SurvivalVitals(),
    val hazards: SurvivalHazardState = SurvivalHazardState(),
    val fall: SurvivalFallState = SurvivalFallState(),
    val inventory: SurvivalInventoryState = SurvivalInventoryState(),
    val blastThreat: SurvivalBlastThreat? = null,
    val tungstenAvailable: Boolean = false,
)

data class SurvivalPlan(
    val action: SurvivalAction? = null,
    val detail: SurvivalActionDetail = SurvivalActionDetail.NONE,
    val reason: String? = null,
    val mode: SurvivalExecutionMode = SurvivalExecutionMode.NONE,
    val feasibility: RescueFeasibility = RescueFeasibility.NOT_NEEDED,
    val requiresVehicleDismount: Boolean = false,
    val threat: SurvivalBlastThreat? = null,
) {
    val rescueFeasible: Boolean
        get() = feasibility == RescueFeasibility.FEASIBLE

    val rescueExhausted: Boolean
        get() = feasibility == RescueFeasibility.EXHAUSTED
}
