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

object ServerTpsHudComponent : CardHudComponent(
    HudDefaults.SERVER,
    description = "Shows server TPS and your ping, with a graph of the last 30 seconds of TPS.",
) {

    val showSparkline by boolean("ShowSparkline", true)

    override val smartRole = SmartRole.TPS

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val tps = HudTelemetry.tps
        val ping = HudTelemetry.pingMs
        if (ModuleSmartVisuals.isTpsAlertActive()) {
            outline = ModuleSmartVisuals.getTpsAlertOutlineColor()
        }

        title("Server")
        row(
            "TPS",
            tps?.let(HudFormat::oneDecimal) ?: HudFormat.UNKNOWN,
            tps?.let { HudCard.levelColor(it, good = 19.0, warn = 15.0) } ?: HudCard.MUTED,
        )
        val pingText = ping?.let { ms ->
            HudTelemetry.pingJitterMs()?.let { "$ms ms ±${HudFormat.whole(it)}" } ?: "$ms ms"
        } ?: HudFormat.UNKNOWN
        row("Ping", pingText, ping?.let { HudCard.loadColor(it.toDouble(), warnAbove = 60.0, badAbove = 120.0) } ?: HudCard.MUTED)

        val history = HudTelemetry.tpsHistory
        if (showSparkline && history.size > 0) {
            sparkline(history.size, history::get, 0f, 20f, { HudCard.levelColor(it.toDouble(), good = 18.5, warn = 15.0) })
        }
        return true
    }
}
