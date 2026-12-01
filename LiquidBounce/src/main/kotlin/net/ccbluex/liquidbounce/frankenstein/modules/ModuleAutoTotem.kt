/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */

/**
 * Module AutoTotem
 *
 * Native rewrite of Wurst's AutoTotem hack: keeps a totem of undying in the offhand.
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.ScheduleInventoryActionEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.ccbluex.liquidbounce.utils.inventory.InventoryAction.Click
import net.ccbluex.liquidbounce.utils.inventory.PlayerInventoryConstraints
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.world.item.Items

object ModuleAutoTotem : ClientModule("AutoTotem", ModuleCategories.COMBAT) {

    private val constraints = tree(PlayerInventoryConstraints())
    private val delay by int("Delay", 0, 0..20, "ticks")
    private val health by float("Health", 0f, 0f..10f, "hearts")

    private var timer = 0
    private var wasTotemInOffhand = false

    override fun onEnabled() {
        timer = 0
        wasTotemInOffhand = false
    }

    @Suppress("unused")
    private val inventoryHandler = handler<ScheduleInventoryActionEvent> { event ->
        val player = mc.player ?: return@handler
        val offhand = HotbarItemSlot.OFFHAND

        if (offhand.itemStack.item == Items.TOTEM_OF_UNDYING) {
            wasTotemInOffhand = true
            return@handler
        }

        // the totem was just consumed; wait before equipping the next one
        if (wasTotemInOffhand) {
            timer = delay
            wasTotemInOffhand = false
            if (delay > 0) return@handler
        }

        val totemSlot = (Slots.Hotbar + Slots.Inventory).firstOrNull { slot ->
            slot.itemStack.item == Items.TOTEM_OF_UNDYING
        } ?: return@handler

        val effectiveHealth = player.health + player.absorptionAmount
        if (health > 0f && effectiveHealth > health * 2f) {
            return@handler
        }

        // don't move items while a container is open
        val screen = mc.gui.screen()
        if (screen is AbstractContainerScreen<*> && screen !is InventoryScreen) {
            return@handler
        }

        if (timer > 0) {
            timer--
            return@handler
        }

        event.schedule(constraints, Click.performSwap(from = totemSlot, to = offhand))
    }
}
