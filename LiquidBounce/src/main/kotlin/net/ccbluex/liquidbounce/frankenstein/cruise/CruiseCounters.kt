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
package net.ccbluex.liquidbounce.frankenstein.cruise

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.SmartRecovery
import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import java.util.concurrent.atomic.AtomicInteger

/**
 * Running totals of what the automations did, counted where it happens. They only ever grow; a trip
 * takes the growth between two of its samples, so nothing here is reset when a trip begins.
 */
internal object CruiseCounters {
    /** Fireworks the elytra pilot used. */
    val rockets = AtomicInteger()

    /** Plans made after a task's first one. */
    val replans = AtomicInteger()

    /** Blocks an automation finished breaking while cruise had the view. */
    val blocksBroken = AtomicInteger()

    /** Blocks an automation placed while cruise had the view. */
    val blocksPlaced = AtomicInteger()

    /** The cumulative value of every source, for one trip sample. */
    fun read() = TripCounters(
        rockets = rockets.get(),
        replans = replans.get(),
        blocksBroken = blocksBroken.get(),
        blocksPlaced = blocksPlaced.get(),
        lagbacks = SmartRecovery.lagbackCount,
        groundContacts = ElytraPilot.groundContacts,
    )
}
