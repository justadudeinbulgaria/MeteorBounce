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
package net.ccbluex.liquidbounce.integration.theme.component.hud

/**
 * Remembers the last valid target for [lingerMs] after it stops being active, so a target card does
 * not flicker when the crosshair slips off for a moment. A target that stops being valid (dead,
 * removed) is dropped at once.
 */
class StickyTarget<T : Any>(private val lingerMs: Long, private val isValid: (T) -> Boolean) {

    private var target: T? = null
    private var lastSeenMs = 0L

    fun update(active: T?, nowMs: Long): T? {
        if (active != null && isValid(active)) {
            target = active
            lastSeenMs = nowMs
            return active
        }

        val remembered = target ?: return null
        if (!isValid(remembered) || nowMs - lastSeenMs > lingerMs) {
            target = null
            return null
        }
        return remembered
    }

    fun clear() {
        target = null
    }
}
