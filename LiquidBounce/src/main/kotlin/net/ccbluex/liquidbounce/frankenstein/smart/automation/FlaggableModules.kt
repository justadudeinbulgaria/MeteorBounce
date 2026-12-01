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


package net.ccbluex.liquidbounce.frankenstein.smart.automation

import net.ccbluex.liquidbounce.features.module.modules.misc.WATCHDOG_DISRUPTIVE_NAMES
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.RESOURCE_CLAIMS
import net.ccbluex.liquidbounce.frankenstein.smart.moduleBaseName
import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeSimulationGate

/**
 * Modules a server may set the player back for: the movement and timer claimants of the conflict
 * monitor, the modules that rewrite local movement, and the ones the setback watchdog turns off.
 * One set built from those three lists, so they cannot drift apart.
 */
internal object FlaggableModules {

    private val BASE_NAMES: Set<String> =
        RESOURCE_CLAIMS.getValue(ConflictMonitor.Resource.MOVEMENT) +
            RESOURCE_CLAIMS.getValue(ConflictMonitor.Resource.TIMER) +
            NativeSimulationGate.LOCAL_MOVEMENT_MUTATORS

    /** [moduleName] may carry an engine suffix ("Speed - Meteor"); the watchdog names match by `contains`. */
    fun isFlaggable(moduleName: String): Boolean {
        val base = moduleBaseName(moduleName)
        return base in BASE_NAMES || WATCHDOG_DISRUPTIVE_NAMES.any { it in base }
    }
}
