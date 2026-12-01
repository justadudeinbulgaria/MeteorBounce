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
package net.ccbluex.liquidbounce.config

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.ClientShutdownEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ModuleManager.modulesConfig

/**
 * Saves the modules config at most once per burst of changes from the user interface: a slider
 * drag or typing in a field used to write the whole file on the game thread for every step.
 */
internal object ModulesConfigSaver : EventListener {

    private const val QUIET_MS = 500L

    private val coalescer = SaveCoalescer(QUIET_MS) { ConfigSystem.store(modulesConfig) }

    /** Schedules a save; safe from any thread */
    fun requestSave() = coalescer.request()

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        coalescer.poll()
    }

    @Suppress("unused")
    private val shutdownHandler = handler<ClientShutdownEvent> {
        coalescer.flush()
    }
}
