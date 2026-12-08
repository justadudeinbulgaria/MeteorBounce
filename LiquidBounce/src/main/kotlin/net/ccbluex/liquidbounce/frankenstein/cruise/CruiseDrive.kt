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
package net.ccbluex.liquidbounce.frankenstein.cruise

import net.ccbluex.liquidbounce.features.module.modules.render.ModuleFreeCam
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleFreeLook
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritonePauseArbiter
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneProcess
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone.CruiseSettings
import net.ccbluex.liquidbounce.frankenstein.baritone.SmartTravelCoordinator
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.AwarenessService
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.elytra.Phase
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.tungsten.CombatArbitrationMode
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine

/**
 * Reads what the cruise needs from the automations.
 *
 * Cruise changes no Baritone setting. The camera is drawn from the cruise angles whatever Baritone does to
 * the body, so Baritone's look mode stays the one the user's settings give (`LookBehavior.Target.Mode.resolve`:
 * gliding, `elytraFreeLook` picks SERVER or CLIENT; else with `freeLook` off CLIENT, with it on SERVER or
 * NONE by `antiCheatCompatibility` for movement and SERVER or CLIENT by `blockFreeLook` for blocks). Forcing
 * `freeLook` or `blockFreeLook` would change what is sent: CLIENT to NONE sends no path rotation at all, and
 * CLIENT to SERVER sends the body's old rotation on every tick without a target.
 */
internal object CruiseDrive {

    private const val ELYTRA_MODE = "ELYTRA_MPPI"
    private const val BOAT_MODE = "BOAT_MPPI"

    /** The Cruise setting, and the Baritone module it belongs to. */
    val enabled: Boolean
        get() = !OpSecHardenedLock.isLocked && ModuleBaritone.running && CruiseSettings.enabled

    /** Tungsten stands still for combat; no pause hold exists for that, so it is read from the engine. */
    private val combatPaused: Boolean
        get() = TungstenEngine.ownsGroundMovement && TungstenEngine.lastCombatMode == CombatArbitrationMode.FULL_PAUSE

    /** An automation moves the player. */
    val driving: Boolean
        get() = TungstenEngine.isActive || BaritoneService.status.isActive || ElytraPilot.active || BoatPilot.active

    /** The feature that owns the camera and so keeps Cruise off (FreeCam, FreeLook), or null. */
    val blocker: String?
        get() = when {
            OpSecHardenedLock.isLocked -> "OpSec Lock"
            ModuleFreeCam.running -> "FreeCam"
            ModuleFreeLook.running -> "FreeLook"
            else -> null
        }

    /** The inputs of the phase machine for this tick. */
    fun read(disengage: Boolean, phaseMs: Long, newTaskStarted: Boolean = false): CruiseInputs {
        val status = BaritoneService.status
        val driving = driving
        // The flight has ended and something drives: that is the final walk, so its hand-off is over
        if (driving && !ElytraPilot.active) {
            SmartTravelCoordinator.finalWalkUnderWay()
        }
        return CruiseInputs(
            enabled = enabled,
            blockedBy = blocker,
            driving = driving,
            paused = stillPaused(status.pausedBy, BaritonePauseArbiter.isHeldBy(AwarenessService.EAT_OWNER)) ||
                combatPaused,
            elytraActive = pilotSteering(ElytraPilot.active, ElytraPilot.phase),
            legPending = SmartTravelCoordinator.hasPendingFinalWalk || BaritoneService.queue.isRunning,
            disengage = disengage,
            phaseMs = phaseMs,
            newTaskStarted = newTaskStarted,
        )
    }

    /**
     * Whether the trip is paused. [pausedBy] is from Baritone's status, which is read once per tick: on the
     * tick cruise takes a trip in the middle of a bite it can still name the eat hold that was released for
     * it ([eatHeld] is the hold as it is now), and that must not pause the cruise.
     */
    fun stillPaused(pausedBy: List<String>, eatHeld: Boolean): Boolean =
        pausedBy.any { it != AwarenessService.EAT_OWNER || eatHeld }

    /** Why the trip is paused, for the card; null when it is not. */
    fun pauseReason(): String? = BaritonePauseArbiter.holds.firstOrNull()?.reason
        ?: BaritoneService.status.pausedBy.firstOrNull()
        ?: "combat".takeIf { combatPaused }

    /** What moves the player, for the card title. */
    fun driverLabel(process: BaritoneProcess, mode: String): String = when {
        process == BaritoneProcess.ELYTRA || mode == ELYTRA_MODE -> "Flying"
        mode == BOAT_MODE -> "Boat"
        process == BaritoneProcess.MINE -> "Mining"
        else -> "Walking"
    }

    /**
     * Whether the elytra pilot still steers. After a rule pause in flight it lands and then waits on the
     * ground in [Phase.PAUSED], still active: from then on it steers nothing.
     */
    fun pilotSteering(active: Boolean, phase: Phase): Boolean = active && phase != Phase.PAUSED
}
