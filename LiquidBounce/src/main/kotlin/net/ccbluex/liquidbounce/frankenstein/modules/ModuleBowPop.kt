/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * Ported from ThunderHack-Recode (https://github.com/Pan4ur/ThunderHack-Recode)
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderModule
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.world.item.Items

/**
 * Arrow velocity exploit ported from ThunderHack-Recode's BowPop.
 *
 * Injects movement micro-spoof packets upon releasing projectile weapons to exponentially multiply
 * velocity, dealing lethal one-shot damage in HvH combat.
 */
object ModuleBowPop : ClientModule("BowPop", ModuleCategories.COMBAT), ThunderModule {

    enum class ExploitMode(override val tag: String) : Tagged {
        FAST("Fast"),
        STRONG("Strong"),
        PHOBOS("Phobos")
    }

    private val exploit by enumChoice("Exploit", ExploitMode.STRONG)
    private val factor by float("Factor", 1.0f, 1.0f..20.0f)
    private val delay by float("Delay", 2.0f, 0.0f..10.0f, "s")
    private val minimize by boolean("Minimize", false)
    private val bow by boolean("Bows", true)
    private val pearls by boolean("Pearls", true)
    private val potions by boolean("Potions", true)

    private var lastUseTime: Long = 0L

    override fun onEnabled() {
        lastUseTime = 0L
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        val player = mc.player ?: return@handler
        val connection = mc.connection ?: return@handler
        val now = System.currentTimeMillis()

        if (now - lastUseTime < (delay * 1000).toLong()) return@handler

        val packet = event.packet
        val isBowRelease = packet is ServerboundPlayerActionPacket &&
                packet.action == ServerboundPlayerActionPacket.Action.RELEASE_USE_ITEM &&
                player.useItem.item == Items.BOW && bow

        val isInteract = packet is ServerboundUseItemPacket && (
                (player.mainHandItem.item == Items.ENDER_PEARL && pearls) ||
                (player.mainHandItem.item == Items.SPLASH_POTION && potions)
        )

        if (isBowRelease || isInteract) {
            lastUseTime = now
            val runs = (factor * 10).toInt().coerceIn(1, 100)

            for (i in 0 until runs) {
                val yOffset = if (minimize) 1e-10 else 0.0
                if (exploit == ExploitMode.FAST) {
                    connection.send(ServerboundMovePlayerPacket.PosRot(player.x, player.y - yOffset, player.z, player.yRot, player.xRot, true, false))
                    connection.send(ServerboundMovePlayerPacket.PosRot(player.x, player.y + 1e-10, player.z, player.yRot, player.xRot, false, false))
                } else {
                    connection.send(ServerboundMovePlayerPacket.PosRot(player.x, player.y + 1e-10, player.z, player.yRot, player.xRot, false, false))
                    connection.send(ServerboundMovePlayerPacket.PosRot(player.x, player.y - yOffset, player.z, player.yRot, player.xRot, true, false))
                }
            }
        }
    }
}
