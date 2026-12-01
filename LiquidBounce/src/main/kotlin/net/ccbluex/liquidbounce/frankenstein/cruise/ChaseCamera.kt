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

import net.minecraft.client.CameraType

/**
 * What [ChaseCamera.tick] reads on one tick.
 *
 * @property enabled the ChaseCamera setting.
 * @property phase the cruise phase of this tick.
 * @property newTrip the cruise that began last did not continue the trip before it.
 * @property perspective the game's perspective now.
 * @property driving an automation task drives the player now, whoever has the view.
 */
internal data class ChaseInputs(
    val enabled: Boolean,
    val phase: CruisePhase,
    val newTrip: Boolean,
    val perspective: CameraType,
    val driving: Boolean,
)

/**
 * The chase camera: when a cruise takes the view in first person it switches to third person from behind,
 * and puts first person back when the cruise is over. The user's own choice wins: once the perspective
 * changes during a trip without this class asking for it (V), nothing is switched or put back for the
 * rest of that trip. The choice is forgotten only when the automation has stopped in between: a cruise
 * that was merely blocked for a while (FreeLook, FreeCam, Cruise switched off and on) while the task kept
 * driving is still the same trip here. Pure: it decides, the controller sets the perspective.
 */
internal class ChaseCamera {
    private var previous = CruisePhase.OFF

    /** Cruise made the switch and the perspective has stayed where cruise put it. */
    var switched = false
        private set

    /** Nothing has driven the player at some point since the last cruise. */
    private var idle = true

    /** The user changed the perspective during this trip. */
    private var userChose = false

    /** The perspective at the end of the last tick of this cruise; null while no cruise runs. */
    private var last: CameraType? = null

    /** One tick. Returns the perspective to set, or null to leave it as it is. */
    fun tick(i: ChaseInputs): CameraType? {
        val from = previous
        previous = i.phase
        if (i.phase == CruisePhase.OFF) {
            idle = idle || !i.driving
        } else if (from == CruisePhase.OFF) {
            if (i.newTrip && idle) {
                userChose = false
            }
            idle = false
        }
        if (last != null && i.perspective != last) {
            userChose = true
            switched = false
        }
        val wanted = when {
            i.phase == CruisePhase.OFF -> restore(i.perspective)
            i.phase.holdsView && !from.holdsView -> chase(i)
            else -> null
        }
        last = (wanted ?: i.perspective).takeIf { i.phase != CruisePhase.OFF }
        return wanted
    }

    /** The cruise is over: first person again, if cruise left it and the user has not chosen since. */
    private fun restore(perspective: CameraType): CameraType? {
        val mine = switched && perspective == CameraType.THIRD_PERSON_BACK
        switched = false
        return CameraType.FIRST_PERSON.takeIf { mine }
    }

    /** The cruise takes the view: go behind the player, unless the user is there or chose otherwise. */
    private fun chase(i: ChaseInputs): CameraType? {
        if (!i.enabled || userChose || i.perspective != CameraType.FIRST_PERSON) {
            return null
        }
        switched = true
        return CameraType.THIRD_PERSON_BACK
    }
}
