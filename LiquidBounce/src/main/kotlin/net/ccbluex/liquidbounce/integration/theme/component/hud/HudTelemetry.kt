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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeImGuiEngine
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention

/**
 * The one source of performance numbers for HUD cards. Always on, so a card shows the same values
 * whichever other cards are enabled: frame times every frame, TPS and ping twice a second.
 */
internal object HudTelemetry : EventListener {

    private val sampler = TelemetrySampler(
        tpsSource = { ServerObserver.tps.takeUnless { it.isNaN() } },
        pingSource = { mc.player?.let { player -> mc.connection?.getPlayerInfo(player.uuid)?.latency } },
    )

    /** Server TPS, null until measured */
    val tps: Double? get() = sampler.tps

    /** Latency from the player list, null without an entry */
    val pingMs: Int? get() = sampler.pingMs

    /** Mean change between consecutive ping samples, null with fewer than two */
    fun pingJitterMs(): Double? {
        val history = sampler.pingHistory
        if (history.size < 2) return null
        var total = 0.0
        for (i in 1 until history.size) {
            total += kotlin.math.abs(history[i] - history[i - 1])
        }
        return total / (history.size - 1)
    }

    val tpsHistory: RingBuffer get() = sampler.tpsHistory
    val pingHistory: RingBuffer get() = sampler.pingHistory

    private var lastFrameNs = 0L

    /** Milliseconds the last frame took */
    var lastFrameMs = 0.0
        private set

    fun performance(): NativeImGuiEngine.PerformanceStats = NativeImGuiEngine.samplePerformance()

    fun memory(): NativeImGuiEngine.MemoryStats? = NativeImGuiEngine.sampleMemory()

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        sampler.onTick()
    }

    @Suppress("unused")
    private val frameHandler = handler<OverlayRenderEvent>(priority = EventPriorityConvention.FIRST_PRIORITY) {
        val now = System.nanoTime()
        if (lastFrameNs != 0L) {
            lastFrameMs = ((now - lastFrameNs) / 1_000_000.0).coerceIn(0.1, 200.0)
            NativeImGuiEngine.pushFrameSample(lastFrameMs)
        }
        lastFrameNs = now
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        sampler.reset()
    }
}
