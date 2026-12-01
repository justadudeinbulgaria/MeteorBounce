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

import net.ccbluex.liquidbounce.config.types.list.Tagged

/** What a movement key does to a running cruise. */
internal enum class MovementKeyDisengage(override val tag: String) : Tagged {
    OFF("Off"),
    DOUBLE_TAP("DoubleTap"),
    SINGLE_TAP("SingleTap")
}

/** The movement keys that can end a cruise. */
internal enum class CruiseKey { FORWARD, BACK, LEFT, RIGHT, JUMP }

/**
 * Decides when presses of a movement key end the cruise. It sees presses only: the caller passes
 * `pressed = false` for key repeats, and feeds nothing while a screen is open.
 */
internal class CruiseTapDetector {

    private var firstKey: CruiseKey? = null
    private var firstAtMs = 0L

    /** The key that caused a disengage; it is not fed as movement until it is released. */
    var suppressed: CruiseKey? = null
        private set

    /** Returns true when this key event ends the cruise. */
    fun onKey(key: CruiseKey, pressed: Boolean, nowMs: Long, mode: MovementKeyDisengage, windowMs: Int): Boolean {
        if (!pressed || mode == MovementKeyDisengage.OFF) return false

        val second = firstKey == key && nowMs - firstAtMs <= windowMs
        if (mode == MovementKeyDisengage.SINGLE_TAP || second) {
            firstKey = null
            suppressed = key
            return true
        }

        firstKey = key
        firstAtMs = nowMs
        return false
    }

    fun onRelease(key: CruiseKey) {
        if (suppressed == key) suppressed = null
    }

    fun reset() {
        firstKey = null
        suppressed = null
    }
}
