/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudTelemetry

/**
 * One compact card with the numbers most players watch. The detailed memory, frame time and
 * server cards stay available for anyone who wants more.
 */
object PerformanceHudComponent : CardHudComponent(
    HudDefaults.PERFORMANCE,
    description = "FPS with the 1% low, server TPS, ping and memory in one compact card.",
) {

    private const val MB_PER_GB = 1024.0

    private val showFps by boolean("ShowFps", true)
    private val showTps by boolean("ShowTps", true)
    private val showPing by boolean("ShowPing", true)
    private val showMemory by boolean("ShowMemory", true)
    private val showGraph by boolean("ShowFrameGraph", false)

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        title("Performance")
        val perf = HudTelemetry.performance()
        if (showFps) {
            row(
                "FPS",
                "${HudFormat.whole(perf.currentFps)} (1% ${HudFormat.whole(perf.onePercentLowFps)})",
                HudCard.levelColor(perf.currentFps, good = 60.0, warn = 30.0),
            )
        }
        if (showTps) {
            val tps = HudTelemetry.tps
            row(
                "TPS",
                tps?.let(HudFormat::oneDecimal) ?: HudFormat.UNKNOWN,
                tps?.let { HudCard.levelColor(it, good = 19.0, warn = 15.0) } ?: HudCard.MUTED,
            )
        }
        if (showPing) {
            val ping = HudTelemetry.pingMs
            row(
                "Ping",
                ping?.let { "$it ms" } ?: HudFormat.UNKNOWN,
                ping?.let { HudCard.loadColor(it.toDouble(), warnAbove = 60.0, badAbove = 120.0) } ?: HudCard.MUTED,
            )
        }
        if (showMemory) {
            HudTelemetry.memory()?.let { mem ->
                val color = HudCard.loadColor(mem.percent, warnAbove = 65.0, badAbove = 85.0)
                row(
                    "RAM",
                    "${HudFormat.oneDecimal(mem.usedMb / MB_PER_GB)} / ${HudFormat.oneDecimal(mem.maxMb / MB_PER_GB)} GB",
                    color,
                )
                bar((mem.percent / 100.0).toFloat(), color)
            }
        }
        val samples = perf.frametimeSamples
        if (showGraph && samples.isNotEmpty()) {
            sparkline(samples.size, { samples[it] }, 0f, maxOf(33.33f, samples.max()), {
                HudCard.loadColor(it.toDouble(), warnAbove = 16.66, badAbove = 33.33)
            })
        }
        return true
    }
}
