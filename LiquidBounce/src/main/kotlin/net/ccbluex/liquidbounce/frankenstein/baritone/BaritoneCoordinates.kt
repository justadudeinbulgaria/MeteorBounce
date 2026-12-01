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

/** "100" → 100, "~" → [base], "~10" → base + 10, as in vanilla commands. */
fun parseCoordinate(token: String, base: Int): Int {
    if (token.startsWith("~")) {
        val offset = token.substring(1)
        if (offset.isEmpty()) return base
        return base + (offset.toIntOrNull() ?: throw IllegalArgumentException("'$token' is not a coordinate"))
    }
    return token.toIntOrNull() ?: throw IllegalArgumentException("'$token' is not a coordinate")
}
