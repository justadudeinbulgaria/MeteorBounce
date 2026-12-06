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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis.modules

import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.Items

/**
 * Port of Anubis `HoverTotemModule` — swaps a hovered Totem of Undying in any open container
 * into the offhand or configured hotbar slot, yielding cleanly when [ModuleAutoInvTotem] is busy.
 */
object ModuleHoverTotem : ClientModule(
    name = "HoverTotem",
    category = ModuleCategories.COMBAT,
), AnubisModule {

    private val hotbarRefill by boolean("HotbarRefill", false)
    private val hotbarSlot by int("HotbarSlot", 1, 1..9).visibleWhen { hotbarRefill }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val currentPlayer = mc.player ?: return@handler
        val gameMode = mc.gameMode ?: return@handler
        if (currentPlayer.isDeadOrDying || currentPlayer.isSpectator || currentPlayer.hasInfiniteMaterials()) {
            return@handler
        }
        val screen = mc.gui.screen() as? AbstractContainerScreen<*> ?: return@handler
        if (ModuleAutoInvTotem.isBusy || !ModuleAutoInvTotem.isClickSafe(currentPlayer)) return@handler

        val menu = screen.menu
        if (!menu.carried.isEmpty) return@handler

        val hovered = screen.hoveredSlot ?: return@handler
        if (!hovered.item.`is`(Items.TOTEM_OF_UNDYING)) return@handler

        val targetHotbarIndex = hotbarSlot - 1
        val swapButton = chooseSwapButton(
            offhandHasTotem = currentPlayer.offhandItem.`is`(Items.TOTEM_OF_UNDYING),
            hotbarRefill = hotbarRefill,
            hotbarSlotHasTotem = currentPlayer.inventory.getItem(targetHotbarIndex).`is`(Items.TOTEM_OF_UNDYING),
            hotbarSlotIndex = targetHotbarIndex,
        )
        if (swapButton < 0) return@handler

        val isPlayerInventory = hovered.container === currentPlayer.inventory
        if (isSelfSwapSlot(isPlayerInventory, hovered.containerSlot, swapButton)) return@handler

        gameMode.handleContainerInput(menu.containerId, hovered.index, swapButton, ContainerInput.SWAP, currentPlayer)
    }

    /**
     * Picks the container `SWAP` button target:
     * - `40` (`Inventory.SLOT_OFFHAND`) when the offhand lacks a totem
     * - `hotbarSlotIndex` (`0..8`) when offhand has a totem, `hotbarRefill` is enabled, and that hotbar slot lacks one
     * - `-1` otherwise
     */
    fun chooseSwapButton(
        offhandHasTotem: Boolean,
        hotbarRefill: Boolean,
        hotbarSlotHasTotem: Boolean,
        hotbarSlotIndex: Int,
    ): Int {
        if (!offhandHasTotem) {
            return Inventory.SLOT_OFFHAND
        }
        if (!hotbarRefill || hotbarSlotHasTotem || !Inventory.isHotbarSlot(hotbarSlotIndex)) {
            return -1
        }
        return hotbarSlotIndex
    }

    /**
     * Prevents swapping the player's own offhand slot or target hotbar slot onto itself.
     */
    fun isSelfSwapSlot(
        isPlayerInventoryContainer: Boolean,
        containerSlot: Int,
        swapButton: Int,
    ): Boolean {
        if (!isPlayerInventoryContainer) {
            return false
        }
        return containerSlot == Inventory.SLOT_OFFHAND || containerSlot == swapButton
    }
}
