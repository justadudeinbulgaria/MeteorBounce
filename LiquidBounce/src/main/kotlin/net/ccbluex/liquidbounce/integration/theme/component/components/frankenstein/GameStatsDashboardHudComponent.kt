/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.Throttled

object GameStatsDashboardHudComponent : CardHudComponent(
    HudDefaults.WORLD,
    description = "Shows how many entities are rendered and how many chunks are loaded.",
) {

    /** Counting rendered entities walks all of them, so it runs a few times a second */
    private val entities = Throttled { mc.level?.entitiesForRendering()?.count() ?: 0 }

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val level = mc.level ?: return false
        title("World")
        row("Entities", entities.get().toString(), HudCard.INFO)
        row("Chunks", level.chunkSource.loadedChunksCount.toString(), HudCard.VALUE)
        return true
    }
}
