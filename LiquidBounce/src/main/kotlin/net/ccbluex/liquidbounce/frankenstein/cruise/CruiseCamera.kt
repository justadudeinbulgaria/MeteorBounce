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

import net.ccbluex.liquidbounce.utils.client.mc

/** What the camera mixin reads: whether the cruise view replaces the entity's view angles, and the angles. */
internal object CruiseCamera {

    @JvmStatic
    fun holdsView(): Boolean = CruiseController.viewHeld

    @JvmStatic
    fun yaw(): Float = CruiseController.angles.yawAt(mc.deltaTracker.getGameTimeDeltaPartialTick(true))

    @JvmStatic
    fun pitch(): Float = CruiseController.angles.pitch
}
