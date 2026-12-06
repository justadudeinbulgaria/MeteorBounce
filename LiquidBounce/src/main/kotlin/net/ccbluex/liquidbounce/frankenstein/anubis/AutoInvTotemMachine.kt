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

import net.minecraft.util.Mth
import net.minecraft.world.entity.player.Inventory

/**
 * Pure tick-driven 5-state machine ported from Anubis `AutoInvTotemModule`.
 *
 * Strictly guarantees that `CloseInventory` is emitted ONLY when `openedByUs == true`
 * so manually opened player/container inventories are never closed unexpectedly.
 */
class AutoInvTotemMachine {

    enum class Mode {
        INVENTORY,
        HOTBAR_SWAP,
    }

    enum class Step {
        IDLE,
        INVENTORY_SWAP,
        INVENTORY_CLOSE,
        HOTBAR_SWAP,
        HOTBAR_RETURN,
    }

    sealed interface Action {
        data object OpenInventory : Action
        data class SwapSlotTo(val slot: Int, val targetButton: Int) : Action
        data object CloseInventory : Action
        data class SelectHotbar(val slot: Int) : Action
        data object SwapMainWithOffhand : Action
        data object None : Action
    }

    data class Config(
        val mode: Mode = Mode.INVENTORY,
        val hotbarRefill: Boolean = false,
        val hotbarSlot: Int = 1,
        val reactionDelay: Int = 0,
        val swapDelay: Int = 1,
        val closeDelay: Int = 0,
        val switchBackDelay: Int = 2,
    )

    @Suppress("LongParameterList")
    data class TickContext(
        val offhandHasTotem: Boolean,
        val mainHandHasTotem: Boolean = false,
        val selectedHotbarSlot: Int = 0,
        val hotbarTotemSlot: Int = -1,
        val storedTotemSlot: Int = -1,
        val hotbarRefillTargetHasTotem: Boolean = false,
        val screenOpen: Boolean = false,
        val isPlayerInventoryScreen: Boolean = false,
        val cursorEmpty: Boolean = true,
        val clickSafe: Boolean = true,
        val canOpenInventory: Boolean = true,
        val canUseHotbar: Boolean = true,
        val doubleHandHolding: Boolean = false,
        val usingMainHandItem: Boolean = false,
        val latencyMs: Int = 0,
    )

    private class MachineState {
        var step: Step = Step.IDLE
        var openedByUs: Boolean = false
        var tickCount: Int = 0
        var readyAt: Int = 0
        var reactionAt: Int = -1
        var idleUntil: Int = 0
        var confirmDeadline: Int = -1
        var swappedAt: Int = -1
        var passSwaps: Int = 0
        var unsafeTicks: Int = 0
        var totemSlot: Int = -1
        var previousSlot: Int = -1
        var reselects: Int = 0
        var awaitingConfirm: Boolean = false

        fun schedule(next: Step, delayTicks: Int) {
            step = next
            readyAt = tickCount + delayTicks
        }

        fun endSequence() {
            step = Step.IDLE
            reactionAt = -1
            openedByUs = false
            passSwaps = 0
            unsafeTicks = 0
            totemSlot = -1
            previousSlot = -1
            reselects = 0
        }

        fun finishPass() {
            idleUntil = tickCount + PASS_COOLDOWN_TICKS
            endSequence()
        }

        fun updateConfirmStatus(ctx: TickContext) {
            if (ctx.offhandHasTotem) {
                confirmDeadline = -1
                awaitingConfirm = false
            } else {
                awaitingConfirm = confirmDeadline >= 0 && tickCount < confirmDeadline
            }
        }

        fun startInventoryPass(opened: Boolean, swapDelay: Int) {
            openedByUs = opened
            passSwaps = 0
            unsafeTicks = 0
            val delay = if (opened) maxOf(1, swapDelay) else swapDelay.coerceAtLeast(0)
            schedule(Step.INVENTORY_SWAP, delay)
        }

        fun deferUnsafeSwap(): Action {
            unsafeTicks++
            if (unsafeTicks > MAX_UNSAFE_TICKS) {
                schedule(Step.INVENTORY_CLOSE, 0)
            } else {
                readyAt = tickCount + 1
            }
            return Action.None
        }
    }

    private class StepExecutor(private val state: MachineState) {

