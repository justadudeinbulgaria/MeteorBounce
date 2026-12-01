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

import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.automation.FeatureState
import net.ccbluex.liquidbounce.frankenstein.smart.automation.FlaggableModules
import net.ccbluex.liquidbounce.frankenstein.smart.automation.ProfileOwnership
import net.ccbluex.liquidbounce.frankenstein.smart.automation.ProfilePlan
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartActions
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomation
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartFeature
import net.ccbluex.liquidbounce.frankenstein.smart.automation.TotemInput
import net.ccbluex.liquidbounce.frankenstein.smart.automation.TotemStep
import net.ccbluex.liquidbounce.frankenstein.smart.automation.totemStep
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.notification

/**
 * Switches module sets with what the player is doing, using [SmartContext]'s activity, and reacts to
 * danger. Everything is opt-in: the lists start empty and danger responses are off.
 *
 * It only ever disables modules it enabled itself. Toggling one of them by hand hands it back to the
 * user, so a profile never fights manual choices.
 *
 * While the SmartAutomation master is on, the profiles and the danger responses run from their
 * switches there, and the gate decides what they may do: a pause, a switched-off feature or a
 * flaggable module without AllowUnsafe keeps a module off until the block lifts.
 */
object ModuleSmartProfiles : ClientModule("SmartProfiles", ModuleCategories.PLAYER) {

    private val combatModules by textList("Combat", ArrayList())
    private val miningModules by textList("Mining", ArrayList())
    private val buildingModules by textList("Building", ArrayList())
    private val flightModules by textList("Flight", ArrayList())
    private val pathingModules by textList("Pathing", ArrayList())
    private val idleModules by textList("Idle", ArrayList())

    internal var totemOnDanger by boolean("TotemOnDanger", false)
    internal var dangerAlerts by boolean("DangerAlerts", true)

    /** Which modules the profiles switched on, and which they would switch on once a block lifts. */
    private val ownership = ProfileOwnership()

    /** Profile modules kept off by a block (pause, Unsafe, switch off) until it lifts. Game thread. */
    internal val heldBack: List<String> get() = ownership.suspended.toList()

    /** Totem module switched on for danger; kept across activity changes until danger has passed. */
    private var ownedTotem: String? = null

    /** A pause took the danger totem away; it comes back at unpause while danger lasts. */
    private var suspendedTotem = false

    private var lastActivity: SmartContext.Activity? = null
    private var lastDanger = SmartContext.Danger.NONE
    private var lastPaused = false
    private var applying = false

    /** While the SmartAutomation master is on, the profiles run from their switches there. */
    override val running: Boolean
        get() = super.running || ModuleSmartAutomation.running

    override fun onEnabled() {
        lastActivity = null
        lastDanger = SmartContext.Danger.NONE
    }

    override fun onDisabled() {
        // Still running from the master: the profiles go on, so the modules stay as they are
        if (!ModuleSmartAutomation.running) {
            releaseAll()
        }
    }

