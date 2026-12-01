/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.RefreshArrayListEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.frankenstein.modules.SmartModulesManager
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.Throttled

object UnifiedModulesHudComponent : CardHudComponent(
    HudDefaults.ACTIVE_MODULES,
    description = "Lists the modules that are on with their engine: [M] Meteor, [W] Wurst, [CEV], [TH] ThunderHack, [LB] LiquidBounce; [S] marks smart-managed ones.",
) {

    private const val MIN_WIDTH = 110f
    private const val MAX_WIDTH = 220f

    private val maxDisplay by int("MaxDisplay", 12, 4..30)

    private class Line(val tag: String, val tagColor: Int, val name: String, val smart: Boolean)

    /** Modules that are on and not hidden, by name; refreshed on toggles and a few times a second */
    private val lines = Throttled(intervalMs = 300L) {
        ModuleManager.filter { it.enabled && !it.hidden }
            .sortedBy { it.name.lowercase() }
            .map { module ->
                val (tag, color) = tagOf(module)
                Line(tag, color, module.name, SmartModulesManager.isSmartActive(module))
            }
    }

    private var contentWidth = 140f

    override val cardWidth: Float
        get() = contentWidth

    init {
        registerComponentListen(this)
    }

    @Suppress("unused")
    private val toggleHandler = handler<ModuleToggleEvent> { lines.invalidate() }

    @Suppress("unused")
    private val refreshHandler = handler<RefreshArrayListEvent> { lines.invalidate() }

    private fun tagOf(module: ClientModule): Pair<String, Int> = when {
        module is MeteorModuleAdapter -> "[M]" to HudCard.WARN
        module is WurstHackAdapter && module.isCev -> "[CEV]" to HudCard.INFO
        module is WurstHackAdapter -> "[W]" to HudCard.BAD
        module.isThunder -> "[TH]" to 0xFFFDE047.toInt()
        else -> "[LB]" to 0xFFC084FC.toInt()
    }

    override fun HudCard.content(): Boolean {
        val all = lines.get()
        if (all.isEmpty()) return false

        val shown = all.take(maxDisplay)
        title("Active modules", all.size.toString())
        var widest = widthOf("Active modules") + 30
        for (line in shown) {
            val name = if (line.smart) "${line.name} [S]" else line.name
            tagged(line.tag, line.tagColor, name, if (line.smart) HudCard.INFO else HudCard.VALUE)
            widest = maxOf(widest, widthOf(line.tag) + 4 + widthOf(name))
        }
        if (all.size > shown.size) {
            text("+${all.size - shown.size} more", HudCard.MUTED)
        }
        contentWidth = (widest + 2 * HudCard.PADDING).coerceIn(MIN_WIDTH, MAX_WIDTH)
        return true
    }
}