        fun tryStart(ctx: TickContext, config: Config): Action {
            val offhandJob = !ctx.offhandHasTotem &&
                !state.awaitingConfirm &&
                (ctx.storedTotemSlot != -1 || ctx.hotbarTotemSlot != -1)
            val refillDue = isRefillDue(ctx, config)

            if (!offhandJob && !refillDue) {
                state.reactionAt = -1
                return Action.None
            }
            if (state.reactionAt < 0) {
                state.reactionAt = state.tickCount + config.reactionDelay.coerceAtLeast(0)
            }
            if (state.tickCount < state.reactionAt || state.tickCount < state.idleUntil) {
                return Action.None
            }
            return startReadyPass(ctx, config, offhandJob)
        }

        fun handleInventorySwap(ctx: TickContext, config: Config): Action {
            if (!ctx.screenOpen || (state.openedByUs && !ctx.isPlayerInventoryScreen)) {
                state.finishPass()
                return Action.None
            }
            if (!ctx.clickSafe || !ctx.cursorEmpty) {
                return state.deferUnsafeSwap()
            }

            val source = resolvePassSource(ctx, config)
            if (source == -1 || state.passSwaps >= MAX_PASS_SWAPS) {
                state.schedule(Step.INVENTORY_CLOSE, config.closeDelay.coerceAtLeast(0))
                return if (config.closeDelay <= 0) handleInventoryClose(ctx, config) else Action.None
            }

            val targetButton = if (!ctx.offhandHasTotem) {
                Inventory.SLOT_OFFHAND
            } else {
                (config.hotbarSlot - 1).coerceIn(0, Inventory.SELECTION_SIZE - 1)
            }
            state.passSwaps++
            val wantsSecondSwap = state.passSwaps < MAX_PASS_SWAPS &&
                config.hotbarRefill &&
                !ctx.offhandHasTotem &&
                ctx.storedTotemSlot != -1
            if (wantsSecondSwap) {
                state.schedule(Step.INVENTORY_SWAP, maxOf(1, config.swapDelay))
            } else {
                state.schedule(Step.INVENTORY_CLOSE, config.closeDelay.coerceAtLeast(0))
            }
            return Action.SwapSlotTo(source, targetButton)
        }

        fun handleInventoryClose(ctx: TickContext, config: Config): Action {
            val moreRefill = ctx.screenOpen &&
                state.passSwaps < MAX_PASS_SWAPS &&
                state.unsafeTicks <= MAX_UNSAFE_TICKS &&
                resolvePassSource(ctx, config) != -1

            if (moreRefill) {
                state.schedule(Step.INVENTORY_SWAP, maxOf(1, config.swapDelay))
                return Action.None
            }
            if (state.openedByUs && ctx.screenOpen && ctx.isPlayerInventoryScreen) {
                if (!ctx.clickSafe && ++state.unsafeTicks <= MAX_UNSAFE_TICKS) {
                    state.readyAt = state.tickCount + 1
                    return Action.None
                }
                state.finishPass()
                return Action.CloseInventory
            }
            state.finishPass()
            return Action.None
        }

        fun handleHotbarSwap(ctx: TickContext, config: Config): Action {
            if (ctx.screenOpen) {
                state.readyAt = state.tickCount + 1
                return Action.None
            }
            if (ctx.offhandHasTotem) {
                state.schedule(Step.HOTBAR_RETURN, 0)
                return handleHotbarReturn(ctx)
            }
            if (ctx.selectedHotbarSlot == state.totemSlot && ctx.mainHandHasTotem) {
                state.confirmDeadline = state.tickCount + confirmWindowTicks(ctx.latencyMs)
                state.awaitingConfirm = true
                state.swappedAt = state.tickCount
                state.schedule(Step.HOTBAR_RETURN, config.switchBackDelay.coerceAtLeast(0))
                return Action.SwapMainWithOffhand
            }
            if (ctx.hotbarTotemSlot in 0 until Inventory.SELECTION_SIZE && state.reselects++ < MAX_RESELECTS) {
                state.totemSlot = ctx.hotbarTotemSlot
                state.schedule(Step.HOTBAR_SWAP, config.swapDelay.coerceAtLeast(0))
                return Action.SelectHotbar(state.totemSlot)
            }
            state.idleUntil = state.tickCount + GIVE_UP_COOLDOWN_TICKS
            state.schedule(Step.HOTBAR_RETURN, 0)
            return handleHotbarReturn(ctx)
        }

