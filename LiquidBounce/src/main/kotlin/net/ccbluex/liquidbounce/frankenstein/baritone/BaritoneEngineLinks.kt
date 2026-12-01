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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraTargetTracker
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleHoleSnap
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.moduleBaseName
import net.ccbluex.liquidbounce.frankenstein.tungsten.CombatArbitrationMode
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.frankenstein.tungsten.classifyCombatArbitration
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.client.notification
import net.ccbluex.liquidbounce.event.events.NotificationEvent.Severity

/** Modules from other engines that start Baritone themselves, in attribution order. */
private val EXTERNAL_DRIVERS = listOf(
    "Meteor" to "InfinityMiner",
    "Meteor" to "Excavator",
    "Meteor" to "StashFinder",
    "Meteor" to "AutoWalk",
    "Wurst" to "LootRunner"
)

/**
 * Names the module that started a Baritone task MeteorBounce did not start, such as
 * "Meteor InfinityMiner", from the names of the enabled modules.
 */
fun inferExternalOwner(enabledModuleNames: Collection<String>): String? {
    val enabled = enabledModuleNames.mapNotNull(::driverKey).toSet()
    return EXTERNAL_DRIVERS.firstOrNull { (engine, name) -> (engine to name.lowercase()) in enabled }
        ?.let { (engine, name) -> "$engine $name" }
}

/** The enabled modules, among [enabledModuleNames], that start Baritone themselves. */
fun externalDrivers(enabledModuleNames: Collection<String>): List<String> {
    val drivers = EXTERNAL_DRIVERS.map { (engine, name) -> engine to name.lowercase() }.toSet()
    return enabledModuleNames.filter { driverKey(it) in drivers }
}

/** "Infinity Miner - Meteor" → ("Meteor", "infinityminer"); null for LiquidBounce modules. */
private fun driverKey(moduleName: String): Pair<String, String>? {
    val engine = when {
        moduleName.endsWith(" - Meteor") -> "Meteor"
        moduleName.endsWith(" - Wurst") -> "Wurst"
        else -> return null
    }
    return engine to moduleBaseName(moduleName)
}

/** Meteor modules that already call `PathManagers.get().pause()` inside Meteor's own codebase. */
private val METEOR_SELF_PAUSING = setOf(
    "killaura",
    "bowaimbot",
    "autoeat",
    "autogap",
    "freecam"
)

/**
 * Whether [BaritoneEngineLinks] should inspect [moduleName] for pause rules.
 * Meteor pauses Baritone itself only for [METEOR_SELF_PAUSING]; Wurst7 has no Baritone pause hooks,
 * and Meteor's CrystalAura/AnchorAura/BedAura do not pause Baritone on their own.
 */
fun shouldEngineLinkInspect(moduleName: String): Boolean {
    if (moduleName.endsWith(" - Meteor") && moduleBaseName(moduleName) in METEOR_SELF_PAUSING) {
        return false
    }
    return true
}

/**
 * Whether `AwarenessService` should hold the `"eat"` pause while eating food.
 * Meteor's `AutoEat` and `AutoGap` pause Baritone through Meteor's `PathManagers`, whereas
 * LiquidBounce's `SmartEat` and Wurst's `AutoEat` rely on `AwarenessService`.
 */
fun shouldAwarenessHandleEating(enabledEaterNames: Collection<String>): Boolean =
    enabledEaterNames.isNotEmpty() && enabledEaterNames.none { it.endsWith(" - Meteor") }

/**
 * Pauses Baritone while a LiquidBounce, ThunderHack, Wurst, or non-self-pausing Meteor module needs
 * the player, and attributes tasks started by Meteor and Wurst.
 */
object BaritoneEngineLinks : EventListener {

    /** A module that takes over the player while [condition] holds. */
    data class PauseRule(val moduleBaseName: String, val reason: String, val condition: (ClientModule) -> Boolean)

