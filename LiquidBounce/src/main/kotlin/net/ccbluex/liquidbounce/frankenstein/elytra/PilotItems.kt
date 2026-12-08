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
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.LeasePriority
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.useHotbarSlotOrOffhand
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.projectile.FireworkRocketEntity
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.Fireworks

/** Fireworks and elytras for the pilot (game thread only) */
@Suppress("TooManyFunctions")
internal object PilotItems {

    /** The chest slot in the player's own inventory menu */
    private const val CHEST_MENU_SLOT = 6
    /** An attached rocket follows the player within this many blocks */
    private const val ROCKET_SEARCH = 3.0
    private const val HOTBAR = 9
    internal const val FIREWORK_RESTOCK_THRESHOLD = 8

    internal val chestplateBackup = ChestplateBackupTracker()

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

    /** Safe boost fireworks sitting in main inventory slots (9..35), outside the hotbar and offhand */
    fun mainInventoryFireworks(player: LocalPlayer): Int =
        (HOTBAR until Inventory.MAIN_SIZE).sumOf { slot ->
            player.inventory.getItem(slot).takeIf(::isSafeBoostFirework)?.count ?: 0
        }

    /**
     * Moves the largest safe firework stack from main inventory (`9..35`) into a safe hotbar slot.
     * Returns the count staged into the hotbar, or `0` if none moved (or a container screen is open).
     */
    fun restockFireworksToHotbar(player: LocalPlayer): Int {
        if (player.containerMenu !== player.inventoryMenu) return 0
        if (ConflictMonitor.leases.isBlockedFor(ConflictMonitor.Resource.HOTBAR, ElytraPilot.OWNER, LeasePriority.AUTONOMOUS_ACTION)) {
            return 0
        }
        val gameMode = mc.gameMode ?: return 0
        val inventory = player.inventory
        val srcIndex = (HOTBAR until Inventory.MAIN_SIZE)
            .filter { isSafeBoostFirework(inventory.getItem(it)) }
            .maxByOrNull { inventory.getItem(it).count } ?: return 0
        val incomingCount = inventory.getItem(srcIndex).count
        val kinds = List(HOTBAR) { classifyHotbarSlot(inventory.getItem(it)) }
        val counts = List(HOTBAR) { inventory.getItem(it).count }
        val dstHotbar = pickFireworkRestockHotbarSlot(kinds, counts, incomingCount) ?: return 0
        if (kinds[dstHotbar] == HotbarSlotKind.SAFE_FIREWORK && counts[dstHotbar] >= incomingCount) return 0
        ConflictMonitor.leases.acquire(
            resource = ConflictMonitor.Resource.HOTBAR,
            owner = ElytraPilot.OWNER,
            priority = LeasePriority.AUTONOMOUS_ACTION,
            reason = "elytra:restockFireworks",
            ttlTicks = 2,
        )
        gameMode.handleContainerInput(
            player.inventoryMenu.containerId,
            srcIndex,
            dstHotbar,
            ContainerInput.SWAP,
            player,
        )
        return incomingCount
    }