        fun handleHotbarReturn(ctx: TickContext): Action {
            if (ctx.screenOpen || (state.swappedAt == state.tickCount && ctx.usingMainHandItem)) {
                state.readyAt = state.tickCount + 1
                return Action.None
            }
            val restore = if (
                Inventory.isHotbarSlot(state.previousSlot) &&
                state.previousSlot != state.totemSlot &&
                ctx.selectedHotbarSlot == state.totemSlot
            ) {
                state.previousSlot
            } else {
                null
            }
            state.endSequence()
            return if (restore != null) Action.SelectHotbar(restore) else Action.None
        }

        private fun startReadyPass(ctx: TickContext, config: Config, offhandJob: Boolean): Action {
            if (ctx.screenOpen) {
                state.startInventoryPass(opened = false, swapDelay = config.swapDelay)
                return Action.None
            }
            val useHotbar = offhandJob &&
                ctx.hotbarTotemSlot in 0 until Inventory.SELECTION_SIZE &&
                (config.mode == Mode.HOTBAR_SWAP || !ctx.canOpenInventory) &&
                ctx.canUseHotbar
            if (useHotbar) {
                state.totemSlot = ctx.hotbarTotemSlot
                state.previousSlot = ctx.selectedHotbarSlot
                state.reselects = 0
                state.schedule(Step.HOTBAR_SWAP, config.swapDelay.coerceAtLeast(0))
                return Action.SelectHotbar(state.totemSlot)
            }
            if (ctx.canOpenInventory) {
                state.startInventoryPass(opened = true, swapDelay = config.swapDelay)
                return Action.OpenInventory
            }
            state.idleUntil = state.tickCount + GIVE_UP_COOLDOWN_TICKS
            return Action.None
        }

        private fun isRefillDue(ctx: TickContext, config: Config): Boolean =
            ctx.offhandHasTotem &&
                config.hotbarRefill &&
                !ctx.hotbarRefillTargetHasTotem &&
                ctx.storedTotemSlot != -1 &&
                (ctx.screenOpen || (ctx.clickSafe && !ctx.doubleHandHolding))

        private fun resolvePassSource(ctx: TickContext, config: Config): Int {
            if (!ctx.offhandHasTotem) {
                return if (ctx.storedTotemSlot != -1) ctx.storedTotemSlot else ctx.hotbarTotemSlot
            }
            val needsRefill = config.hotbarRefill && !ctx.hotbarRefillTargetHasTotem && ctx.storedTotemSlot != -1
            return if (needsRefill) ctx.storedTotemSlot else -1
        }

        private fun confirmWindowTicks(latencyMs: Int): Int =
            Mth.clamp(latencyMs / 25 + 4, MIN_CONFIRM_TICKS, MAX_CONFIRM_TICKS)
    }

    private val state = MachineState()
    private val executor = StepExecutor(state)

    val step: Step
        get() = state.step

    val openedByUs: Boolean
        get() = state.openedByUs

    val isBusy: Boolean
        get() = state.step != Step.IDLE || state.awaitingConfirm

    val wantsHotbar: Boolean
        get() = state.step == Step.HOTBAR_SWAP || state.step == Step.HOTBAR_RETURN

    /**
     * Advances the state machine by one game tick and returns the [Action] command to execute.
     */
    fun tick(ctx: TickContext, config: Config = Config()): Action {
        state.tickCount++
        state.updateConfirmStatus(ctx)

        if (state.step == Step.IDLE) {
            val startAction = executor.tryStart(ctx, config)
            if (startAction != Action.None || state.step == Step.IDLE) {
                return startAction
            }
        }

        if (state.tickCount < state.readyAt) {
            return Action.None
        }

        return when (state.step) {
            Step.IDLE -> Action.None
            Step.INVENTORY_SWAP -> executor.handleInventorySwap(ctx, config)
            Step.INVENTORY_CLOSE -> executor.handleInventoryClose(ctx, config)
            Step.HOTBAR_SWAP -> executor.handleHotbarSwap(ctx, config)
            Step.HOTBAR_RETURN -> executor.handleHotbarReturn(ctx)
        }
    }

