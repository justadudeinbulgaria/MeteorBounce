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

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Number formatting for HUD cards. Independent of the system locale ("19.5", never "19,5") and
 * cheap enough to call every frame.
 */
object HudFormat {

    /** Shown where a value is not known (no server TPS yet, no ping entry) */
    const val UNKNOWN = "—"

    fun oneDecimal(value: Double): String {
        if (!value.isFinite()) return UNKNOWN
        val tenths = (value * 10.0).roundToLong()
        if (tenths == 0L) return "0.0"
        val sign = if (tenths < 0) "-" else ""
        val magnitude = abs(tenths)
        return "$sign${magnitude / 10}.${magnitude % 10}"
    }

    fun whole(value: Double): String =
        if (value.isFinite()) value.roundToLong().toString() else UNKNOWN
}
