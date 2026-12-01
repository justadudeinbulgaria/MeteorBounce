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

package net.ccbluex.liquidbounce.frankenstein.util

import net.ccbluex.liquidbounce.utils.input.InputBind

/**
 * Short key name for display and conflict matching, e.g. "R", "LEFT_SHIFT" or "None".
 * Upstream LiquidBounce removed its own `keyName`; this keeps the same format.
 */
val InputBind.keyName: String
    get() = if (isUnbound) {
        "None"
    } else {
        boundKey.name
            .split('.')
            .drop(2) // "key.keyboard" / "key.mouse"
            .joinToString(separator = "_")
            .uppercase()
    }
