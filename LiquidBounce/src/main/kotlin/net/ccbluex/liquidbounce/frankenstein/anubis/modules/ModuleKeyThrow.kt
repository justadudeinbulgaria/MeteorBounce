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
import net.ccbluex.liquidbounce.event.events.KeyboardKeyEvent
import net.ccbluex.liquidbounce.event.events.MouseButtonEvent
import net.ccbluex.liquidbounce.event.events.RotationUpdateEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleFreeCam
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisSlotReturn
import net.ccbluex.liquidbounce.frankenstein.anubis.drop
import net.ccbluex.liquidbounce.frankenstein.anubis.take
import net.ccbluex.liquidbounce.frankenstein.anubis.tick
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.aiming.RotationTarget
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.aiming.features.MovementCorrection
import net.ccbluex.liquidbounce.utils.block.SwingMode
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.entity.useItem
import net.ccbluex.liquidbounce.utils.input.InputBind
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items

private const val KEY_THROW_BUFFER_TICKS = 10
private const val KEY_THROW_DOWN_PITCH = 90.0f
private const val KEY_THROW_RIGHT_CLICK_DELAY_TICKS = 2

private data class ThrowSource(
    val useOffhand: Boolean,
    val hotbarSlot: Int,
    val hasAnyMatchingItem: Boolean,
)

/**
 * Port of Anubis `KeyThrowModule` — buffers a key/mouse press for Ender Pearl or Wind Charge
 * for up to 10 ticks until hands are free and [ModuleAutoInvTotem.wantsHotbar] is false, supports
 * both offhand and hotbar slots (skipping items on cooldown), optionally aims downward and jumps
 * for a Wind Charge rocket-boost, and swaps back via [AnubisSlotReturn].
 */
