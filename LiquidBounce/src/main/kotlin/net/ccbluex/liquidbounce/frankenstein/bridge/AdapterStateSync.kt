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

package net.ccbluex.liquidbounce.frankenstein.bridge

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.utils.client.inGame
import net.ccbluex.liquidbounce.utils.client.logger

/**
 * Keeps the enabled state of Meteor/Wurst adapters and their sandboxed modules in agreement.
 *
 * Adapters only push LiquidBounce -> engine from onEnabled/onDisabled, which misses two cases:
 * - toggles made outside a world never reach the engine ([ClientModule.onToggled] returns early),
 *   so a module switched off in the main menu kept running after the next join;
 * - engines change state on their own (Meteor modules toggling themselves, Wurst's
 *   disableByConflict and TooManyHax), leaving the ClickGUI showing the wrong state.
 *
 * On joining a world LiquidBounce's state wins; during play the engine's state wins.
 */
object AdapterStateSync : EventListener {

    private var adapters: List<ClientModule> = emptyList()
    private var pendingJoinPush = false
    private var registered = false

    fun register() {
        adapters = ModuleManager.filter { it is MeteorModuleAdapter || it is WurstHackAdapter }
        if (registered) return
        registered = true

        handler<WorldChangeEvent> { event ->
            if (event.world != null) pendingJoinPush = true
        }

        handler<GameTickEvent> {
            if (!inGame) return@handler

            if (pendingJoinPush) {
                pendingJoinPush = false
                pushDisabledStates()
            } else {
                pullEngineStates()
            }
        }

        logger.info("[Frankenstein] Adapter state sync tracking {} adapters.", adapters.size)
    }

    private fun pushDisabledStates() {
        for (adapter in adapters) {
            if (!adapter.enabled && adapter.isEngineActive()) {
                runCatching { adapter.setEngineActive(false) }.onFailure {
                    logger.warn("[Frankenstein] Failed to stop {}: {}", adapter.name, it.message)
                }
            }
        }
    }

    private fun pullEngineStates() {
        for (adapter in adapters) {
            // Until the adapter has been toggled in-game, a mismatch just means the
            // join-time enabling hasn't reached the engine yet
            if (!adapter.calledSinceStartup) continue
            if (OpSecHardenedLock.isModuleBlocked(adapter) ||
                OpSecHardenedLock.isExternalAdapterSuppressed(adapter)
            ) {
                continue
            }

            val engineActive = adapter.isEngineActive()
            if (adapter.enabled != engineActive) {
                // onEnabled/onDisabled guard on the engine state, so this doesn't bounce back
                adapter.enabled = engineActive
            }
        }
    }

    private fun ClientModule.isEngineActive() = when (this) {
        is MeteorModuleAdapter -> meteorModule.isActive
        is WurstHackAdapter -> hack.isEnabled
        else -> enabled
    }

    private fun ClientModule.setEngineActive(active: Boolean) {
        when (this) {
            is MeteorModuleAdapter -> if (active) meteorModule.enable() else meteorModule.disable()
            is WurstHackAdapter -> hack.setEnabled(active)
        }
    }
}
