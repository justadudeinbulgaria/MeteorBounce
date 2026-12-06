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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis

import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.Level

/**
 * Formats world block coordinates into clipboard-ready strings for CoordSnapper.
 */
object CoordFormatter {

    enum class Format {
        XYZ,
        COMMA_XYZ,
        TP_COMMAND,
    }

    fun format(
        x: Int,
        y: Int,
        z: Int,
        format: Format,
        dimensionLabel: String? = null,
    ): String {
        val base = when (format) {
            Format.XYZ -> "$x $y $z"
            Format.COMMA_XYZ -> "$x, $y, $z"
            Format.TP_COMMAND -> "/tp $x $y $z"
        }
        return if (dimensionLabel.isNullOrBlank()) base else "$base [$dimensionLabel]"
    }

    fun dimensionLabel(dimension: ResourceKey<Level>): String = when (dimension) {
        Level.OVERWORLD -> "Overworld"
        Level.NETHER -> "Nether"
        Level.END -> "End"
        else -> dimension.identifier().toString()
    }
}
