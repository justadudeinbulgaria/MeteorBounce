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
package net.ccbluex.liquidbounce.frankenstein.elytra

import net.ccbluex.liquidbounce.additions.shooter
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseCounters
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.useHotbarSlotOrOffhand
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.projectile.FireworkRocketEntity
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.Fireworks

/** Fireworks and elytras for the pilot (game thread only) */
internal object PilotItems {

    /** The chest slot in the player's own inventory menu */
    private const val CHEST_MENU_SLOT = 6
    /** An attached rocket follows the player within this many blocks */
    private const val ROCKET_SEARCH = 3.0
    private const val HOTBAR = 9

    /** Plain flight firework rocket with no explosive stars (safe for elytra boost without self-damage). */
    fun isSafeBoostFirework(stack: ItemStack): Boolean =
        isSafeBoostFireworkData(stack.`is`(Items.FIREWORK_ROCKET), stack.get(DataComponents.FIREWORKS))

    /** Fireworks the pilot can use: in the hotbar or the off hand (what its decisions count) */
    fun fireworks(player: LocalPlayer): Int =
        (0 until HOTBAR).sumOf { slot -> player.inventory.getItem(slot).takeIf(::isSafeBoostFirework)?.count ?: 0 } +
            (player.offhandItem.takeIf(::isSafeBoostFirework)?.count ?: 0)

    /** Every firework the player carries, wherever it is */
    fun allFireworks(player: LocalPlayer): Int =
        (0 until player.inventory.containerSize).sumOf { slot ->
            player.inventory.getItem(slot).takeIf(::isSafeBoostFirework)?.count ?: 0
        }

    /** Uses a firework from the hotbar or off hand for [requester]; false when there is none there */
    fun useFirework(requester: EventListener): Boolean {
        val slot = Slots.OffhandWithHotbar.findSlot(::isSafeBoostFirework) ?: return false
        with(requester) { useHotbarSlotOrOffhand(slot, 1) }
        CruiseCounters.rockets.incrementAndGet()
        return true
    }

    fun elytraWorn(player: LocalPlayer) = player.getItemBySlot(EquipmentSlot.CHEST).`is`(Items.ELYTRA)

    /** A firework rocket is attached to the player and pushing it (whoever used it, however long it burns) */
    fun rocketAttached(player: LocalPlayer): Boolean =
        player.level().getEntitiesOfClass(FireworkRocketEntity::class.java, player.boundingBox.inflate(ROCKET_SEARCH)) {
            it.shooter == player
        }.isNotEmpty()

    /** The worn elytra can still glide (vanilla will not glide on one whose next use breaks it) */
    fun elytraGlides(player: LocalPlayer): Boolean =
        player.getItemBySlot(EquipmentSlot.CHEST).let { it.`is`(Items.ELYTRA) && !it.nextDamageWillBreak() }

    fun durabilityPercent(stack: ItemStack): Int =
        if (!stack.isDamageableItem) 100 else (stack.maxDamage - stack.damageValue) * 100 / stack.maxDamage

    fun wornPercent(player: LocalPlayer): Int =
        player.getItemBySlot(EquipmentSlot.CHEST).takeIf { it.`is`(Items.ELYTRA) }?.let(::durabilityPercent) ?: 0

    /** The inventory slot (menu numbering) of the most durable other elytra with at least [minPercent] left */
    fun spareElytra(player: LocalPlayer, minPercent: Int): Int? {
        val inventory = player.inventory
        return (0 until Inventory.MAIN_SIZE).filter { slot ->
            inventory.getItem(slot).let { it.`is`(Items.ELYTRA) && durabilityPercent(it) >= minPercent }
        }.maxByOrNull { durabilityPercent(inventory.getItem(it)) }?.let(::menuSlot)
    }

    /** Swaps the worn elytra with the spare in [menuSlot] (three clicks, as a player would) */
    fun swapElytra(player: LocalPlayer, menuSlot: Int) {
        val gameMode = mc.gameMode ?: return
        val id = player.inventoryMenu.containerId
        gameMode.handleContainerInput(id, menuSlot, 0, ContainerInput.PICKUP, player)
        gameMode.handleContainerInput(id, CHEST_MENU_SLOT, 0, ContainerInput.PICKUP, player)
        gameMode.handleContainerInput(id, menuSlot, 0, ContainerInput.PICKUP, player)
    }

    private object Inventory {
        const val MAIN_SIZE = 36
    }
}

/** Inventory index → inventory menu slot: the hotbar (0–8) sits at 36–44, the rest (9–35) at 9–35 */
private fun menuSlot(index: Int) = if (index < 9) index + 36 else index

internal fun isSafeBoostFireworkData(isFireworkRocket: Boolean, fireworks: Fireworks?): Boolean =
    isFireworkRocket && fireworks?.explosions().isNullOrEmpty()
