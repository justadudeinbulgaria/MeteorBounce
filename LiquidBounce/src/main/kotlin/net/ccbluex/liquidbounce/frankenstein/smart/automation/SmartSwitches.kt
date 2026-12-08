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

import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartAutomation
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartProfiles
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartUtility

private const val NO_FALL_LINK = "noFall"

/**
 * The pause after an update: what was asked for while the master is on once the update's other
 * fields are applied, otherwise [current] unchanged.
 */
internal fun pauseAfterUpdate(requested: Boolean?, masterOn: Boolean, current: Boolean): Boolean =
    if (requested != null && masterOn) requested else current

/**
 * Each feature's own on/off switch. Existing settings are reused, so a feature has exactly one
 * switch whether it is changed here, in its module's settings or by a command. Only [apply], the
 * Smart tab's way in, locks the unsafe ones while the master is off; the settings and commands do not.
 */
internal object SmartSwitches {

    fun isOn(feature: SmartFeature): Boolean = when (feature) {
        SmartFeature.AUTO_TOOL -> ModuleSmartUtility.autoTool
        SmartFeature.SAFE_WALK -> ModuleSmartUtility.safeWalkAssist
        SmartFeature.FAST_PLACE -> ModuleSmartUtility.smartFastPlace
        SmartFeature.AUTO_FISH -> ModuleSmartUtility.smartAutoFish
        SmartFeature.HOLE_ALERT -> ModuleSmartUtility.combatHoleAlert
        SmartFeature.TOTEM_ON_DANGER -> ModuleSmartProfiles.totemOnDanger
        SmartFeature.SURVIVAL_SUPERVISOR -> ModuleSmartAutomation.survivalSupervisor
        SmartFeature.DANGER_ALERTS -> ModuleSmartProfiles.dangerAlerts
        SmartFeature.ACTIVITY_PROFILES -> ModuleSmartAutomation.activityProfiles
        SmartFeature.SMART_VISUALS -> ModuleSmartAutomation.smartVisuals
        SmartFeature.LAVA_WALK_LINK -> ModuleSmartAutomation.lavaWalkLink
        SmartFeature.SMART_TRAVEL -> ModuleBaritone.SmartSettings.autoUpgradeGoto
        SmartFeature.NO_FALL_LINK -> NO_FALL_LINK in ModuleBaritone.ModuleLinks.on
    }

    fun set(feature: SmartFeature, on: Boolean) {
        when (feature) {
            SmartFeature.AUTO_TOOL -> ModuleSmartUtility.autoTool = on
            SmartFeature.SAFE_WALK -> ModuleSmartUtility.safeWalkAssist = on
            SmartFeature.FAST_PLACE -> ModuleSmartUtility.smartFastPlace = on
            SmartFeature.AUTO_FISH -> ModuleSmartUtility.smartAutoFish = on
            SmartFeature.HOLE_ALERT -> ModuleSmartUtility.combatHoleAlert = on
            SmartFeature.TOTEM_ON_DANGER -> ModuleSmartProfiles.totemOnDanger = on
            SmartFeature.SURVIVAL_SUPERVISOR -> ModuleSmartAutomation.survivalSupervisor = on
            SmartFeature.DANGER_ALERTS -> ModuleSmartProfiles.dangerAlerts = on
            SmartFeature.ACTIVITY_PROFILES -> ModuleSmartAutomation.activityProfiles = on
            SmartFeature.SMART_VISUALS -> ModuleSmartAutomation.smartVisuals = on
            SmartFeature.LAVA_WALK_LINK -> ModuleSmartAutomation.lavaWalkLink = on
            SmartFeature.SMART_TRAVEL -> ModuleBaritone.SmartSettings.autoUpgradeGoto = on
            SmartFeature.NO_FALL_LINK -> ModuleBaritone.ModuleLinks.set(NO_FALL_LINK, on)
        }
    }

    /**
     * Applies a REST update, on the game thread, and returns null. An update that names an unknown
     * feature, gives a feature no value, or switches on a feature that is locked while the master is
     * off ([SmartUpdate.lockedFeatures]) is refused whole: the reason is returned and nothing is
     * touched. Pause is set last and only while the master is on after the update, since switching
     * the master clears it.
     */
    fun apply(update: SmartUpdate): String? {
        update.refusal(ModuleSmartAutomation.enabled, ::isOn)?.let { return it }
        update.master?.let { ModuleSmartAutomation.enabled = it }
        update.allowUnsafe?.let { ModuleSmartAutomation.allowUnsafe = it }
        update.showActions?.let { ModuleSmartAutomation.showActions = it }
        for ((id, on) in update.features.orEmpty()) {
            val feature = SmartFeature.byId(id)
            if (feature != null && on != null) set(feature, on)
        }
        ModuleSmartAutomation.pauseActive =
            pauseAfterUpdate(update.paused, ModuleSmartAutomation.enabled, ModuleSmartAutomation.pauseActive)
        return null
    }
}