    fun reset() {
        state.endSequence()
        state.confirmDeadline = -1
        state.awaitingConfirm = false
    }

    companion object {
        private const val MIN_CONFIRM_TICKS = 10
        private const val MAX_CONFIRM_TICKS = 40
        private const val PASS_COOLDOWN_TICKS = 4
        private const val GIVE_UP_COOLDOWN_TICKS = 10
        private const val MAX_PASS_SWAPS = 2
        private const val MAX_RESELECTS = 2
        private const val MAX_UNSAFE_TICKS = 10
    }
}

/**
 * Pure lethal-danger mainhand totem tracker ported from Anubis `DoubleHand`.
 *
 * Activates when effective health (`HP + absorption`) drops to or below [DANGER_HEALTH] (6.0f)
 * or nearby crystal damage is lethal (`maxCrystalDamage >= effectiveHealth`), holding a hotbar
 * totem in the main hand until [SAFE_TICKS] (10) consecutive safe ticks elapse.
 */
class DoubleHandTracker {

    var isHolding: Boolean = false
        private set

    private var rearmed: Boolean = true
    private var holdSlot: Int = -1
    private var returnSlot: Int = -1
    private var safeTicks: Int = 0

    @Suppress("LongParameterList")
    fun tick(
        enabled: Boolean,
        effectiveHealth: Float,
        maxCrystalDamage: Float,
        selectedSlot: Int,
        mainHandHasTotem: Boolean,
        offhandHasTotem: Boolean,
        hotbarTotemSlot: Int,
        canSwap: Boolean = true,
    ): Int? {
        val danger = enabled && (effectiveHealth <= DANGER_HEALTH || maxCrystalDamage >= effectiveHealth)
        advanceSafeCounter(danger)

        if (isHolding && selectedSlot != holdSlot && !mainHandHasTotem) {
            isHolding = false
            rearmed = false
            returnSlot = -1
        }

        return when {
            isHolding -> maintainActiveHold(mainHandHasTotem, canSwap, hotbarTotemSlot)
            danger && rearmed -> acquireDangerHold(selectedSlot, mainHandHasTotem, offhandHasTotem, hotbarTotemSlot, canSwap)
            returnSlot != -1 && canSwap -> putBack(selectedSlot)
            else -> null
        }
    }

    fun putBack(selectedSlot: Int): Int? {
        if (returnSlot == -1) {
            return null
        }
        val restore = if (selectedSlot == holdSlot) returnSlot else null
        returnSlot = -1
        return restore
    }

    fun reset() {
        isHolding = false
        rearmed = true
        holdSlot = -1
        returnSlot = -1
        safeTicks = 0
    }

    private fun advanceSafeCounter(danger: Boolean) {
        safeTicks = if (danger) 0 else minOf(safeTicks + 1, SAFE_TICKS)
        if (safeTicks == SAFE_TICKS) {
            isHolding = false
            rearmed = true
        }
    }

    private fun maintainActiveHold(mainHandHasTotem: Boolean, canSwap: Boolean, hotbarTotemSlot: Int): Int? {
        if (mainHandHasTotem || !canSwap) {
            return null
        }
        if (Inventory.isHotbarSlot(hotbarTotemSlot)) {
            holdSlot = hotbarTotemSlot
            return hotbarTotemSlot
        }
        isHolding = false
        return null
    }

    private fun acquireDangerHold(
        selectedSlot: Int,
        mainHandHasTotem: Boolean,
        offhandHasTotem: Boolean,
        hotbarTotemSlot: Int,
        canSwap: Boolean,
    ): Int? {
        if (mainHandHasTotem) {
            isHolding = true
            if (selectedSlot != holdSlot) {
                returnSlot = -1
            }
            holdSlot = selectedSlot
            return null
        }
        if (Inventory.isHotbarSlot(hotbarTotemSlot) && canSwap && offhandHasTotem) {
            isHolding = true
            holdSlot = hotbarTotemSlot
            returnSlot = selectedSlot
            return hotbarTotemSlot
        }
        return null
    }

    companion object {
        const val DANGER_HEALTH = 6.0f
        const val DANGER_RANGE = 6.0
        const val SAFE_TICKS = 10
    }
}
