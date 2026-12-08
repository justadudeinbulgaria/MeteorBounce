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


package net.ccbluex.liquidbounce.frankenstein.smart.automation

import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Activity
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Danger

/** What a smart feature can cost the player: nothing, health (HURT) or a server flag (FLAG). */
internal enum class Risk {
    SAFE, HURT, FLAG;

    /** Unsafe features only act while AllowUnsafe is on, whichever kind of risk they carry. */
    val unsafe: Boolean get() = this != SAFE
}

/** Only an ACTION is refused by the pause key; alerts and visuals keep informing the player. */
internal enum class Kind { ACTION, ALERT, VISUAL }

internal enum class FeatureState {
    /** The master or the feature's own switch is off. */
    OFF,

    /** Allowed, and the situation it is meant for is present. */
    ACTIVE,

    /** Allowed, but the situation it is meant for is not present. */
    WAITING,

    /** Carries a risk and AllowUnsafe is off. */
    BLOCKED_UNSAFE,

    /** An action held back by the pause key. */
    PAUSED;

    val canAct: Boolean get() = this == ACTIVE || this == WAITING
}

/**
 * When a feature is expected to act. Matches when the activity is listed, or Baritone is pathing and
 * PATHING is listed (a path keeps running under COMBAT or FLIGHT), or danger is at least [minDanger].
 */
internal data class SmartSituation(val activities: Set<Activity>, val minDanger: Danger? = null) {

    fun matches(activity: Activity, danger: Danger, pathing: Boolean): Boolean =
        activity in activities ||
            (pathing && Activity.PATHING in activities) ||
            (minDanger != null && danger >= minDanger)

    /** Shown in the Smart tab: "Any", or the listed activities followed by the danger threshold. */
    val label: String
        get() {
            if (activities.size == Activity.entries.size) return "Any"
            val dangerPart = when (minDanger) {
                null, Danger.NONE -> null
                Danger.ELEVATED -> "danger elevated+"
                Danger.CRITICAL -> "danger critical"
            }
            return (activities.map { it.displayName } + listOfNotNull(dangerPart)).joinToString(", ")
        }
}

private val ANY = SmartSituation(Activity.entries.toSet())

private fun during(vararg activities: Activity, minDanger: Danger? = null) =
    SmartSituation(linkedSetOf(*activities), minDanger)

/**
 * Every smart feature the master switch governs. [id] is the stable key used by REST, the theme and
 * the config; the order here is the order the Smart tab lists them in.
 */
internal enum class SmartFeature(
    val id: String,
    val displayName: String,
    val situation: SmartSituation,
    val risk: Risk,
    val kind: Kind,
) {
    AUTO_TOOL(
        "autoTool", "AutoTool", during(Activity.MINING, Activity.BUILDING, Activity.PATHING), Risk.SAFE, Kind.ACTION,
    ),
    SAFE_WALK(
        "safeWalk", "SafeWalk Assist",
        // COMBAT too: a mob hit near a ledge must not turn ledge protection off
        during(Activity.IDLE, Activity.MINING, Activity.BUILDING, Activity.PATHING, Activity.COMBAT),
        Risk.SAFE, Kind.ACTION,
    ),
    FAST_PLACE("fastPlace", "FastPlace", during(Activity.BUILDING), Risk.SAFE, Kind.ACTION),
    AUTO_FISH("autoFish", "AutoFish", during(Activity.IDLE), Risk.FLAG, Kind.ACTION),
    HOLE_ALERT(
        "holeAlert", "Combat Hole Alert", during(Activity.COMBAT, minDanger = Danger.ELEVATED), Risk.SAFE, Kind.ALERT,
    ),
    TOTEM_ON_DANGER("totemOnDanger", "Totem On Danger", during(minDanger = Danger.CRITICAL), Risk.SAFE, Kind.ACTION),
    SURVIVAL_SUPERVISOR("survivalSupervisor", "Survival Supervisor", ANY, Risk.SAFE, Kind.ACTION),
    DANGER_ALERTS("dangerAlerts", "Danger Alerts", ANY, Risk.SAFE, Kind.ALERT),
    ACTIVITY_PROFILES("activityProfiles", "Activity Profiles", ANY, Risk.SAFE, Kind.ACTION),
    SMART_TRAVEL("smartTravel", "Smart Travel", ANY, Risk.HURT, Kind.ACTION),
    LAVA_WALK_LINK("lavaWalkLink", "Lava-walk link", ANY, Risk.HURT, Kind.ACTION),
    NO_FALL_LINK("noFallLink", "NoFall link", ANY, Risk.HURT, Kind.ACTION),
    SMART_VISUALS("smartVisuals", "SmartVisuals", ANY, Risk.SAFE, Kind.VISUAL);

    companion object {
        private val BY_ID = entries.associateBy { it.id }

        fun byId(id: String): SmartFeature? = BY_ID[id]
    }
}
