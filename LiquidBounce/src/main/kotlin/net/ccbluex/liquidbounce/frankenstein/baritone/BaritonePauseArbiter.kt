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

import baritone.api.BaritoneAPI
import baritone.api.IBaritone
import baritone.api.process.IBaritoneProcess
import baritone.api.process.PathingCommand
import baritone.api.process.PathingCommandType
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.client.mc

/**
 * Pauses Baritone for LiquidBounce and ThunderHack modules (and the user's `.b pause`) through one
 * Baritone process that requests a pause while anyone holds one. Meteor's own pause process is
 * separate and untouched.
 */
object BaritonePauseArbiter : EventListener {

    private val ledger = PauseLedger()

    val holds: List<PauseLedger.Hold>
        get() = ledger.holds

    val isPaused: Boolean
        get() = ledger.isPaused || OpSecHardenedLock.isLocked

    fun pause(owner: String, reason: String) {
        if (!ledger.isHeldBy(owner)) logger.info("[Baritone] Paused by {} ({})", owner, reason)
        ledger.pause(owner, reason)
    }

    fun resume(owner: String) {
        if (ledger.isHeldBy(owner)) logger.info("[Baritone] {} released its pause", owner)
        ledger.resume(owner)
    }

    fun isHeldBy(owner: String) = ledger.isHeldBy(owner)

    init {
        BaritoneService.pausedBy = {
            ledger.holds.map { it.owner } + listOfNotNull("opsec".takeIf { OpSecHardenedLock.isLocked })
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (BaritoneService.available && mc.player != null) {
            runCatching { Api.register() }.onFailure {
                logger.warn("[Baritone] Could not register the pause process", it)
            }
        }
    }

    /** A disabled module can no longer release its pause, so drop it here. */
    @Suppress("unused")
    private val toggleHandler = handler<ModuleToggleEvent> { event ->
        if (!event.enabled) resume(event.moduleName)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        ledger.releaseAll()
    }

    private object Api {

        private var registeredOn: IBaritone? = null

        fun register() {
            val baritone = BaritoneAPI.getProvider().primaryBaritone
            if (registeredOn === baritone) return
            baritone.pathingControlManager.registerProcess(PauseProcess)
            registeredOn = baritone
        }

        object PauseProcess : IBaritoneProcess {
            override fun isActive() = ledger.isPaused || OpSecHardenedLock.isLocked

            override fun onTick(calcFailed: Boolean, isSafeToCancel: Boolean): PathingCommand {
                BaritoneAPI.getProvider().primaryBaritone.inputOverrideHandler.clearAllKeys()
                return PathingCommand(null, PathingCommandType.REQUEST_PAUSE)
            }

            override fun isTemporary() = true

            override fun onLostControl() = Unit

            /** Above every Baritone process, so a pause always wins */
            override fun priority() = 1000.0

            override fun displayName0() = "MeteorBounce pause"
        }
    }
}
