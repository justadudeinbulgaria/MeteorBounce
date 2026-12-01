/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.frankenstein.elytra.ElytraPilot
import net.ccbluex.liquidbounce.frankenstein.elytra.PilotItems
import net.ccbluex.liquidbounce.frankenstein.elytra.PilotMachine
import net.ccbluex.liquidbounce.frankenstein.modules.SmartRole
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.Items
import kotlin.math.sqrt

object ElytraTelemetryHudComponent : CardHudComponent(
    HudDefaults.ELYTRA,
    description = "Shows airspeed, pitch and height while you wear an elytra.",
) {

    /** Speed at which the speed bar is full */
    private const val FULL_BAR_MS = 40.0

    private val showOnlyWhenEquipped by boolean("OnlyWhenEquipped", true)

    override val smartRole = SmartRole.ELYTRA

    override val isRelevant: Boolean
        get() = !showOnlyWhenEquipped || hasElytra()

    init {
        registerComponentListen(this)
    }

    private fun hasElytra() = mc.player?.getItemBySlot(EquipmentSlot.CHEST)?.`is`(Items.ELYTRA) == true

    override fun HudCard.content(): Boolean {
        val player = mc.player ?: return false
        val pilot = ElytraPilot.status()
        val (status, statusColor) = when {
            pilot != null -> "Pilot · ${pilot.phase.label}" to HudCard.GOOD
            player.isFallFlying -> "Gliding" to HudCard.GOOD
            hasElytra() -> "Ready" to HudCard.WARN
            else -> "No elytra" to HudCard.MUTED
        }

        val motion = player.deltaMovement
        val speed = sqrt(motion.x * motion.x + motion.y * motion.y + motion.z * motion.z) * 20.0
        val speedColor = when {
            speed > 30 -> HudCard.BAD
            speed > 15 -> HudCard.GOOD
            else -> HudCard.VALUE
        }

        title("Flight", status, statusColor)
        row("Speed", "${HudFormat.oneDecimal(speed)} m/s", speedColor)
        row("Pitch · Y", "${HudFormat.oneDecimal(player.xRot.toDouble())}° · ${player.blockY}")
        if (hasElytra()) {
            val durability = PilotItems.wornPercent(player)
            row("Rockets · Elytra", "${PilotItems.fireworks(player)} · $durability %",
                if (durability < PilotMachine.WORN_PERCENT) HudCard.BAD else HudCard.VALUE)
        }
        bar((speed / FULL_BAR_MS).toFloat(), speedColor, height = 4f)
        return true
    }
}