    /** Uses a firework from the hotbar or off hand for [requester]; false when there is none there */
    fun useFirework(requester: EventListener): Boolean {
        if (ConflictMonitor.leases.isBlockedFor(ConflictMonitor.Resource.HOTBAR, ElytraPilot.OWNER, LeasePriority.AUTONOMOUS_ACTION)) {
            return false
        }
        val slot = Slots.OffhandWithHotbar.findSlot(::isSafeBoostFirework) ?: return false
        ConflictMonitor.leases.acquire(
            resource = ConflictMonitor.Resource.HOTBAR,
            owner = ElytraPilot.OWNER,
            priority = LeasePriority.AUTONOMOUS_ACTION,
            reason = "elytra:useFirework",
            ttlTicks = 2,
        )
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

    /** Swaps the worn chest item with the spare in [menuSlot] (three clicks, as a player would), tracking any replaced chestplate */
    fun swapElytra(player: LocalPlayer, menuSlot: Int) {
        if (player.containerMenu !== player.inventoryMenu || !player.containerMenu.carried.isEmpty) return
        val gameMode = mc.gameMode ?: return
        val worn = player.getItemBySlot(EquipmentSlot.CHEST)
        val wornKey = if (worn.isEmpty) null else BuiltInRegistries.ITEM.getKey(worn.item).toString()
        chestplateBackup.recordBeforeEquip(
            wornIsElytra = worn.`is`(Items.ELYTRA),
            wornItemKey = wornKey,
            targetMenuSlot = menuSlot,
        )
        swapChestWithMenuSlot(player, gameMode, menuSlot)
    }

    val hasChestplateBackup: Boolean
        get() = chestplateBackup.hasBackup

    val hasPendingChestplateRestore: Boolean
        get() = chestplateBackup.pendingRestore

    fun markPendingChestplateRestore() {
        chestplateBackup.markPendingRestore()
    }

    fun clearPendingChestplateRestore() {
        chestplateBackup.clearPendingRestore()
    }

    /** Restores the tracked pre-flight chestplate when safely landed/stopped (never mid-air while gliding or falling) */
    fun restoreChestplateIfSafe(player: LocalPlayer): Boolean {
        if (!chestplateBackup.hasBackup) {
            chestplateBackup.clearPendingRestore()
            return false
        }
        if (player.containerMenu !== player.inventoryMenu || !player.containerMenu.carried.isEmpty) return false
        if (!isSafeToRestoreChestplate(
                onGround = player.onGround(),
                inWater = player.isInWater,
                isFallFlying = player.isFallFlying,
                fallDistance = player.fallDistance,
            )
        ) {
            return false
        }
        val gameMode = mc.gameMode ?: return false
        val inventory = player.inventory
        val slotKeys = buildMap(Inventory.MAIN_SIZE) {
            for (idx in 0 until Inventory.MAIN_SIZE) {
                val stack = inventory.getItem(idx)
                put(menuSlot(idx), if (stack.isEmpty) null else BuiltInRegistries.ITEM.getKey(stack.item).toString())
            }
        }
        val restoreSlot = chestplateBackup.resolveRestoreMenuSlot(slotKeys)
        chestplateBackup.clear()
        if (restoreSlot == null) return false
        swapChestWithMenuSlot(player, gameMode, restoreSlot)
        return true
    }

    fun clearChestplateBackup() {
        chestplateBackup.clear()
    }

    private fun swapChestWithMenuSlot(
        player: LocalPlayer,
        gameMode: net.minecraft.client.multiplayer.MultiPlayerGameMode,
        menuSlot: Int,
    ) {
        if (!player.containerMenu.carried.isEmpty) return
        val id = player.inventoryMenu.containerId
        gameMode.handleContainerInput(id, menuSlot, 0, ContainerInput.PICKUP, player)
        gameMode.handleContainerInput(id, CHEST_MENU_SLOT, 0, ContainerInput.PICKUP, player)
        gameMode.handleContainerInput(id, menuSlot, 0, ContainerInput.PICKUP, player)
    }

    private val PROTECTED_ITEMS = setOf(
        Items.TOTEM_OF_UNDYING,
        Items.WATER_BUCKET,
        Items.ELYTRA,
        Items.SHIELD,
    )

    private fun classifyHotbarSlot(stack: ItemStack): HotbarSlotKind = when {
        stack.isEmpty -> HotbarSlotKind.EMPTY
        isSafeBoostFirework(stack) -> HotbarSlotKind.SAFE_FIREWORK
        stack.item in PROTECTED_ITEMS ||
            stack.isDamageableItem ||
            stack.get(DataComponents.FOOD) != null -> HotbarSlotKind.PROTECTED
        else -> HotbarSlotKind.UTILITY
    }

    private object Inventory {
        const val MAIN_SIZE = 36
    }
}

/** Inventory index → inventory menu slot: the hotbar (0–8) sits at 36–44, the rest (9–35) at 9–35 */
private fun menuSlot(index: Int) = if (index < 9) index + 36 else index

internal fun isSafeBoostFireworkData(isFireworkRocket: Boolean, fireworks: Fireworks?): Boolean =
    isFireworkRocket && fireworks?.explosions().isNullOrEmpty()

internal enum class HotbarSlotKind {
    EMPTY,
    SAFE_FIREWORK,
    PROTECTED,
    UTILITY,
}

internal fun shouldRestockFireworks(
    hotbarFireworks: Int,
    mainInventoryFireworks: Int,
    threshold: Int = PilotItems.FIREWORK_RESTOCK_THRESHOLD,
): Boolean = hotbarFireworks <= threshold && mainInventoryFireworks > 0

/**
 * Picks the safest hotbar destination (`0..8`) for restocking fireworks from main inventory, or
 * `null` when restocking would oscillate equal/smaller stacks or displace a protected slot while
 * the hotbar still holds fireworks:
 * 1. Empty hotbar slot (`8 downTo 1`, then `0`)
 * 2. Existing low firework slot when the incoming stack is strictly larger
 * 3. Non-protected utility slot (`8 downTo 1`, then `0`)
 * 4. Emergency fallback slot `8` ONLY when hotbar currently holds `0` fireworks (never slot `0`).
 */
internal fun pickFireworkRestockHotbarSlot(
    hotbarSlots: List<HotbarSlotKind>,
    hotbarCounts: List<Int> = List(hotbarSlots.size) { 0 },
    incomingCount: Int = 64,
): Int? {
    require(hotbarSlots.size == 9)
    if (incomingCount <= 0) return null
    val preferred = (8 downTo 1).firstOrNull { hotbarSlots[it] == HotbarSlotKind.EMPTY }
        ?: (if (hotbarSlots[0] == HotbarSlotKind.EMPTY) 0 else null)
        ?: (0 until 9)
            .filter {
                hotbarSlots[it] == HotbarSlotKind.SAFE_FIREWORK &&
                    hotbarCounts.getOrElse(it) { 0 } < incomingCount
            }
            .minByOrNull { hotbarCounts.getOrElse(it) { 0 } }
        ?: (8 downTo 1).firstOrNull { hotbarSlots[it] == HotbarSlotKind.UTILITY }
        ?: (if (hotbarSlots[0] == HotbarSlotKind.UTILITY) 0 else null)
    val hotbarFireworkCount = (0 until 9).sumOf { idx ->
        if (hotbarSlots[idx] == HotbarSlotKind.SAFE_FIREWORK) hotbarCounts.getOrElse(idx) { 0 } else 0
    }
    return preferred ?: if (hotbarFireworkCount > 0) null else 8
}

/**
 * Tracks a player's pre-flight chestplate swapped off for an Elytra so it can be restored
 * cleanly on landing/stop without losing it during mid-flight spare-Elytra swaps.
 */
internal class ChestplateBackupTracker {
    var savedMenuSlot: Int? = null
        private set
    var savedItemKey: String? = null
        private set
    var pendingRestore: Boolean = false
        private set

    val hasBackup: Boolean
        get() = savedItemKey != null

    fun recordBeforeEquip(wornIsElytra: Boolean, wornItemKey: String?, targetMenuSlot: Int) {
        if (wornIsElytra || wornItemKey == null || hasBackup) return
        savedItemKey = wornItemKey
        savedMenuSlot = targetMenuSlot
        pendingRestore = false
    }

    fun markPendingRestore() {
        if (hasBackup) pendingRestore = true
    }

    fun clearPendingRestore() {
        pendingRestore = false
    }

    fun resolveRestoreMenuSlot(slotItemKeys: Map<Int, String?>): Int? {
        val expected = savedItemKey ?: return null
        val preferred = savedMenuSlot
        if (preferred != null && slotItemKeys[preferred] == expected) {
            return preferred
        }
        return slotItemKeys.entries.firstOrNull { (_, key) -> key == expected }?.key
    }

    fun clear() {
        savedMenuSlot = null
        savedItemKey = null
        pendingRestore = false
    }
}

internal fun isSafeToRestoreChestplate(
    onGround: Boolean,
    inWater: Boolean,
    isFallFlying: Boolean,
    fallDistance: Double,
): Boolean = inWater || (!isFallFlying && (onGround || fallDistance < 2.0))
