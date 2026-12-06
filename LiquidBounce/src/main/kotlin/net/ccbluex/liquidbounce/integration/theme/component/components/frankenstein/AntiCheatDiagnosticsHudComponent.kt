/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatProfile
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatService
import net.ccbluex.liquidbounce.frankenstein.modules.SmartRole
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat

object AntiCheatDiagnosticsHudComponent : CardHudComponent(
    HudDefaults.ANTI_CHEAT,
    description = "Shows the detected anti-cheat profile, Active Adapt state, real setback flags, packet hygiene count, and Smart Watchdog status.",
) {

    override val smartRole = SmartRole.DEBUG

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val summary = AntiCheatService.hudSummary()
        val flags = summary.flagsTotal
        val rate = summary.flagRatePerMinute.toDouble()
        val flagColor = when {
            flags == 0 -> HudCard.GOOD
            rate >= 15.0 || flags >= 5 -> HudCard.BAD
            else -> HudCard.WARN
        }

        val profileText = when {
            summary.manualProfile != AntiCheatProfile.AUTO -> "Manual · ${summary.activeProfile.displayName}"
            summary.detectedProfile == AntiCheatProfile.VANILLA && summary.confidence >= 100 -> "Vanilla"
            summary.confidence > 0 -> "${summary.activeProfile.displayName} (${summary.confidence}%)"
            else -> summary.activeProfile.displayName
        }

        title("Anti-Cheat")
        row("Profile", profileText, HudCard.INFO)
        if (summary.adaptEnabled) {
            row("Adapt", "On · ${summary.strictness.displayName}", HudCard.GOOD)
        } else {
            row("Adapt", "Off", HudCard.MUTED)
        }
        row("Flags", "$flags (${HudFormat.oneDecimal(rate)}/min)", flagColor)

        if (summary.adaptEnabled || summary.totalSanitized > 0L) {
            val hygieneColor = if (summary.totalSanitized > 0L) HudCard.INFO else HudCard.MUTED
            row("Hygiene", "${summary.totalSanitized} sanitized", hygieneColor)
        }

        when {
            summary.firstPausedModule != null -> row("Watchdog", "Paused: ${summary.firstPausedModule}", HudCard.WARN)
            summary.watchdogEnabled -> row("Watchdog", "Smart", HudCard.GOOD)
            else -> row("Watchdog", "Off", HudCard.BAD)
        }
        return true
    }
}
