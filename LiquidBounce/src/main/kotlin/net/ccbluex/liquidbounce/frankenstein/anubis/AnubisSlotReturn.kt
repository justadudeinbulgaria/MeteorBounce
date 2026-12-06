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
package net.ccbluex.liquidbounce.frankenstein.anubis

import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.player.Inventory

/**
 * Stateful hotbar swap-and-return helper ported from Anubis `SlotReturn`.
 *
 * Remembers the original hotbar slot when temporarily swapping to a utility/weapon slot,
 * holds for [holdTicks], and restores the original slot only if the player has not
 * manually switched away to a third slot.
 */
class AnubisSlotReturn(private val holdTicks: Int = 1) {

    private var savedSlot: Int = NONE
    private var swappedSlot: Int = NONE
    private var ticksHeld: Int = 0

    val isHolding: Boolean
        get() = swappedSlot != NONE

    /**
     * Begins or continues holding [targetSlot] from [currentSlot].
     *
     * Returns `true` if the target slot is valid and now active (or already held), `false` otherwise.
     */
    fun take(currentSlot: Int, targetSlot: Int): Boolean {
        if (!Inventory.isHotbarSlot(targetSlot)) {
            return false
        }
        if (currentSlot == targetSlot && !isHolding) {
            return true
        }
        if (!isHolding) {
            if (!Inventory.isHotbarSlot(currentSlot)) {
                return false
            }
            savedSlot = currentSlot
        }
        swappedSlot = targetSlot
        ticksHeld = 0
        return true
    }

    /**
     * Advances hold timer by one tick.
     *
     * Returns the slot index to restore if [holdTicks] elapsed and [swapBack] is true,
     * or `null` if still holding or aborted because the user manually switched to another slot.
     */
    fun tick(currentSlot: Int, swapBack: Boolean): Int? {
        if (!isHolding) {
            return null
        }
        if (currentSlot != swappedSlot) {
            // Player manually switched to a third slot — abort swap-back so we don't fight user input.
            reset()
            return null
        }

        ticksHeld++
        if (ticksHeld < holdTicks.coerceAtLeast(1)) {
            return null
        }

        val restore = if (swapBack && Inventory.isHotbarSlot(savedSlot) && savedSlot != swappedSlot) {
            savedSlot
        } else {
            null
        }
        reset()
        return restore
    }

    /**
     * Immediately finishes any active swap (e.g. on module disable or world change).
     *
     * Returns the slot index to restore if [swapBack] is true and [currentSlot] still matches
     * the swapped slot, or `null` otherwise.
     */
    fun drop(currentSlot: Int, swapBack: Boolean): Int? {
        if (!isHolding) {
            return null
        }
        val restore = if (
            swapBack &&
            currentSlot == swappedSlot &&
            Inventory.isHotbarSlot(savedSlot) &&
            savedSlot != swappedSlot
        ) {
            savedSlot
        } else {
            null
        }
        reset()
        return restore
    }

    fun reset() {
        savedSlot = NONE
        swappedSlot = NONE
        ticksHeld = 0
    }

    private companion object {
        private const val NONE = -1
    }
}

/**
 * Convenience [LocalPlayer] adapter that applies the selected slot immediately when [AnubisSlotReturn.take] succeeds.
 */
fun AnubisSlotReturn.take(player: LocalPlayer, targetSlot: Int): Boolean {
    val inventory = player.inventory
    if (!take(inventory.selectedSlot, targetSlot)) {
        return false
    }
    if (inventory.selectedSlot != targetSlot) {
        inventory.selectedSlot = targetSlot
    }
    return true
}

/**
 * Convenience [LocalPlayer] adapter that runs [AnubisSlotReturn.tick] and restores [Inventory.selectedSlot].
 */
fun AnubisSlotReturn.tick(player: LocalPlayer?, swapBack: Boolean) {
    if (player == null) {
        reset()
        return
    }
    tick(player.inventory.selectedSlot, swapBack)?.let { restore ->
        player.inventory.selectedSlot = restore
    }
}

/**
 * Convenience [LocalPlayer] adapter that runs [AnubisSlotReturn.drop] and restores [Inventory.selectedSlot].
 */
fun AnubisSlotReturn.drop(player: LocalPlayer?, swapBack: Boolean) {
    if (player == null) {
        reset()
        return
    }
    drop(player.inventory.selectedSlot, swapBack)?.let { restore ->
        player.inventory.selectedSlot = restore
    }
}
