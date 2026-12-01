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
package net.ccbluex.liquidbounce.integration.theme.component.hud

/**
 * Samples server TPS and ping every [everyTicks] game ticks. A value that is not known (no TPS
 * measured yet, no player-list entry) is reported as null and leaves no sample in the history.
 */
class TelemetrySampler(
    private val tpsSource: () -> Double?,
    private val pingSource: () -> Int?,
    private val everyTicks: Int = 10,
    historySize: Int = 64,
) {

    val tpsHistory = RingBuffer(historySize)
    val pingHistory = RingBuffer(historySize)

    var tps: Double? = null
        private set
    var pingMs: Int? = null
        private set

    private var ticks = 0

    fun onTick() {
        if (++ticks < everyTicks) return
        ticks = 0

        tps = tpsSource()?.takeIf { it.isFinite() }
        tps?.let { tpsHistory.add(it.toFloat()) }
        pingMs = pingSource()
        pingMs?.let { pingHistory.add(it.toFloat()) }
    }

    fun reset() {
        ticks = 0
        tps = null
        pingMs = null
    }
}
