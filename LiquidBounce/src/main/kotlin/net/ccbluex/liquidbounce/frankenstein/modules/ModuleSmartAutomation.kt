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

package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.config.autoconfig.AutoConfig
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.KeyboardKeyEvent
import net.ccbluex.liquidbounce.event.events.MouseButtonEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.baritone.SmartTravelCoordinator
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartActions
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartFeature
import net.ccbluex.liquidbounce.frankenstein.smart.automation.nextPause
import net.ccbluex.liquidbounce.frankenstein.smart.automation.pauseAfterWorldChange
import net.ccbluex.liquidbounce.frankenstein.smart.automation.shouldLandUpgradeFlight
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalSupervisor
import net.ccbluex.liquidbounce.utils.client.mc

/**
 * Master switch for the smart features. While it is on, each feature acts only when the gate
 * ([net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomation]) allows it; while it is
 * off, every feature behaves as it does without this module.
 *
 * The pause key holds back smart actions only. It never pauses, stops or lands a Baritone, Tungsten,
 * ElytraPilot or BoatPilot task.
 */
internal object ModuleSmartAutomation : ClientModule("SmartAutomation", ModuleCategories.PLAYER) {

    val pauseBind by bind("PauseAutomation")
        .doNotIncludeWhen { !AutoConfig.includeConfiguration.includeBinds }
    var showActions by boolean("ShowActions", true)

    /** Switches for the safe features that have none of their own elsewhere. */
    internal object Features : ValueGroup("Features") {
        var activityProfiles by boolean("ActivityProfiles", true)
        var smartVisuals by boolean("SmartVisuals", true).onChanged { on ->
            // Switched off under the master, the visuals stop without their own onDisabled
            if (!on && ModuleSmartAutomation.enabled) {
                ModuleSmartVisuals.resetState()
            }
        }
        var survivalSupervisor by boolean("SurvivalSupervisor", true).onChanged { on ->
            if (!on && ModuleSmartAutomation.enabled && !ModuleSurvivalSupervisor.enabled) {
                SurvivalSupervisor.releaseAll()
            }
        }
    }

    /** The Unsafe gate and the one switch owned here whose feature needs it. */
    internal object Unsafe : ValueGroup("Unsafe") {
        var allowUnsafe by boolean("AllowUnsafe", false)
        var lavaWalkLink by boolean("LavaWalkLink", true)
    }

    init {
        tree(Features)
        tree(Unsafe)
    }

    var allowUnsafe: Boolean
        get() = Unsafe.allowUnsafe
        set(value) {
            Unsafe.allowUnsafe = value
        }
    var lavaWalkLink: Boolean
        get() = Unsafe.lavaWalkLink
        set(value) {
            Unsafe.lavaWalkLink = value
        }
    var activityProfiles: Boolean
        get() = Features.activityProfiles
        set(value) {
            Features.activityProfiles = value
        }
    var smartVisuals: Boolean
        get() = Features.smartVisuals
        set(value) {
            Features.smartVisuals = value
        }
    var survivalSupervisor: Boolean
        get() = Features.survivalSupervisor
        set(value) {
            Features.survivalSupervisor = value
        }

    /** Set by the pause key; only meaningful while the module is enabled. */
    @Volatile
    var pauseActive = false

    /**
     * AllowUnsafe as the last tick with the master on saw it. Kept while the master is off on
     * purpose: a flight is only marked while AllowUnsafe is on, so AllowUnsafe switched off during
     * a master-off spell still has to land that flight on the first tick after the master returns.
     */
    private var unsafeWasAllowed = false

    override fun onEnabled() {
        pauseActive = false
    }

    override fun onDisabled() {
        pauseActive = false
        // The helpers ran from the master: give back a slot AutoTool still holds
        if (!ModuleSmartUtility.enabled) {
            ModuleSmartUtility.onDisabled()
        }
        // The profiles ran from the master: release the modules and the totem they switched on
        // (not through its onDisabled, which keeps them while this module still counts as running)
        if (!ModuleSmartProfiles.enabled) {
            ModuleSmartProfiles.releaseAll()
        }
        // The visuals stop here too: drop hole boxes and card opacities they would show stale later
        if (!ModuleSmartVisuals.enabled) {
            ModuleSmartVisuals.resetState()
        }
        // Release survival leases/inputs when SurvivalSupervisor is not independently enabled
        if (!ModuleSurvivalSupervisor.enabled) {
            SurvivalSupervisor.releaseAll()
        }
    }

    /**
     * Always listening. The module's own handlers and [onDisabled] need a world, so a pause left set
     * when the world goes away is cleared here instead.
     */
    private object WorldWatch : EventListener

    @Suppress("unused")
    private val worldHandler = WorldWatch.handler<WorldChangeEvent> {
        pauseActive = pauseAfterWorldChange(pauseBind.action, worldLeft = it.world == null, current = pauseActive)
    }

    // Handlers run only while the module is enabled, so the key works whenever the master is on.
    // A press counts only with no screen open; a release always counts, so a held key cannot stick
    // when a screen opens while it is down.

    @Suppress("unused")
    private val pauseKeyHandler = handler<KeyboardKeyEvent> {
        pauseActive = nextPause(
            pauseBind.action,
            pressed = mc.gui.screen() == null && pauseBind.matchesKeyPress(it),
            released = pauseBind.matchesKeyRelease(it),
            current = pauseActive,
        )
    }

    @Suppress("unused")
    private val pauseMouseHandler = handler<MouseButtonEvent> {
        pauseActive = nextPause(
            pauseBind.action,
            pressed = mc.gui.screen() == null && pauseBind.matchesMousePress(it),
            released = pauseBind.matchesMouseRelease(it),
            current = pauseActive,
        )
    }

    /**
     * The one place Smart Automation ends a running task: AllowUnsafe switched off lands an elytra
     * flight its goto upgrade started. "stopped" ends the flight at the nearest safe spot ("paused"
     * would take off again), and the final walk goes with it, as on a user stop.
     */
    @Suppress("unused")
    private val unsafeOffHandler = handler<GameTickEvent> {
        val land = shouldLandUpgradeFlight(
            unsafeWasAllowed, allowUnsafe, enabled,
            SmartTravelCoordinator.automationFlight && ElytraPilot.active,
        )
        unsafeWasAllowed = allowUnsafe
        if (land) {
            SmartTravelCoordinator.cancel()
            ElytraPilot.requestLand("stopped")
            SmartActions.report(SmartFeature.SMART_TRAVEL, "Elytra flight landing (Unsafe switched off)")
        }
    }
}
