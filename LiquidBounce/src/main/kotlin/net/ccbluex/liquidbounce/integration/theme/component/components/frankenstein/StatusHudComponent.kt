/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.Throttled

object StatusHudComponent : CardHudComponent(
    HudDefaults.STATUS,
    description = "Shows how many modules are on in each engine: Meteor, Wurst and LiquidBounce.",
) {

    private data class Counts(val meteor: Int, val wurst: Int, val native: Int)

    private val counts = Throttled {
        var meteor = 0
        var wurst = 0
        var native = 0
        for (module in ModuleManager) {
            if (!module.enabled) continue
            when (module) {
                is MeteorModuleAdapter -> meteor++
                is WurstHackAdapter -> wurst++
                else -> native++
            }
        }
        Counts(meteor, wurst, native)
    }

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val (meteor, wurst, native) = counts.get()
        title("Modules by engine")
        row("Meteor", "$meteor on", HudCard.GOOD)
        row("Wurst", "$wurst on", HudCard.INFO)
        row("LiquidBounce", "$native on", HudCard.WARN)
        return true
    }
}
