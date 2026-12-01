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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import com.google.gson.Gson

/** Saves [Overrides.State] in the client config */
object RuleOverridesCodec {
    private val gson = Gson()

    fun encode(state: Overrides.State): String = gson.toJson(state)

    fun decode(text: String): Overrides.State? {
        if (text.isBlank()) return null
        return runCatching { gson.fromJson(text, Overrides.State::class.java) }.getOrNull()
            ?.takeIf { (it.applied as Map<*, *>?) != null && (it.original as Map<*, *>?) != null }
    }
}
