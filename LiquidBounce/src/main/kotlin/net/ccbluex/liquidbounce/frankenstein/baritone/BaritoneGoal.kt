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

/** A goto target, independent of Baritone's own goal classes. */
sealed interface BaritoneGoal {

    fun describe(): String

    data class Block(val x: Int, val y: Int, val z: Int) : BaritoneGoal {
        override fun describe() = "$x $y $z"
    }

    data class XZ(val x: Int, val z: Int) : BaritoneGoal {
        override fun describe() = "$x $z"
    }

    data class Y(val y: Int) : BaritoneGoal {
        override fun describe() = "y=$y"
    }
}
