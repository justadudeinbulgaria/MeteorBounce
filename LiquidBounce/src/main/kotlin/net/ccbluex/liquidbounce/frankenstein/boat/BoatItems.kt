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

package net.ccbluex.liquidbounce.frankenstein.boat

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.useHotbarSlotOrOffhand
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.tags.ItemTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.item.ItemEntity
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.BoatItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.phys.EntityHitResult
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot

internal object BoatItems {

    private const val MAIN_INVENTORY_SIZE = 36
    private const val HOTBAR_SIZE = 9
    private const val DROP_SCAN_RADIUS = 10.0
    internal const val MAX_VERTICAL_REACH = 2.5

    fun isBoatItem(stack: ItemStack): Boolean =
        !stack.isEmpty && (stack.`is`(ItemTags.BOATS) || stack.item is BoatItem)

    fun countBoats(player: LocalPlayer): Int {
        var total = if (isBoatItem(player.offhandItem)) player.offhandItem.count else 0
        for (slot in 0 until MAIN_INVENTORY_SIZE) {
            val stack = player.inventory.getItem(slot)
            if (isBoatItem(stack)) {
                total += stack.count
            }
        }
        return total
    }

    fun hasBoat(player: LocalPlayer): Boolean = countBoats(player) > 0

    fun placeBoatAt(requester: EventListener, player: LocalPlayer, target: PathPoint): Boolean {
        var hotbarSlot = Slots.OffhandWithHotbar.findSlot { isBoatItem(it) }
        if (hotbarSlot == null) {
            if (player.containerMenu !== player.inventoryMenu) return false
            val mainSlot = (HOTBAR_SIZE until MAIN_INVENTORY_SIZE).firstOrNull {
                isBoatItem(player.inventory.getItem(it))
            } ?: return false
            val hotbarKinds = List(HOTBAR_SIZE) { classifyBoatHotbarSlot(player.inventory.getItem(it)) }
            val safeDstSlot = selectSafeBoatHotbarSlot(hotbarKinds)
            mc.gameMode?.handleContainerInput(
                player.inventoryMenu.containerId,
                mainSlot,
                safeDstSlot,
                ContainerInput.SWAP,
                player
            )
            hotbarSlot = Slots.OffhandWithHotbar.findSlot { isBoatItem(it) } ?: return false
        }
        val dx = (target.x + 0.5) - player.x
        val dy = (target.y + 0.2) - player.eyeY
        val dz = (target.z + 0.5) - player.z
        val horiz = hypot(dx, dz).coerceAtLeast(1e-4)
        val yaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        val pitch = Math.toDegrees(-atan2(dy, horiz)).toFloat().coerceIn(-89f, 89f)
        with(requester) {
            useHotbarSlotOrOffhand(hotbarSlot, ticksUntilReset = 2, yRot = yaw, xRot = pitch)
        }
        return true
    }

    fun scanNearbyBoats(player: LocalPlayer, radius: Double): List<BoatCandidate> {
        if (radius <= 0.0) return emptyList()
        val box = player.boundingBox.inflate(radius)
        return player.level().getEntitiesOfClass(AbstractBoat::class.java, box) { it.isAlive }
            .map { boat ->
                BoatCandidate(
                    id = boat.id,
                    x = boat.x,
                    y = boat.y,
                    z = boat.z,
                    occupied = boat.passengers.isNotEmpty() && !boat.hasPassenger(player)
                )
            }
    }

    fun findBoatById(
        player: LocalPlayer,
        id: Int,
        radius: Double = 64.0,
        maxVertical: Double = MAX_VERTICAL_REACH,
    ): AbstractBoat? {
        val entity = player.level().getEntity(id)
        if (entity is AbstractBoat && entity.isAlive) {
            return entity.takeIf { withinBoatDistance(player, it, radius, maxVertical) }
        }
        val box = player.boundingBox.inflate(radius, maxVertical, radius)
        return player.level().getEntitiesOfClass(AbstractBoat::class.java, box) {
            it.id == id && it.isAlive && withinBoatDistance(player, it, radius, maxVertical)
        }.firstOrNull()
    }

    private fun withinBoatDistance(
        player: LocalPlayer,
        boat: AbstractBoat,
        maxHoriz: Double,
        maxVert: Double,
    ): Boolean = hypot(boat.x - player.x, boat.z - player.z) <= maxHoriz && abs(boat.y - player.y) <= maxVert

    fun findDroppedBoatPos(player: LocalPlayer): PathPoint? {
        val box = player.boundingBox.inflate(DROP_SCAN_RADIUS)
        val nearest = player.level().getEntitiesOfClass(ItemEntity::class.java, box) {
            it.isAlive && isBoatItem(it.item)
        }.minByOrNull { hypot(it.x - player.x, it.z - player.z) } ?: return null
        return PathPoint(floor(nearest.x).toInt(), floor(nearest.y).toInt(), floor(nearest.z).toInt())
    }

    fun mountBoat(player: LocalPlayer, boat: AbstractBoat): Boolean {
        val gameMode = mc.gameMode ?: return false
        gameMode.interact(player, boat, EntityHitResult(boat), InteractionHand.MAIN_HAND)
        return true
    }

    fun attackBoat(player: LocalPlayer, boat: AbstractBoat): Boolean {
        val gameMode = mc.gameMode ?: return false
        gameMode.attack(player, boat)
        player.swing(InteractionHand.MAIN_HAND)
        return true
    }
}

internal enum class BoatHotbarSlotKind {
    BOAT,
    EMPTY,
    PROTECTED,
    UTILITY,
}

private val PROTECTED_BOAT_HOTBAR_ITEMS = setOf(
    Items.TOTEM_OF_UNDYING,
    Items.WATER_BUCKET,
    Items.ELYTRA,
    Items.FIREWORK_ROCKET,
    Items.SHIELD,
)

private fun classifyBoatHotbarSlot(stack: ItemStack): BoatHotbarSlotKind = when {
    stack.isEmpty -> BoatHotbarSlotKind.EMPTY
    BoatItems.isBoatItem(stack) -> BoatHotbarSlotKind.BOAT
    stack.item in PROTECTED_BOAT_HOTBAR_ITEMS ||
        stack.isDamageableItem ||
        stack.get(DataComponents.FOOD) != null -> BoatHotbarSlotKind.PROTECTED
    else -> BoatHotbarSlotKind.UTILITY
}

/**
 * Selects the safest hotbar index (`0..8`) for staging a boat from main inventory, never blindly
 * overwriting slot `0` (sword/totem) or touching offhand:
 * 1. Already-held boat slot (`0..8`)
 * 2. Empty hotbar slot (`8 downTo 1`, then `0`)
 * 3. Safe utility slot (`8 -> 7 -> 6 -> ... -> 1`, strictly avoiding slot `0`)
 * 4. Fallback slot `8` (avoids slot `0` and offhand).
 */
internal fun selectSafeBoatHotbarSlot(hotbarSlots: List<BoatHotbarSlotKind>): Int {
    require(hotbarSlots.size == 9)
    val existingBoat = (0 until 9).firstOrNull { hotbarSlots[it] == BoatHotbarSlotKind.BOAT }
    if (existingBoat != null) return existingBoat
    val emptyUtility = (8 downTo 1).firstOrNull { hotbarSlots[it] == BoatHotbarSlotKind.EMPTY }
    if (emptyUtility != null) return emptyUtility
    if (hotbarSlots[0] == BoatHotbarSlotKind.EMPTY) return 0
    return (8 downTo 1).firstOrNull { hotbarSlots[it] == BoatHotbarSlotKind.UTILITY } ?: 8
}
