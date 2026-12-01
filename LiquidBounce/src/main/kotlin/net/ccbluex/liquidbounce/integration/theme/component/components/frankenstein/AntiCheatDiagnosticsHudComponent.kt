/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.features.module.modules.misc.ModuleFlagCheck
import net.ccbluex.liquidbounce.frankenstein.modules.SmartRole
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat

object AntiCheatDiagnosticsHudComponent : CardHudComponent(
    HudDefaults.ANTI_CHEAT,
    description = "Shows the anti-cheat profile FlagCheck uses, how often the server flags you and whether the watchdog is on.",
) {

    override val smartRole = SmartRole.DEBUG

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val flags = ModuleFlagCheck.totalFlags
        val flagColor = when {
            flags == 0 -> HudCard.GOOD
            flags < 5 -> HudCard.WARN
            else -> HudCard.BAD
        }
        title("Anti-Cheat")
        row("Profile", ModuleFlagCheck.currentPreset.tag, HudCard.INFO)
        row("Flags", "$flags (${HudFormat.oneDecimal(ModuleFlagCheck.flagRatePerMinute.toDouble())}/min)", flagColor)
        if (ModuleFlagCheck.autoDisableMovement) {
            row("Watchdog", "On", HudCard.GOOD)
        } else {
            row("Watchdog", "Off", HudCard.BAD)
        }
        return true
    }
}
