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

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.frankenstein.anubis.AutoInvTotemMachine
import net.ccbluex.liquidbounce.frankenstein.anubis.DoubleHandTracker
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderExplosionUtility
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.Items

private const val MAIN_INVENTORY_END = 36

/**
 * Port of Anubis `AutoInvTotemModule` + `DoubleHand` — refills the offhand totem after a pop
 * via the player inventory or a fast hotbar swap, and optionally double-hands a mainhand totem
 * when effective health or nearby crystal damage is lethal.
 */
object ModuleAutoInvTotem : ClientModule(
    name = "AutoInvTotem",
    category = ModuleCategories.COMBAT,
), AnubisModule {

    enum class Mode(override val tag: String) : Tagged {
        INVENTORY("Inventory"),
        HOTBAR_SWAP("HotbarSwap"),
    }

    private val mode by enumChoice("Mode", Mode.INVENTORY)
    private val hotbarRefill by boolean("HotbarRefill", false)
    private val hotbarSlot by int("HotbarSlot", 1, 1..9).visibleWhen { hotbarRefill }
    private val reactionDelay by int("ReactionDelay", 0, 0..10, "ticks")
    private val swapDelay by int("SwapDelay", 1, 0..10, "ticks")
    private val closeDelay by int("CloseDelay", 0, 0..10, "ticks")
    private val switchBackDelay by int("SwitchBackDelay", 2, 0..10, "ticks").visibleWhen { mode == Mode.HOTBAR_SWAP }
    private val doubleHand by boolean("DoubleHand", false)

    private val machine = AutoInvTotemMachine()
    private val doubleHandTracker = DoubleHandTracker()

    private var clickedThisTick = false
    private var hotbarPreviousSlot = -1
    private var hotbarTargetSlot = -1

    /**
     * True while an inventory/hotbar totem swap pass is active or about to execute,
     * signaling cooperative modules such as [ModuleHoverTotem] to yield.
     */
    val isBusy: Boolean
        get() {
            if (!running) return false
            val currentPlayer = mc.player ?: return false
            if (!isEligibleTotemPlayer(currentPlayer)) return false
            val reserved = if (hotbarRefill) hotbarSlot - 1 else -1
            val offhandNeedsTotem = !currentPlayer.offhandItem.`is`(Items.TOTEM_OF_UNDYING) &&
                hasAnyTotem(currentPlayer.inventory, reserved, doubleHandTracker.isHolding)
            return computeBusyState(
                machineBusy = machine.isBusy,
                clickedThisTick = clickedThisTick,
                offhandNeedsTotem = offhandNeedsTotem,
            )
        }

    /**
     * True while [ModuleAutoInvTotem] actively owns the selected hotbar slot (hotbar swap or double hand).
     */
    val wantsHotbar: Boolean
        get() = running && computeWantsHotbarState(
            machineWantsHotbar = machine.wantsHotbar,
            doubleHandHolding = doubleHandTracker.isHolding,
        )

    override fun onEnabled() {
        resetRuntimeState()
    }

    override fun onDisabled() {
        val currentPlayer = mc.player
        if (currentPlayer != null) {
            if (machine.openedByUs && mc.gui.screen() is InventoryScreen) {
                currentPlayer.closeContainer()
            }
            val inHotbarStep = machine.step == AutoInvTotemMachine.Step.HOTBAR_SWAP ||
                machine.step == AutoInvTotemMachine.Step.HOTBAR_RETURN
            if (inHotbarStep && mc.gui.screen() == null) {
                restoreHotbarSwapSlot(currentPlayer.inventory, hotbarPreviousSlot, hotbarTargetSlot)
            }
            doubleHandTracker.putBack(currentPlayer.inventory.selectedSlot)?.let { restore ->
                if (Inventory.isHotbarSlot(restore)) {
                    currentPlayer.inventory.selectedSlot = restore
                }
            }
        }
        resetRuntimeState()
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetRuntimeState()
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent>(priority = EventPriorityConvention.FIRST_PRIORITY) {
        clickedThisTick = false
        val currentPlayer = mc.player
        val currentLevel = mc.level
        val gameMode = mc.gameMode
        val connection = mc.connection
        if (!canProcessTick(currentPlayer, currentLevel, gameMode, connection)) {
            if (currentPlayer != null && machine.openedByUs && mc.gui.screen() is InventoryScreen) {
                currentPlayer.closeContainer()
            }
            resetRuntimeState()
            return@handler
        }

        val activePlayer = currentPlayer!!
        val activeLevel = currentLevel!!
        val activeGameMode = gameMode!!
        val activeConnection = connection!!

        val openedByUsBeforeTick = machine.openedByUs
        val action = machine.tick(
            buildTickContext(activePlayer, activeGameMode, activeConnection),
            AutoInvTotemMachine.Config(
                mode = when (mode) {
                    Mode.INVENTORY -> AutoInvTotemMachine.Mode.INVENTORY
                    Mode.HOTBAR_SWAP -> AutoInvTotemMachine.Mode.HOTBAR_SWAP
                },
                hotbarRefill = hotbarRefill,
                hotbarSlot = hotbarSlot,
                reactionDelay = reactionDelay,
                swapDelay = swapDelay,
                closeDelay = closeDelay,
                switchBackDelay = switchBackDelay,
            ),
        )
        executeAction(action, openedByUsBeforeTick, activePlayer, activeGameMode, activeConnection)

        if (machine.step == AutoInvTotemMachine.Step.IDLE) {
            hotbarPreviousSlot = -1
            hotbarTargetSlot = -1
            tickAutoInvDoubleHand(activePlayer, activeLevel, doubleHand, doubleHandTracker)
        }
    }

    internal fun isClickSafe(player: LocalPlayer): Boolean {
        val input = player.lastSentInput
        return isClickSafeInput(
            wasSprinting = player.wasSprinting,
            forward = input.forward,
            backward = input.backward,
            left = input.left,
            right = input.right,
            jump = input.jump,
            shift = input.shift,
        )
    }

    @Suppress("LongParameterList")
    fun isClickSafeInput(
        wasSprinting: Boolean,
        forward: Boolean,
        backward: Boolean,
        left: Boolean,
        right: Boolean,
        jump: Boolean,
        shift: Boolean,
    ): Boolean = !wasSprinting && !forward && !backward && !left && !right && !jump && !shift

    fun selectHotbarTotemSlot(
        hasTotemAtSlot: (Int) -> Boolean,
        selectedSlot: Int,
        reservedSlot: Int,
        doubleHandHolding: Boolean,
    ): Int {
        var fallback = -1
        for (slot in 0 until Inventory.SELECTION_SIZE) {
            if (slot == selectedSlot || !hasTotemAtSlot(slot)) continue
            if (slot != reservedSlot) return slot
            fallback = slot
        }
        if (fallback != -1) return fallback
        val canUseSelected = !doubleHandHolding && Inventory.isHotbarSlot(selectedSlot) && hasTotemAtSlot(selectedSlot)
        return if (canUseSelected) selectedSlot else -1
    }

    fun shouldCloseInventoryAfterAction(
        action: AutoInvTotemMachine.Action,
        openedByUsBeforeTick: Boolean,
        isInventoryScreen: Boolean,
    ): Boolean = action == AutoInvTotemMachine.Action.CloseInventory && openedByUsBeforeTick && isInventoryScreen

    fun computeBusyState(
        machineBusy: Boolean,
        clickedThisTick: Boolean,
        offhandNeedsTotem: Boolean,
    ): Boolean = machineBusy || clickedThisTick || offhandNeedsTotem

    fun computeWantsHotbarState(
        machineWantsHotbar: Boolean,
        doubleHandHolding: Boolean,
    ): Boolean = machineWantsHotbar || doubleHandHolding

    private fun buildTickContext(
        currentPlayer: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        connection: ClientPacketListener,
    ): AutoInvTotemMachine.TickContext {
        val inventory = currentPlayer.inventory
        val screen = mc.gui.screen()
        val containerScreen = screen as? AbstractContainerScreen<*>
        val reserved = if (hotbarRefill) hotbarSlot - 1 else -1
        val targetRefillIndex = hotbarSlot - 1
        val latencyMs = connection.getPlayerInfo(currentPlayer.uuid)?.latency ?: 0
        return AutoInvTotemMachine.TickContext(
            offhandHasTotem = currentPlayer.offhandItem.`is`(Items.TOTEM_OF_UNDYING),
            mainHandHasTotem = currentPlayer.mainHandItem.`is`(Items.TOTEM_OF_UNDYING),
            selectedHotbarSlot = inventory.selectedSlot,
            hotbarTotemSlot = findHotbarTotemForMachine(inventory, reserved, doubleHandTracker.isHolding),
            storedTotemSlot = findStoredTotem(inventory),
            hotbarRefillTargetHasTotem = inventory.getItem(targetRefillIndex).`is`(Items.TOTEM_OF_UNDYING),
            screenOpen = containerScreen != null,
            isPlayerInventoryScreen = screen is InventoryScreen,
            cursorEmpty = containerScreen?.menu?.carried?.isEmpty ?: true,
            clickSafe = isClickSafe(currentPlayer),
            canOpenInventory = screen == null && !gameMode.isDestroying && !currentPlayer.isHandsBusy,
            canUseHotbar = screen == null && !currentPlayer.isHandsBusy,
            doubleHandHolding = doubleHandTracker.isHolding,
            usingMainHandItem = currentPlayer.isUsingItem && currentPlayer.usedItemHand == InteractionHand.MAIN_HAND,
            latencyMs = latencyMs,
        )
    }

    @Suppress("LongParameterList")
    private fun executeAction(
        action: AutoInvTotemMachine.Action,
        openedByUsBeforeTick: Boolean,
        currentPlayer: LocalPlayer,
        gameMode: MultiPlayerGameMode,
        connection: ClientPacketListener,
    ) {
        when (action) {
            AutoInvTotemMachine.Action.None -> Unit
            AutoInvTotemMachine.Action.OpenInventory -> mc.gui.setScreen(InventoryScreen(currentPlayer))
            AutoInvTotemMachine.Action.CloseInventory -> if (shouldCloseInventoryAfterAction(
                    action = action,
                    openedByUsBeforeTick = openedByUsBeforeTick,
                    isInventoryScreen = mc.gui.screen() is InventoryScreen,
                )
            ) {
                currentPlayer.closeContainer()
            }
            is AutoInvTotemMachine.Action.SwapSlotTo -> {
                if (performContainerSwap(mc.gui.screen() as? AbstractContainerScreen<*>, action, currentPlayer, gameMode)) {
                    clickedThisTick = true
                }
            }
            is AutoInvTotemMachine.Action.SelectHotbar -> {
                val inventory = currentPlayer.inventory
                if (Inventory.isHotbarSlot(action.slot)) {
                    if (machine.step == AutoInvTotemMachine.Step.HOTBAR_SWAP) {
                        if (hotbarPreviousSlot == -1) {
                            hotbarPreviousSlot = inventory.selectedSlot
                        }
                        hotbarTargetSlot = action.slot
                    }
                    inventory.selectedSlot = action.slot
                }
            }
            AutoInvTotemMachine.Action.SwapMainWithOffhand -> performOffhandPacketSwap(gameMode, connection)
        }
    }

    private fun resetRuntimeState() {
        machine.reset()
        doubleHandTracker.reset()
        clickedThisTick = false
        hotbarPreviousSlot = -1
        hotbarTargetSlot = -1
    }
}

private fun tickAutoInvDoubleHand(
    currentPlayer: LocalPlayer,
    currentLevel: ClientLevel,
    doubleHandEnabled: Boolean,
    doubleHandTracker: DoubleHandTracker,
) {
    val inventory = currentPlayer.inventory
    val effectiveHealth = currentPlayer.health + currentPlayer.absorptionAmount
    val maxCrystalDamage = if (doubleHandEnabled) {
        maxNearbyCrystalDamage(currentPlayer, currentLevel, effectiveHealth)
    } else {
        0f
    }
    val screen = net.ccbluex.liquidbounce.utils.client.mc.gui.screen()
    val canSwap = screen == null && !currentPlayer.isUsingItem && !currentPlayer.swinging
    val targetSlot = doubleHandTracker.tick(
        enabled = doubleHandEnabled,
        effectiveHealth = effectiveHealth,
        maxCrystalDamage = maxCrystalDamage,
        selectedSlot = inventory.selectedSlot,
        mainHandHasTotem = currentPlayer.mainHandItem.`is`(Items.TOTEM_OF_UNDYING),
        offhandHasTotem = currentPlayer.offhandItem.`is`(Items.TOTEM_OF_UNDYING),
        hotbarTotemSlot = findHotbarTotemForDoubleHand(inventory),
        canSwap = canSwap,
    )
    if (targetSlot != null && Inventory.isHotbarSlot(targetSlot)) {
        inventory.selectedSlot = targetSlot
    }
}

private fun isEligibleTotemPlayer(player: LocalPlayer): Boolean =
    !player.isDeadOrDying && !player.isSpectator && !player.hasInfiniteMaterials()

private fun canProcessTick(
    player: LocalPlayer?,
    level: ClientLevel?,
    gameMode: MultiPlayerGameMode?,
    connection: ClientPacketListener?,
): Boolean {
    if (player == null || level == null || gameMode == null || connection == null) {
        return false
    }
    return isEligibleTotemPlayer(player)
}

private fun performContainerSwap(
    screen: AbstractContainerScreen<*>?,
    action: AutoInvTotemMachine.Action.SwapSlotTo,
    currentPlayer: LocalPlayer,
    gameMode: MultiPlayerGameMode,
): Boolean {
    val menu = screen?.menu ?: return false
    if (!menu.carried.isEmpty) return false

    val menuSlot = menu.findSlot(currentPlayer.inventory, action.slot)
    if (!menuSlot.isPresent) return false

    gameMode.handleContainerInput(
        menu.containerId,
        menuSlot.asInt,
        action.targetButton,
        ContainerInput.SWAP,
        currentPlayer,
    )
    return true
}

private fun performOffhandPacketSwap(gameMode: MultiPlayerGameMode, connection: ClientPacketListener) {
    gameMode.ensureHasSentCarriedItem()
    while (net.ccbluex.liquidbounce.utils.client.mc.options.keySwapOffhand.consumeClick()) {
        // Drain queued vanilla offhand key presses so the slot swap stays clean.
    }
    connection.send(
        ServerboundPlayerActionPacket(
            ServerboundPlayerActionPacket.Action.SWAP_ITEM_WITH_OFFHAND,
            BlockPos.ZERO,
            Direction.DOWN,
        ),
    )
}

private fun maxNearbyCrystalDamage(currentPlayer: LocalPlayer, currentLevel: ClientLevel, effectiveHealth: Float): Float {
    if (effectiveHealth <= DoubleHandTracker.DANGER_HEALTH) return 0f
    val searchBox = currentPlayer.boundingBox.inflate(DoubleHandTracker.DANGER_RANGE)
    var maxDamage = 0f
    for (crystal in currentLevel.getEntitiesOfClass(EndCrystal::class.java, searchBox)) {
        if (currentPlayer.distanceTo(crystal) <= DoubleHandTracker.DANGER_RANGE) {
            val damage = ThunderExplosionUtility.calculateDamage(
                source = crystal.position(),
                target = currentPlayer,
            )
            if (damage > maxDamage) {
                maxDamage = damage
            }
        }
    }
    return maxDamage
}

private fun findHotbarTotemForMachine(inventory: Inventory, reservedSlot: Int, doubleHandHolding: Boolean): Int =
    ModuleAutoInvTotem.selectHotbarTotemSlot(
        hasTotemAtSlot = { slot -> inventory.getItem(slot).`is`(Items.TOTEM_OF_UNDYING) },
        selectedSlot = inventory.selectedSlot,
        reservedSlot = reservedSlot,
        doubleHandHolding = doubleHandHolding,
    )

private fun findHotbarTotemForDoubleHand(inventory: Inventory): Int {
    val selected = inventory.selectedSlot
    for (slot in 0 until Inventory.SELECTION_SIZE) {
        if (slot != selected && inventory.getItem(slot).`is`(Items.TOTEM_OF_UNDYING)) {
            return slot
        }
    }
    return if (inventory.getItem(selected).`is`(Items.TOTEM_OF_UNDYING)) selected else -1
}

private fun findStoredTotem(inventory: Inventory): Int {
    for (slot in Inventory.SELECTION_SIZE until MAIN_INVENTORY_END) {
        if (inventory.getItem(slot).`is`(Items.TOTEM_OF_UNDYING)) {
            return slot
        }
    }
    return -1
}

private fun hasAnyTotem(inventory: Inventory, reservedSlot: Int, doubleHandHolding: Boolean): Boolean =
    findStoredTotem(inventory) != -1 || findHotbarTotemForMachine(inventory, reservedSlot, doubleHandHolding) != -1

private fun restoreHotbarSwapSlot(inventory: Inventory, previousSlot: Int, targetSlot: Int) {
    if (Inventory.isHotbarSlot(previousSlot) &&
        previousSlot != targetSlot &&
        inventory.selectedSlot == targetSlot
    ) {
        inventory.selectedSlot = previousSlot
    }
}