    /**
     * Modules that act without LiquidBounce's rotation system. Modules that rotate through it are
     * covered by the rotation rule in [evaluate].
     */
    val pauseRules: List<PauseRule> = listOf(
        PauseRule("killaura", "attacking") { mod ->
            KillAuraTargetTracker.target != null || (mod.name.endsWith(" - Wurst") && SmartContext.nearbyThreats > 0)
        },
        PauseRule("killauralegit", "attacking") { SmartContext.nearbyThreats > 0 },
        PauseRule("multiaura", "attacking") { SmartContext.nearbyThreats > 0 },
        PauseRule("tpaura", "attacking") { SmartContext.nearbyThreats > 0 },
        PauseRule("crystalaura", "fighting") { SmartContext.nearbyThreats > 0 },
        PauseRule("anchoraura", "fighting") { SmartContext.nearbyThreats > 0 },
        PauseRule("bedaura", "fighting") { SmartContext.nearbyThreats > 0 },
        PauseRule("bowaimbot", "aiming") { SmartContext.nearbyThreats > 0 },
        PauseRule("aimassist", "aiming") { SmartContext.nearbyThreats > 0 },
        // ThunderHack's ports target players only and rotate with packets: they act while an enemy is near
        PauseRule("autoanchor", "fighting") { SmartContext.nearbyThreats > 0 },
        PauseRule("thundercrystal", "fighting") { SmartContext.nearbyThreats > 0 },
        PauseRule("pistonaura", "fighting") { SmartContext.nearbyThreats > 0 },
        PauseRule("bowpop", "fighting") { SmartContext.nearbyThreats > 0 },
        PauseRule("holesnap", "moving into a hole") { ModuleHoleSnap.targetHole != null }
    )

    /** Pauses this object took, so it never releases the user's or another system's pause. */
    private val held = HashSet<String>()

    init {
        BaritoneService.externalOwner = {
            inferExternalOwner(ModuleManager.filter { it.enabled }.map { it.name })
        }
        BaritoneService.takeOver = { stopExternalDrivers() }
    }

    /**
     * The user (chat, screen or queue) takes over Baritone: Meteor and Wurst modules that drive it
     * would restart their own task on the next tick, so they are switched off. Returns their names.
     */
    fun stopExternalDrivers(): List<String> {
        val drivers = externalDrivers(ModuleManager.filter { it.enabled }.map { it.name })
        for (name in drivers) ModuleManager[name]?.enabled = false
        if (drivers.isNotEmpty()) {
            notification("Baritone", "Turned off ${drivers.joinToString()} to run your task", Severity.INFO)
        }
        return drivers
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (!BaritoneService.available) return@handler
        if (!BaritoneService.status.isActive && held.isEmpty()) return@handler
        evaluate()
    }

    private fun evaluate() {
        val wanted = wantedPauses()
        for ((owner, reason) in wanted) {
            BaritonePauseArbiter.pause(owner, reason)
            held += owner
        }
        val released = held.filter { it !in wanted }
        for (owner in released) {
            BaritonePauseArbiter.resume(owner)
            held -= owner
        }
    }

    /**
     * Whether [provider] rotating through [RotationManager] should pause Baritone.
     *
     * [ModuleBaritone] itself drives `TungstenExecutor`, `BoatPilot`, and `ElytraPilot` rotations, so
     * it must NEVER pause Baritone. Additionally, mobile combat/aiming modules in
     * [CombatArbitrationMode.CAMERA_LOCK_STRAFE] leave `TungstenEngine` ground movement active with
     * `lockYaw = true`.
     */
    fun shouldPauseForRotationProvider(provider: ClientModule, tungstenGround: Boolean): Boolean {
        if (provider === ModuleBaritone) return false
        if (tungstenGround &&
            classifyCombatArbitration(listOf(provider.name), isEating = false) == CombatArbitrationMode.CAMERA_LOCK_STRAFE
        ) {
            return false
        }
        return true
    }

    /** Owner → reason for every module that needs the player right now. */
    private fun wantedPauses(): Map<String, String> {
        val wanted = HashMap<String, String>()
        val tungstenGround = TungstenEngine.ownsGroundMovement
        RotationManager.activeRotationProvider?.let { provider ->
            if (shouldPauseForRotationProvider(provider, tungstenGround)) {
                wanted[provider.name] = "rotating"
            }
        }

        for (module in ModuleManager) {
            if (!module.enabled || module.name in wanted || !shouldEngineLinkInspect(module.name)) continue
            if (tungstenGround &&
                classifyCombatArbitration(listOf(module.name), isEating = false) == CombatArbitrationMode.CAMERA_LOCK_STRAFE
            ) {
                continue
            }
            val rule = pauseRules.firstOrNull { it.moduleBaseName == moduleBaseName(module.name) } ?: continue
            if (rule.condition(module)) wanted[module.name] = rule.reason
        }
        return wanted
    }
}
