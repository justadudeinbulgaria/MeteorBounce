/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudTelemetry
import net.ccbluex.liquidbounce.integration.theme.component.hud.RingBuffer

object NetworkGraphHudComponent : CardHudComponent(
    HudDefaults.FPS_GRAPH,
    description = "Shows FPS and ping with a graph of FPS over the last three seconds.",
) {

    private const val SAMPLE_INTERVAL_MS = 100L

    private val fpsHistory = RingBuffer(30)
    private var lastSampleMs = 0L

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastSampleMs >= SAMPLE_INTERVAL_MS) {
            lastSampleMs = now
            fpsHistory.add(mc.fps.toFloat())
        }

        val ping = HudTelemetry.pingMs
        title("FPS graph")
        row("FPS · Ping", "${mc.fps} · ${ping?.let { "$it ms" } ?: HudFormat.UNKNOWN}", HudCard.VALUE)
        val high = maxOf(60f, fpsHistory.max() ?: 60f)
        sparkline(fpsHistory.size, fpsHistory::get, 0f, high, { HudCard.levelColor(it.toDouble(), good = 55.0, warn = 30.0) })
        return true
    }
}