object ModuleKeyThrow : ClientModule(
    name = "KeyThrow",
    category = ModuleCategories.COMBAT,
), AnubisModule {

    private val pearlKey by bind("PearlKey")
    private val windChargeKey by bind("WindChargeKey")
    private val windChargeBoostJump by boolean("WindChargeBoostJump", true)
    private val swapBack by boolean("SwapBack", true)

    private val slots = AnubisSlotReturn(holdTicks = 1)
    private var pendingItem: Item? = null
    private var pendingTicks = 0

    override fun onEnabled() {
        resetBuffer()
        slots.reset()
    }

    override fun onDisabled() {
        resetBuffer()
        slots.drop(mc.player, swapBack)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        resetBuffer()
        slots.reset()
    }

    @Suppress("unused")
    private val keyboardHandler = handler<KeyboardKeyEvent> { event ->
        handleTriggerInput(event.screen) { bind -> bind.matchesKeyPress(event) }
    }

    @Suppress("unused")
    private val mouseHandler = handler<MouseButtonEvent> { event ->
        handleTriggerInput(event.screen) { bind -> bind.matchesMousePress(event) }
    }

    @Suppress("unused")
    private val rotationUpdateHandler = handler<RotationUpdateEvent> {
        val targetItem = pendingItem ?: return@handler
        if (targetItem !== Items.WIND_CHARGE || !windChargeBoostJump) return@handler

        val currentPlayer = mc.player ?: return@handler
        val gameMode = mc.gameMode ?: return@handler
        if (!canExecuteThrow(areHandsFree(currentPlayer, gameMode), ModuleAutoInvTotem.wantsHotbar, canRotateForBoost(currentPlayer))) {
            return@handler
        }

        val source = findThrowSource(currentPlayer, targetItem)
        if (source.useOffhand || source.hotbarSlot >= 0) {
            requestDownwardRotation(currentPlayer.yRot)
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (!ModuleAutoInvTotem.wantsHotbar) {
            slots.tick(mc.player, swapBack)
        }

        val currentPlayer = mc.player
        val currentLevel = mc.level
        val gameMode = mc.gameMode
        if (currentPlayer == null || currentLevel == null || gameMode == null) {
            resetBuffer()
            return@handler
        }

        if (pendingItem != null) {
            tryThrow(currentPlayer, gameMode)
        }
    }

    fun resolveThrowPitch(isWindCharge: Boolean, windChargeBoostJump: Boolean, currentPitch: Float): Float =
        if (isWindCharge && windChargeBoostJump) KEY_THROW_DOWN_PITCH else currentPitch

    fun canExecuteThrow(handsFree: Boolean, totemWantsHotbar: Boolean, canRotateForWindCharge: Boolean): Boolean =
        handsFree && !totemWantsHotbar && canRotateForWindCharge

    @Suppress("LongParameterList")
    internal fun evaluateHandsFree(
        hasOpenScreen: Boolean,
        freeCamRunning: Boolean,
        isSpectator: Boolean,
        isDeadOrDying: Boolean,
        isUsingItem: Boolean,
        isHandsBusy: Boolean,
        isDestroying: Boolean,
    ): Boolean {
        if (hasOpenScreen || freeCamRunning || isSpectator || isDeadOrDying) return false
        return !isUsingItem && !isHandsBusy && !isDestroying
    }

    private fun handleTriggerInput(eventScreen: Screen?, matches: (InputBind) -> Boolean) {
        if (eventScreen != null || mc.gui.screen() != null || mc.player == null) return
        val item = when {
            !pearlKey.isUnbound && matches(pearlKey) -> Items.ENDER_PEARL
            !windChargeKey.isUnbound && matches(windChargeKey) -> Items.WIND_CHARGE
            else -> null
        }
        if (item != null) {
            pendingItem = item
            pendingTicks = 0
        }
    }

    private fun resetBuffer() {
        pendingItem = null
        pendingTicks = 0
    }

    private fun tryThrow(currentPlayer: LocalPlayer, gameMode: MultiPlayerGameMode) {
        if (++pendingTicks > KEY_THROW_BUFFER_TICKS) {
            resetBuffer()
            return
        }
        val targetItem = pendingItem ?: return

        val isWindCharge = targetItem === Items.WIND_CHARGE
        val needsBoostRotation = isWindCharge && windChargeBoostJump
        val canRotate = !needsBoostRotation || canRotateForBoost(currentPlayer)
        if (!canExecuteThrow(areHandsFree(currentPlayer, gameMode), ModuleAutoInvTotem.wantsHotbar, canRotate)) return

        val source = findThrowSource(currentPlayer, targetItem)
        if (!source.useOffhand && source.hotbarSlot < 0) {
            if (!source.hasAnyMatchingItem) {
                resetBuffer()
            }
            return
        }

        if (needsBoostRotation && !acquireBoostRotation(currentPlayer.yRot)) return

        val hand = if (source.useOffhand) {
            InteractionHand.OFF_HAND
        } else {
            if (!slots.take(currentPlayer, source.hotbarSlot)) return
            gameMode.ensureHasSentCarriedItem()
            InteractionHand.MAIN_HAND
        }

        resetBuffer()
        if (needsBoostRotation && currentPlayer.onGround()) {
            currentPlayer.jumpFromGround()
        }

        val throwPitch = resolveThrowPitch(isWindCharge, windChargeBoostJump, currentPlayer.xRot)
        useItem(hand = hand, yRot = currentPlayer.yRot, xRot = throwPitch, swingMode = SwingMode.DO_NOT_HIDE)
        mc.missTime = maxOf(mc.missTime, 1)
        mc.rightClickDelay = maxOf(mc.rightClickDelay, KEY_THROW_RIGHT_CLICK_DELAY_TICKS)
    }

    private fun acquireBoostRotation(yaw: Float): Boolean {
        requestDownwardRotation(yaw)
        val activeProvider = RotationManager.activeRotationProvider
        return RotationManager.activeRotationTarget == null || activeProvider == null || activeProvider === this
    }

    private fun requestDownwardRotation(yaw: Float) {
        RotationManager.setRotationTarget(
            RotationTarget(
                rotation = Rotation(yaw, KEY_THROW_DOWN_PITCH),
                processors = emptyList(),
                ticksUntilReset = 1,
                movementCorrection = MovementCorrection.SILENT,
            ),
            Priority.IMPORTANT_FOR_USAGE_3,
            this,
        )
    }
}

private fun areHandsFree(currentPlayer: LocalPlayer, gameMode: MultiPlayerGameMode): Boolean =
    ModuleKeyThrow.evaluateHandsFree(
        hasOpenScreen = mc.gui.screen() != null,
        freeCamRunning = ModuleFreeCam.running,
        isSpectator = currentPlayer.isSpectator,
        isDeadOrDying = currentPlayer.isDeadOrDying,
        isUsingItem = currentPlayer.isUsingItem,
        isHandsBusy = currentPlayer.isHandsBusy,
        isDestroying = gameMode.isDestroying,
    )

private fun canRotateForBoost(currentPlayer: LocalPlayer): Boolean =
    !currentPlayer.isFallFlying &&
        !currentPlayer.isSwimming &&
        !currentPlayer.isPassenger &&
        !currentPlayer.isSleeping

private fun findThrowSource(currentPlayer: LocalPlayer, targetItem: Item): ThrowSource {
    val cooldowns = currentPlayer.cooldowns
    val offhand = currentPlayer.offhandItem
    var hasMatching = offhand.`is`(targetItem)
    if (hasMatching && !cooldowns.isOnCooldown(offhand)) {
        return ThrowSource(useOffhand = true, hotbarSlot = -1, hasAnyMatchingItem = true)
    }

    val inventory = currentPlayer.inventory
    val selected = inventory.selectedSlot
    val mainHand = currentPlayer.mainHandItem
    if (mainHand.`is`(targetItem)) {
        hasMatching = true
        if (!cooldowns.isOnCooldown(mainHand)) {
            return ThrowSource(useOffhand = false, hotbarSlot = selected, hasAnyMatchingItem = true)
        }
    }

    for (slot in 0 until Inventory.SELECTION_SIZE) {
        val stack = inventory.getItem(slot)
        if (!stack.`is`(targetItem)) continue
        hasMatching = true
        if (!cooldowns.isOnCooldown(stack)) {
            return ThrowSource(useOffhand = false, hotbarSlot = slot, hasAnyMatchingItem = true)
        }
    }

    return ThrowSource(useOffhand = false, hotbarSlot = -1, hasAnyMatchingItem = hasMatching)
}
