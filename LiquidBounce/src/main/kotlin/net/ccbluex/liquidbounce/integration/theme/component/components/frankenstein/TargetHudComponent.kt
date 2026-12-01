/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.KillAuraTargetTracker
import net.ccbluex.liquidbounce.frankenstein.modules.SmartRole
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat
import net.ccbluex.liquidbounce.integration.theme.component.hud.StickyTarget
import net.minecraft.world.entity.LivingEntity
import kotlin.math.max

object TargetHudComponent : CardHudComponent(
    HudDefaults.TARGET,
    description = "Shows the health and distance of the entity you fight or look at.",
) {

    /** How long the card keeps showing a target after you look away */
    private const val LINGER_MS = 1500L

    override val smartRole = SmartRole.TARGET

    private val target = StickyTarget<LivingEntity>(LINGER_MS) { it.isAlive && !it.isRemoved && it.level() === mc.level }

    init {
        registerComponentListen(this)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        target.clear()
    }

    override fun HudCard.content(): Boolean {
        val self = mc.player ?: return false
        val active = (KillAuraTargetTracker.target ?: mc.crosshairPickEntity as? LivingEntity)
            ?.takeIf { it !== self }
        val entity = target.update(active, System.currentTimeMillis()) ?: return false

        val health = entity.health.toDouble()
        val maxHealth = max(1.0f, entity.maxHealth).toDouble()
        val fraction = (health / maxHealth).toFloat().coerceIn(0f, 1f)
        val color = HudCard.levelColor(fraction.toDouble(), good = 0.5, warn = 0.25)

        title(entity.name.string, "${HudFormat.oneDecimal(self.distanceTo(entity).toDouble())} m")
        row("Health", "${HudFormat.oneDecimal(health)} / ${HudFormat.oneDecimal(maxHealth)}", color)
        bar(fraction, color, height = 4f)
        return true
    }
}
