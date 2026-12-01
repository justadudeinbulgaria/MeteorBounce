/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.frankenstein.modules.SmartRole
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudTelemetry

object FrametimeHudComponent : CardHudComponent(
    HudDefaults.FRAME_TIME,
    description = "Shows FPS, the 1% low, frame time and jitter, with a graph of recent frame times.",
) {

    /** 30 FPS: frames above it show red in the graph */
    private const val SLOW_FRAME_MS = 33.33f
    private const val SMOOTH_FRAME_MS = 16.66f

    val showSparkline by boolean("ShowSparkline", true)
    val showStutters by boolean("ShowStutters", true)

    override val smartRole = SmartRole.DEBUG

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val stats = HudTelemetry.performance()
        title("Frame time")
        row(
            "FPS",
            "${HudFormat.whole(stats.currentFps)} (1% ${HudFormat.whole(stats.onePercentLowFps)})",
            HudCard.levelColor(stats.currentFps, good = 60.0, warn = 30.0),
        )
        row(
            "Frame",
            "${HudFormat.oneDecimal(HudTelemetry.lastFrameMs)} ms ±${HudFormat.oneDecimal(stats.jitterMs)}",
            HudCard.VALUE,
        )
        val samples = stats.frametimeSamples
        if (showSparkline && samples.isNotEmpty()) {
            val high = maxOf(SLOW_FRAME_MS, samples.max())
            sparkline(samples.size, { samples[it] }, 0f, high, ::frameColor)
        }
        if (showStutters && stats.stutterCount > 0) {
            row("Stutters", stats.stutterCount.toString(), HudCard.BAD)
        }
        return true
    }

    private fun frameColor(ms: Float) = when {
        ms > SLOW_FRAME_MS -> HudCard.BAD
        ms > SMOOTH_FRAME_MS -> HudCard.WARN
        else -> HudCard.GOOD
    }
}
