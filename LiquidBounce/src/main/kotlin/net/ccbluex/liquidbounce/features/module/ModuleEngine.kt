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
package net.ccbluex.liquidbounce.features.module

/**
 * Which engine a module comes from, as shown in the user interface: LiquidBounce's own modules,
 * ThunderHack and Anubis ports (run by LiquidBounce), Meteor, Wurst and Wurst7-CevAPI hacks.
 */
enum class ModuleEngine(val id: String) {
    LIQUIDBOUNCE("lb"),
    METEOR("meteor"),
    WURST("wurst"),
    CEV("cev"),
    THUNDER("thunder"),
    ANUBIS("anubis");

    companion object {
        fun of(
            isMeteor: Boolean,
            isWurst: Boolean,
            isCev: Boolean,
            isThunder: Boolean,
            isAnubis: Boolean = false,
        ): ModuleEngine = when {
            isMeteor -> METEOR
            isWurst && isCev -> CEV
            isWurst -> WURST
            isThunder -> THUNDER
            isAnubis -> ANUBIS
            else -> LIQUIDBOUNCE
        }
    }
}
