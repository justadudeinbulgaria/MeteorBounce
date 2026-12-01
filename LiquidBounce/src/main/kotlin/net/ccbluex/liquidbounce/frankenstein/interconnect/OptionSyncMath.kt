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

package net.ccbluex.liquidbounce.frankenstein.interconnect

/**
 * Unit conversions for syncing same-named options between engines.
 */
internal object OptionSyncMath {

    /**
     * FOV is a half-angle in LiquidBounce and Meteor (max 180 = everything) but the full cone in Wurst
     * (max 360). The engine is recognized by the option's range maximum.
     */
    fun convertFov(value: Double, sourceMax: Double, targetMax: Double): Double = when {
        sourceMax <= 180.0 && targetMax > 180.0 -> value * 2.0
        sourceMax > 180.0 && targetMax <= 180.0 -> value / 2.0
        else -> value
    }
}
