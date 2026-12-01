/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.frankenstein.modules.SmartRole
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.minecraft.world.entity.EquipmentSlot

object DurabilityStatusHudComponent : CardHudComponent(
    HudDefaults.DURABILITY,
    description = "Shows how many uses your held item and armour have left.",
) {

    private val slots = arrayOf(
        EquipmentSlot.MAINHAND, EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET,
    )

    override val smartRole = SmartRole.DURABILITY

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val player = mc.player ?: return false
        var any = false
        for (slot in slots) {
            val item = player.getItemBySlot(slot)
            if (!item.isDamageableItem) continue
            if (!any) {
                title("Durability")
                any = true
            }
            val remaining = item.maxDamage - item.damageValue
            val fraction = remaining.toDouble() / item.maxDamage
            row(item.hoverName.string, remaining.toString(), HudCard.levelColor(fraction, good = 0.5, warn = 0.2))
        }
        return any
    }
}
