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
 * A value recomputed at most every [intervalMs]: HUD cards draw every frame, but counts over all
 * modules or entities only need refreshing a few times a second.
 */
class Throttled<T>(private val intervalMs: Long = 250L, private val compute: () -> T) {

    private var value: T? = null
    private var computedAt = 0L

    fun get(nowMs: Long = System.currentTimeMillis()): T {
        val current = value
        if (current != null && nowMs - computedAt < intervalMs) return current
        return compute().also {
            value = it
            computedAt = nowMs
        }
    }

    /** Recompute on the next [get] */
    fun invalidate() {
        value = null
    }
}