    @Suppress("unused")
    private val toggleHandler = handler<ModuleToggleEvent> { event ->
        // A manual toggle of a module we manage hands it back to the user
        if (!applying) {
            ownership.handBack(event.moduleName)
            if (ownedTotem == event.moduleName) ownedTotem = null
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val activity = SmartContext.activity
        val blocked = blocker()

        // The new profile first: it drops what was suspended for the old activity, so a block that
        // lifted on this tick cannot switch those modules on only to switch them off again
        if (activity != lastActivity) {
            lastActivity = activity
            val plan = ownership.switchTo(modulesFor(activity), { ModuleManager[it]?.enabled == true }, blocked)
            applyPlan(plan, activity)
        }
        applyPlan(ownership.reblock(blocked), activity)

        val danger = SmartContext.danger
        val paused = SmartAutomation.paused
        onDanger(TotemInput(lastDanger, danger, lastPaused, paused, ownedTotem != null, suspendedTotem))
        lastDanger = danger
        lastPaused = paused
    }

    /** The module names in the activity's list, as the modules themselves spell them. */
    private fun modulesFor(activity: SmartContext.Activity): List<String> = when (activity) {
        SmartContext.Activity.COMBAT -> combatModules
        SmartContext.Activity.MINING -> miningModules
        SmartContext.Activity.BUILDING -> buildingModules
        SmartContext.Activity.FLIGHT -> flightModules
        SmartContext.Activity.PATHING -> pathingModules
        SmartContext.Activity.IDLE -> idleModules
    }.map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { name ->
        ModuleManager[name]?.name ?: run {
            logger.warn("[Frankenstein] SmartProfiles: unknown module '{}'", name)
            null
        }
    }

    /**
     * Which modules the profiles must keep off right now. Master off: none, as without the master.
     * Master on: all of them unless the profiles feature is active, and flaggable ones without AllowUnsafe.
     */
    private fun blocker(): (String) -> Boolean {
        if (!SmartAutomation.masterOn) return { false }

        val held = SmartAutomation.state(SmartFeature.ACTIVITY_PROFILES) != FeatureState.ACTIVE
        val allowUnsafe = SmartAutomation.allowUnsafe
        return { held || (!allowUnsafe && FlaggableModules.isFlaggable(it)) }
    }

    /** Disables, then enables, touching only modules whose state differs. */
    private fun applyPlan(plan: ProfilePlan, activity: SmartContext.Activity) {
        if (plan.disable.isEmpty() && plan.enable.isEmpty()) return

        setStates {
            for ((names, state) in listOf(plan.disable to false, plan.enable to true)) {
                for (name in names) {
                    val module = ModuleManager[name]?.takeIf { it.enabled != state } ?: continue
                    module.enabled = state
                    val verb = if (state) "enabled" else "disabled"
                    SmartActions.report(SmartFeature.ACTIVITY_PROFILES, "Profile ${activity.displayName}: $verb $name")
                }
            }
        }
    }

    private fun onDanger(input: TotemInput) {
        val critical = input.danger == SmartContext.Danger.CRITICAL
        if (critical && input.previous != SmartContext.Danger.CRITICAL &&
            dangerAlerts && SmartAutomation.allows(SmartFeature.DANGER_ALERTS)
        ) {
            notification("Danger", SmartContext.dangerReasons.joinToString(", "), NotificationEvent.Severity.ERROR)
        }

        // The step carries the situation and the pause, which is the totem's gate check
        when (totemStep(input)) {
            TotemStep.ARM -> {
                suspendedTotem = false
                if (totemOnDanger) ensureTotem()
            }
            TotemStep.SUSPEND -> {
                releaseTotem()
                suspendedTotem = true
            }
            TotemStep.RELEASE -> releaseTotem()
            TotemStep.NONE -> Unit
        }
        if (input.danger == SmartContext.Danger.NONE) suspendedTotem = false
    }

    /** Makes sure one member of the AutoTotem family runs; prefers whatever the user picked before. */
    private fun ensureTotem() {
        val family = InterconnectManager.getFamilyByModule("AutoTotem") ?: return
        val members = family.memberNames.mapNotNull { ModuleManager[it] }
        if (members.any { it.enabled }) return

        val choice = members.firstOrNull() ?: return
        setStates { choice.enabled = true }
        ownedTotem = choice.name
        logger.info("[Frankenstein] SmartProfiles enabled {} because danger is critical", choice.name)
        SmartActions.report(SmartFeature.TOTEM_ON_DANGER, "AutoTotem armed (danger critical)")
    }

    private fun releaseTotem() {
        val name = ownedTotem ?: return
        ownedTotem = null
        setStates { ModuleManager[name]?.let { if (it.enabled) it.enabled = false } }
    }

    /** Switches off what the profiles and the danger response switched on, and forgets it. */
    internal fun releaseAll() {
        setStates {
            for (name in ownership.releaseAll()) ModuleManager[name]?.let { if (it.enabled) it.enabled = false }
        }
        releaseTotem()
        suspendedTotem = false
        // Start over: the next tick that runs sees a fresh activity and a fresh danger edge
        lastActivity = null
        lastDanger = SmartContext.Danger.NONE
        lastPaused = false
    }

    private inline fun setStates(block: () -> Unit) {
        applying = true
        try {
            block()
        } finally {
            applying = false
        }
    }
}
