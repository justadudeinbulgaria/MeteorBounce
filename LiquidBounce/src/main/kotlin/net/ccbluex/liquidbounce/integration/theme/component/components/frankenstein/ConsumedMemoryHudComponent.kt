/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSmartVisuals
import net.ccbluex.liquidbounce.frankenstein.modules.SmartRole
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudTelemetry

object ConsumedMemoryHudComponent : CardHudComponent(
    HudDefaults.MEMORY,
    description = "Shows memory use with a history graph, the allocation rate and garbage collections.",
) {

    val showGraph by boolean("ShowGraph", true)
    val showStats by boolean("ShowStats", true)
    val showGcEvents by boolean("ShowGcEvents", true)

    override val smartRole = SmartRole.MEMORY

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val stats = HudTelemetry.memory() ?: return false
        val color = HudCard.loadColor(stats.percent, warnAbove = 65.0, badAbove = 85.0)
        if (ModuleSmartVisuals.isMemoryAlertActive()) {
            outline = ModuleSmartVisuals.getMemoryAlertOutlineColor()
        }

        title("Memory", "${HudFormat.whole(stats.percent)}%", color)
        row("Used", "${HudFormat.whole(stats.usedMb)} / ${HudFormat.whole(stats.maxMb)} MB", color)
        bar((stats.percent / 100.0).toFloat(), color)
        if (showGraph && stats.samples.isNotEmpty()) {
            val low = (stats.minMb * 0.9).toFloat()
            val high = (stats.maxObservedMb * 1.05).coerceAtLeast(stats.minMb + 10.0).toFloat()
            sparkline(stats.samples.size, { stats.samples[it] }, low, high, { color })
        }
        if (showStats) {
            val rate = stats.allocRateMbPerSec
            row("Allocation", if (rate > 0.05) "+${HudFormat.oneDecimal(rate)} MB/s" else "idle", HudCard.VALUE)
        }
        if (showGcEvents) {
            row("Collections", stats.gcCount.toString(), HudCard.VALUE)
        }
        return true
    }
}
