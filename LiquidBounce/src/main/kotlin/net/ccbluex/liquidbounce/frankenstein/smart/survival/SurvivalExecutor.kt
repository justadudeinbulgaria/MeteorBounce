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
package net.ccbluex.liquidbounce.frankenstein.smart.survival

import net.ccbluex.liquidbounce.event.events.KeybindIsPressedEvent
import net.ccbluex.liquidbounce.event.events.MovementInputEvent
import net.ccbluex.liquidbounce.event.events.SprintEvent
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatPacketHygiene
import net.ccbluex.liquidbounce.frankenstein.elytra.PilotItems
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleSurvivalSupervisor
import net.ccbluex.liquidbounce.frankenstein.tungsten.SurvivalDirective
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenExecutor
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenSurvivalBridge
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.inventory.HotbarItemSlot
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.findBestToolToMineBlock
import net.ccbluex.liquidbounce.utils.item.foodComponent
import net.ccbluex.liquidbounce.utils.item.getPotionEffects
import net.ccbluex.liquidbounce.utils.kotlin.Priority
import net.ccbluex.liquidbounce.utils.movement.DirectionalInput
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket
import net.minecraft.tags.BlockTags
import net.minecraft.tags.FluidTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.effect.MobEffects
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.entity.vehicle.boat.AbstractBoat
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Anti-cheat-safe runtime executor for [SurvivalPlan] actions.
 *
 * Guarantees:
 * - Zero water-bucket clutches or unsolicited water placements
 * - Smooth GCD-quantized rotations via [RotationManager] + [TungstenExecutor.buildRotationTarget]
 * - Slot swap cooldown (`>= 2` ticks when Active Adapt is ON), zero duplicate slot packets,
 *   and reliable restoration of the original hotbar slot on exit or non-hotbar transitions
 * - Full cleanup of every synthetic input (`useKey`, mining, jump, forward, sprint, sneak,
 *   rotations, and [TungstenSurvivalBridge] directives) on exit, pause, death, or world change
 */
@Suppress("TooManyFunctions")
internal class SurvivalExecutor {

    private var targetYaw: Float? = null
    private var targetPitch: Float? = null
    private var overrideMovement: Boolean = false
    private var moveForward: Boolean = false
    private var moveJump: Boolean = false
    private var moveSneak: Boolean = false
    private var moveSprint: Boolean = false
    private var holdUseKey: Boolean = false
    private var startedUseItem: Boolean = false
    private var miningPos: BlockPos? = null

    private var savedHotbarSlot: Int? = null
    private var lastSlotSwapTick: Long = -SLOT_SWAP_COOLDOWN_TICKS
    private var lastInventoryClickTick: Long = -INVENTORY_CLICK_COOLDOWN_TICKS
    private var dismountTicks: Int = 0
    private var tungstenUnresponsiveTicks: Int = 0
    private var hasPublishedDirective: Boolean = false

    val isUsingTungstenDirective: Boolean
        get() = hasPublishedDirective &&
            !TungstenSurvivalBridge.isSafeguardTripped &&
            TungstenSurvivalBridge.isSurvivalSteeringActive

    val isDirectFallbackActive: Boolean
        get() = overrideMovement

    fun hasPendingCleanup(): Boolean =
        savedHotbarSlot != null ||
            overrideMovement ||
            targetYaw != null ||
            holdUseKey ||
            miningPos != null ||
            hasPublishedDirective

    fun inspectInventory(player: LocalPlayer, effectiveHealth: Float): SurvivalInventoryState =
        SurvivalExecutorHelpers.inspectInventory(player, effectiveHealth)

    fun execute(plan: SurvivalPlan, player: LocalPlayer, level: ClientLevel, tick: Long) {
        val action = plan.action
        if (action == null) {
            releaseAll(player = player, restoreSlot = true, tick = tick)
            return
        }

        if (plan.detail != SurvivalActionDetail.DIG_SUFFOCATE) stopMining()
        if (!SurvivalExecutorHelpers.isUseItemDetail(plan.detail)) stopUsingItem(player)
        if (!SurvivalExecutorHelpers.usesHotbarSlot(plan.detail) && savedHotbarSlot != null) {
            restoreHotbarSlot(player, tick)
        }
        if (!SurvivalExecutorHelpers.isTungstenDirectiveAction(action) || plan.detail == SurvivalActionDetail.DRINK_FIRE_RES) {
            clearDirective()
        }

        // Clear stale per-tick rotation and movement targets before dispatching the current action.
        targetYaw = null
        targetPitch = null
        clearMovementOverrides()

        if (player.isPassenger && plan.requiresVehicleDismount) {
            executeVehicleDismount(player)
            return
        }
        dismountTicks = 0

        dispatchDetail(plan, player, level, tick)
    }

    private fun dispatchDetail(plan: SurvivalPlan, player: LocalPlayer, level: ClientLevel, tick: Long) {
        when (plan.detail) {
            SurvivalActionDetail.EQUIP_TOTEM -> executeArmTotem(player, tick)
            SurvivalActionDetail.DEPLOY_ELYTRA -> executeElytraDeploy(player, tick)
            SurvivalActionDetail.DRINK_FIRE_RES -> executeDrinkFireRes(player, tick)
            SurvivalActionDetail.ESCAPE_LAVA_MOVE -> executeLavaEscapeMove(plan, player, level, tick)
            SurvivalActionDetail.RETREAT_BLAST -> executeBlastRetreat(plan, player, tick)
            SurvivalActionDetail.DIG_SUFFOCATE -> executeSuffocateDig(player, level, tick)
            SurvivalActionDetail.SURFACE_WATER -> executeDrownSurface(plan, player, tick)
            SurvivalActionDetail.EAT_GOLDEN_APPLE -> executeEatRecovery(player, preferGapple = true, tick = tick)
            SurvivalActionDetail.EAT_FOOD -> executeEatRecovery(player, preferGapple = false, tick = tick)
            SurvivalActionDetail.NONE -> releaseAll(player = player, restoreSlot = true, tick = tick)
        }
    }

    fun releaseAll(player: LocalPlayer?, restoreSlot: Boolean, tick: Long = Long.MAX_VALUE) {
        clearDirective()
        clearMovementOverrides()
        targetYaw = null
        targetPitch = null
        dismountTicks = 0
        tungstenUnresponsiveTicks = 0
        stopMining()
        if (player != null) {
            stopUsingItem(player)
            if (restoreSlot) restoreHotbarSlot(player, tick)
        } else {
            holdUseKey = false
            startedUseItem = false
            savedHotbarSlot = null
        }
    }

    fun onWorldOrDeathReset() {
        clearDirective()
        clearMovementOverrides()
        targetYaw = null
        targetPitch = null
        dismountTicks = 0
        tungstenUnresponsiveTicks = 0
        holdUseKey = false
        startedUseItem = false
        miningPos = null
        savedHotbarSlot = null
    }

    fun onMovementInput(event: MovementInputEvent) {
        if (!overrideMovement) return
        val dismountSneak = moveSneak && mc.player?.isPassenger == true
        event.directionalInput = if (moveForward) DirectionalInput.FORWARDS else DirectionalInput.NONE
        event.jump = moveJump
        event.sneak = dismountSneak
    }

    fun onSprint(event: SprintEvent) {
        if (!overrideMovement) return
        if (event.source == SprintEvent.Source.NETWORK) return
        val allowSprint = moveSprint && moveForward && !moveSneak && !AntiCheatPacketHygiene.engine.isSettling
        event.sprint = allowSprint
    }

    fun onRotationUpdate() {
        val yaw = targetYaw ?: return
        val pitch = targetPitch ?: 0f
        val smooth = TungstenExecutor.isAntiCheatAdaptEnabled()
        val gcd = TungstenExecutor.currentGcdStepDeg()
        val cur = RotationManager.currentRotation
        val baseYaw = cur?.yaw ?: mc.player?.yRot ?: yaw
        val basePitch = cur?.pitch ?: mc.player?.xRot ?: pitch
        val qYaw = if (smooth) {
            baseYaw + TungstenExecutor.quantizeAngleDelta(SurvivalExecutorHelpers.wrapDegrees(yaw - baseYaw), gcd)
        } else {
            yaw
        }
        val qPitch = if (smooth) {
            (basePitch + TungstenExecutor.quantizeAngleDelta(pitch - basePitch, gcd)).coerceIn(-MAX_PITCH, MAX_PITCH)
        } else {
            pitch.coerceIn(-MAX_PITCH, MAX_PITCH)
        }
        RotationManager.setRotationTarget(
            TungstenExecutor.buildRotationTarget(
                yaw = qYaw,
                pitch = qPitch,
                smoothRotations = smooth,
                strictness = TungstenExecutor.currentAntiCheatStrictness(),
            ),
            Priority.IMPORTANT_FOR_PLAYER_LIFE,
            ModuleSurvivalSupervisor,
        )
    }

    fun onKeybindIsPressed(event: KeybindIsPressedEvent) {
        if (holdUseKey && event.keyBinding == mc.options.keyUse) {
            event.isPressed = true
        }
    }

    private fun executeVehicleDismount(player: LocalPlayer) {
        if (!player.isPassenger) return
        clearDirective()
        (player.vehicle as? AbstractBoat)?.setInput(false, false, false, false)
        overrideMovement = true
        moveForward = false
        moveJump = false
        moveSneak = true
        moveSprint = false
        targetYaw = null
        targetPitch = null
        dismountTicks++
        if (dismountTicks >= DISMOUNT_SNEAK_TICKS) {
            player.stopRiding()
        }
    }

    private fun executeArmTotem(player: LocalPlayer, tick: Long) {
        if (player.offhandItem.`is`(Items.TOTEM_OF_UNDYING)) return
        if (!canMutatePlayerInventory(player, tick)) return
        val gameMode = mc.gameMode ?: return
        val totemIndex = SurvivalExecutorHelpers.findTotemSlot(player) ?: return
        val slotId = SurvivalExecutorHelpers.menuSlot(totemIndex)
        val containerId = player.inventoryMenu.containerId
        if (HotbarItemSlot.OFFHAND.canBeSwapTarget) {
            gameMode.handleContainerInput(containerId, slotId, Inventory.SLOT_OFFHAND, ContainerInput.SWAP, player)
        } else {
            gameMode.handleContainerInput(containerId, slotId, 0, ContainerInput.PICKUP, player)
            gameMode.handleContainerInput(containerId, OFFHAND_MENU_SLOT, 0, ContainerInput.PICKUP, player)
            gameMode.handleContainerInput(containerId, slotId, 0, ContainerInput.PICKUP, player)
        }
        lastInventoryClickTick = tick
    }

    private fun equipSpareElytra(player: LocalPlayer, tick: Long) {
        if (!canMutatePlayerInventory(player, tick)) return
        val gameMode = mc.gameMode ?: return
        val spareMenuSlot = SurvivalExecutorHelpers.findUsableElytraMenuSlot(player) ?: return
        // Swap chestplate/elytra directly without polluting ElytraPilot's shared chestplateBackup.
        val containerId = player.inventoryMenu.containerId
        gameMode.handleContainerInput(containerId, spareMenuSlot, 0, ContainerInput.PICKUP, player)
        gameMode.handleContainerInput(containerId, CHEST_MENU_SLOT, 0, ContainerInput.PICKUP, player)
        gameMode.handleContainerInput(containerId, spareMenuSlot, 0, ContainerInput.PICKUP, player)
        lastInventoryClickTick = tick
    }

    private fun executeElytraDeploy(player: LocalPlayer, tick: Long) {
        if (!PilotItems.elytraGlides(player)) {
            equipSpareElytra(player, tick)
            return
        }
        targetYaw = player.yRot
        targetPitch = LEVEL_GLIDE_PITCH
        if (player.isFallFlying || player.onGround() || AntiCheatPacketHygiene.engine.isSettling) return
        if (player.tryToStartFallFlying()) {
            player.connection.send(
                ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING),
            )
        } else {
            overrideMovement = true
            moveJump = (tick and 1L) == 0L
        }
    }

    private fun executeDrinkFireRes(player: LocalPlayer, tick: Long) {
        val slot = SurvivalExecutorHelpers.findFireResPotionSlot(player) ?: return
        if (!selectHotbarSlot(player, slot, tick)) return
        triggerMainHandUse(player)
    }

    private fun executeLavaEscapeMove(plan: SurvivalPlan, player: LocalPlayer, level: ClientLevel, tick: Long) {
        if (tryDelegateToTungsten(plan, SurvivalDirective.EscapeLava(issuedTick = tick))) return
        val shore = SurvivalExecutorHelpers.findNearestDryShore(player, level)
        if (shore != null) {
            val dx = shore.x + 0.5 - player.x
            val dz = shore.z + 0.5 - player.z
            targetYaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
            targetPitch = LAVA_ESCAPE_PITCH
        } else {
            targetYaw = player.yRot
            targetPitch = LAVA_ESCAPE_PITCH
        }
        overrideMovement = true
        moveForward = true
        moveJump = true
        moveSneak = false
        moveSprint = false
    }

    private fun executeBlastRetreat(plan: SurvivalPlan, player: LocalPlayer, tick: Long) {
        val threat = plan.threat ?: return
        val directive = SurvivalDirective.RetreatFrom(
            threatX = threat.x,
            threatY = threat.y,
            threatZ = threat.z,
            safeDist = SurvivalPlanner.BLAST_SAFE_EXIT_DIST,
            issuedTick = tick,
        )
        if (tryDelegateToTungsten(plan, directive)) return
        val dx = player.x - threat.x
        val dz = player.z - threat.z
        val yaw = if (hypot(dx, dz) > MIN_VECTOR_LEN) {
            Math.toDegrees(atan2(-dx, dz)).toFloat()
        } else {
            player.yRot
        }
        targetYaw = yaw
        targetPitch = 0f
        overrideMovement = true
        moveForward = true
        moveJump = player.horizontalCollision || player.isInWater
        moveSneak = false
        moveSprint = !player.isInWater
    }

    private fun executeSuffocateDig(player: LocalPlayer, level: ClientLevel, tick: Long) {
        val target = SurvivalExecutorHelpers.findSuffocatingBlock(player, level) ?: return
        val state = level.getBlockState(target)
        val bestTool = Slots.Hotbar.findBestToolToMineBlock(state)?.hotbarIndex
        if (bestTool != null) {
            selectHotbarSlot(player, bestTool, tick)
        }
        val dx = target.x + 0.5 - player.x
        val dy = target.y + 0.5 - player.eyeY
        val dz = target.z + 0.5 - player.z
        val horiz = hypot(dx, dz).coerceAtLeast(MIN_VECTOR_LEN)
        val aimYaw = Math.toDegrees(atan2(-dx, dz)).toFloat()
        val aimPitch = Math.toDegrees(-atan2(dy, horiz)).toFloat().coerceIn(-MAX_PITCH, MAX_PITCH)
        targetYaw = aimYaw
        targetPitch = aimPitch
        if (AntiCheatPacketHygiene.engine.isSettling || !isRotationAligned(player, aimYaw, aimPitch)) {
            stopMining()
            return
        }
        val face = if (target.y >= player.blockY + 1) Direction.DOWN else Direction.UP
        mc.gameMode?.continueDestroyBlock(target, face)
        player.swing(InteractionHand.MAIN_HAND)
        miningPos = target
    }

    private fun executeDrownSurface(plan: SurvivalPlan, player: LocalPlayer, tick: Long) {
        if (tryDelegateToTungsten(plan, SurvivalDirective.SurfaceWater(issuedTick = tick))) return
        targetYaw = player.yRot
        targetPitch = SURFACE_WATER_PITCH
        overrideMovement = true
        moveForward = true
        moveJump = true
        moveSneak = false
        moveSprint = false
    }

    private fun executeEatRecovery(player: LocalPlayer, preferGapple: Boolean, tick: Long) {
        val effectiveHealth = player.health + player.absorptionAmount
        val slot = if (preferGapple) {
            SurvivalExecutorHelpers.findGoldenAppleSlot(player, effectiveHealth)
                ?: SurvivalExecutorHelpers.findBestFoodSlot(player)
        } else {
            SurvivalExecutorHelpers.findBestFoodSlot(player)
                ?: SurvivalExecutorHelpers.findGoldenAppleSlot(player, effectiveHealth)
        } ?: return
        if (!selectHotbarSlot(player, slot, tick)) return
        triggerMainHandUse(player)
    }

    private fun triggerMainHandUse(player: LocalPlayer) {
        if (AntiCheatPacketHygiene.engine.isSettling) return
        // Release an active offhand use (e.g., raised shield) so main-hand eating/drinking can start cleanly.
        if (player.isUsingItem && player.usedItemHand == InteractionHand.OFF_HAND) {
            runCatching { mc.gameMode?.releaseUsingItem(player) }
            holdUseKey = false
            return
        }
        holdUseKey = true
        if (!player.isUsingItem) {
            mc.gameMode?.useItem(player, InteractionHand.MAIN_HAND)
            startedUseItem = true
        }
    }

    private fun isRotationAligned(player: LocalPlayer, aimYaw: Float, aimPitch: Float): Boolean {
        if (!TungstenExecutor.isAntiCheatAdaptEnabled()) return true
        val cur = RotationManager.currentRotation
        val curYaw = cur?.yaw ?: player.yRot
        val curPitch = cur?.pitch ?: player.xRot
        return abs(SurvivalExecutorHelpers.wrapDegrees(aimYaw - curYaw)) <= DIG_ALIGN_MAX_DEG &&
            abs(aimPitch - curPitch) <= DIG_ALIGN_MAX_DEG
    }

    private fun canMutatePlayerInventory(player: LocalPlayer, tick: Long): Boolean {
        if (player.containerMenu !== player.inventoryMenu) return false
        if (!player.containerMenu.carried.isEmpty) return false
        val cooldown = if (TungstenExecutor.isAntiCheatAdaptEnabled()) INVENTORY_CLICK_COOLDOWN_TICKS else 1L
        return tick - lastInventoryClickTick >= cooldown
    }

    private fun tryDelegateToTungsten(plan: SurvivalPlan, directive: SurvivalDirective): Boolean {
        if (plan.mode != SurvivalExecutionMode.TUNGSTEN_DIRECTIVE || TungstenSurvivalBridge.isSafeguardTripped) {
            clearDirective()
            return false
        }
        TungstenSurvivalBridge.publishDirective(directive)
        hasPublishedDirective = true
        if (TungstenSurvivalBridge.isSurvivalSteeringActive) {
            tungstenUnresponsiveTicks = 0
            clearMovementOverrides()
            targetYaw = null
            targetPitch = null
            return true
        }
        tungstenUnresponsiveTicks++
        // Allow 1 tick for TungstenEngine's tickHandler to pick up the newly published directive;
        // if still inactive on tick 2+, fall through to direct steering without waiting.
        return tungstenUnresponsiveTicks < TUNGSTEN_HANDOFF_GRACE_TICKS
    }

    private fun clearDirective() {
        if (hasPublishedDirective) {
            TungstenSurvivalBridge.clearDirective()
            hasPublishedDirective = false
        }
        tungstenUnresponsiveTicks = 0
    }

    private fun clearMovementOverrides() {
        overrideMovement = false
        moveForward = false
        moveJump = false
        moveSneak = false
        moveSprint = false
    }

    private fun stopMining() {
        if (miningPos != null) {
            runCatching { mc.gameMode?.stopDestroyBlock() }
            miningPos = null
        }
    }

    private fun stopUsingItem(player: LocalPlayer) {
        holdUseKey = false
        if (startedUseItem) {
            if (player.isUsingItem) {
                runCatching { mc.gameMode?.releaseUsingItem(player) }
            }
            startedUseItem = false
        }
    }

    private fun selectHotbarSlot(player: LocalPlayer, slot: Int, tick: Long): Boolean {
        if (slot !in 0 until SurvivalExecutorHelpers.HOTBAR_SLOTS) return false
        val current = player.inventory.selectedSlot
        if (current == slot) return true
        val cooldown = if (TungstenExecutor.isAntiCheatAdaptEnabled()) SLOT_SWAP_COOLDOWN_TICKS else 0L
        if (tick - lastSlotSwapTick < cooldown) return false
        if (savedHotbarSlot == null) savedHotbarSlot = current
        player.inventory.selectedSlot = slot
        lastSlotSwapTick = tick
        return true
    }

    private fun restoreHotbarSlot(player: LocalPlayer, tick: Long) {
        val original = savedHotbarSlot ?: return
        if (original !in 0 until SurvivalExecutorHelpers.HOTBAR_SLOTS || player.inventory.selectedSlot == original) {
            savedHotbarSlot = null
            return
        }
        val cooldown = if (TungstenExecutor.isAntiCheatAdaptEnabled()) SLOT_SWAP_COOLDOWN_TICKS else 0L
        if (tick != Long.MAX_VALUE && tick - lastSlotSwapTick < cooldown) return
        player.inventory.selectedSlot = original
        if (tick != Long.MAX_VALUE) lastSlotSwapTick = tick
        savedHotbarSlot = null
    }

    private companion object {
        const val CHEST_MENU_SLOT = 6
        const val OFFHAND_MENU_SLOT = 45
        const val SLOT_SWAP_COOLDOWN_TICKS = 2L
        const val INVENTORY_CLICK_COOLDOWN_TICKS = 2L
        const val DISMOUNT_SNEAK_TICKS = 2
        const val TUNGSTEN_HANDOFF_GRACE_TICKS = 2
        const val LEVEL_GLIDE_PITCH = 0f
        const val LAVA_ESCAPE_PITCH = -12f
        const val SURFACE_WATER_PITCH = -75f
        const val MAX_PITCH = 89f
        const val DIG_ALIGN_MAX_DEG = 18f
        const val MIN_VECTOR_LEN = 1e-4
    }
}

@Suppress("TooManyFunctions")
private object SurvivalExecutorHelpers {

    const val HOTBAR_SLOTS = 9
    private const val MAIN_INV_SLOTS = 36
    private const val HOTBAR_MENU_OFFSET = 36
    private const val SHORE_SCAN_RADIUS = 6
    private const val EYE_AABB_HALF_HEIGHT = 0.2
    private const val AABB_EPS = 1e-3
    private const val FULL_CIRCLE_DEG = 360f
    private const val HALF_CIRCLE_DEG = 180f
    private const val ENCHANTED_GAPPLE_HEALTH = 8f
    private const val ACTIVE_GAPPLE_ABSORPTION = 2f
    private const val EMERGENCY_REGAPPLE_HEALTH = 6f

    private val UNSAFE_FOODS: Set<Item> = setOf(
        Items.ROTTEN_FLESH,
        Items.SPIDER_EYE,
        Items.PUFFERFISH,
        Items.POISONOUS_POTATO,
        Items.CHORUS_FRUIT,
        Items.SUSPICIOUS_STEW,
    )

    private val SHORE_HAZARD_BLOCKS: Set<Block> = setOf(
        Blocks.CAMPFIRE,
        Blocks.SOUL_CAMPFIRE,
        Blocks.MAGMA_BLOCK,
        Blocks.CACTUS,
        Blocks.SWEET_BERRY_BUSH,
        Blocks.WITHER_ROSE,
        Blocks.POWDER_SNOW,
    )

    fun inspectInventory(player: LocalPlayer, effectiveHealth: Float): SurvivalInventoryState {
        val inv = player.inventory
        var hasTotemInv = false
        var hasElytraInv = false
        for (idx in 0 until MAIN_INV_SLOTS) {
            val stack = inv.getItem(idx)
            if (stack.`is`(Items.TOTEM_OF_UNDYING)) hasTotemInv = true
            if (stack.`is`(Items.ELYTRA) && !stack.nextDamageWillBreak()) hasElytraInv = true
        }
        val skipSecondGapple = player.absorptionAmount >= ACTIVE_GAPPLE_ABSORPTION &&
            player.hasEffect(MobEffects.REGENERATION) &&
            effectiveHealth > EMERGENCY_REGAPPLE_HEALTH
        val gappleAvailable = !skipSecondGapple && findGoldenAppleSlot(player, effectiveHealth) != null
        return SurvivalInventoryState(
            hasTotemInOffhand = player.offhandItem.`is`(Items.TOTEM_OF_UNDYING),
            hasTotemInInventory = hasTotemInv,
            elytraEquippedUsable = PilotItems.elytraGlides(player),
            elytraInHotbarOrInvUsable = hasElytraInv,
            hasFireResistancePotionInHotbar = findFireResPotionSlot(player) != null,
            hasGoldenAppleInHotbar = gappleAvailable,
            hasFoodInHotbar = findBestFoodSlot(player) != null,
        )
    }

    fun findTotemSlot(player: LocalPlayer): Int? {
        for (idx in 0 until MAIN_INV_SLOTS) {
            if (player.inventory.getItem(idx).`is`(Items.TOTEM_OF_UNDYING)) return idx
        }
        return null
    }

    fun findUsableElytraMenuSlot(player: LocalPlayer): Int? {
        var bestSlot: Int? = null
        var bestRemaining = -1
        for (idx in 0 until MAIN_INV_SLOTS) {
            val stack = player.inventory.getItem(idx)
            if (!stack.`is`(Items.ELYTRA) || stack.nextDamageWillBreak()) continue
            val remaining = stack.maxDamage - stack.damageValue
            if (remaining > bestRemaining) {
                bestRemaining = remaining
                bestSlot = menuSlot(idx)
            }
        }
        return bestSlot
    }

    fun findFireResPotionSlot(player: LocalPlayer): Int? {
        for (slot in 0 until HOTBAR_SLOTS) {
            val stack = player.inventory.getItem(slot)
            if (stack.`is`(Items.POTION) && stack.getPotionEffects().any { it.effect == MobEffects.FIRE_RESISTANCE }) {
                return slot
            }
        }
        return null
    }

    fun findGoldenAppleSlot(player: LocalPlayer, effectiveHealth: Float): Int? {
        var enchantedSlot: Int? = null
        for (slot in 0 until HOTBAR_SLOTS) {
            val stack = player.inventory.getItem(slot)
            if (stack.`is`(Items.GOLDEN_APPLE)) return slot
            if (stack.`is`(Items.ENCHANTED_GOLDEN_APPLE) && enchantedSlot == null) enchantedSlot = slot
        }
        return if (effectiveHealth <= ENCHANTED_GAPPLE_HEALTH) enchantedSlot else null
    }

    fun findBestFoodSlot(player: LocalPlayer): Int? {
        var bestSlot: Int? = null
        var bestScore = -1f
        for (slot in 0 until HOTBAR_SLOTS) {
            val stack = player.inventory.getItem(slot)
            val score = scoreSafeFood(stack) ?: continue
            if (score > bestScore) {
                bestScore = score
                bestSlot = slot
            }
        }
        return bestSlot
    }

    fun findSuffocatingBlock(player: LocalPlayer, level: ClientLevel): BlockPos? {
        val eyePos = BlockPos.containing(player.x, player.eyeY, player.z)
        if (isBreakableSuffocator(level, eyePos)) return eyePos
        val box = player.boundingBox
        val minY = (player.eyeY - EYE_AABB_HALF_HEIGHT).coerceAtLeast(box.minY)
        val maxY = (player.eyeY + EYE_AABB_HALF_HEIGHT).coerceAtMost(box.maxY)
        val minPos = BlockPos.containing(box.minX - AABB_EPS, minY, box.minZ - AABB_EPS)
        val maxPos = BlockPos.containing(box.maxX + AABB_EPS, maxY, box.maxZ + AABB_EPS)
        findClosestBreakable(
            level = level,
            player = player,
            minPos = minPos,
            maxPos = maxPos,
            predicate = ::isBreakableSuffocator,
        )?.let { return it }
        val feetMin = BlockPos.containing(box.minX - AABB_EPS, box.minY, box.minZ - AABB_EPS)
        val feetMax = BlockPos.containing(box.maxX + AABB_EPS, box.minY + 0.5, box.maxZ + AABB_EPS)
        return findClosestBreakable(
            level = level,
            player = player,
            minPos = feetMin,
            maxPos = feetMax,
        ) { lvl, pos ->
            lvl.getBlockState(pos).`is`(Blocks.POWDER_SNOW)
        }
    }

    fun findNearestDryShore(player: LocalPlayer, level: ClientLevel): BlockPos? {
        val origin = player.blockPosition()
        val min = origin.offset(-SHORE_SCAN_RADIUS, -1, -SHORE_SCAN_RADIUS)
        val max = origin.offset(SHORE_SCAN_RADIUS, 2, SHORE_SCAN_RADIUS)
        var best: BlockPos? = null
        var bestDistSq = Double.POSITIVE_INFINITY
        for (candidate in BlockPos.betweenClosed(min, max)) {
            if (!isDryStandableShore(level, candidate)) continue
            val dSq = candidate.distToCenterSqr(player.x, player.y, player.z)
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                best = candidate.immutable()
            }
        }
        return best
    }

    fun isUseItemDetail(detail: SurvivalActionDetail): Boolean =
        detail == SurvivalActionDetail.DRINK_FIRE_RES ||
            detail == SurvivalActionDetail.EAT_GOLDEN_APPLE ||
            detail == SurvivalActionDetail.EAT_FOOD

    fun usesHotbarSlot(detail: SurvivalActionDetail): Boolean =
        isUseItemDetail(detail) || detail == SurvivalActionDetail.DIG_SUFFOCATE

    fun isTungstenDirectiveAction(action: SurvivalAction): Boolean =
        action == SurvivalAction.LAVA_ESCAPE ||
            action == SurvivalAction.BLAST_RETREAT ||
            action == SurvivalAction.DROWN_SURFACE

    fun menuSlot(invIndex: Int): Int = if (invIndex < HOTBAR_SLOTS) invIndex + HOTBAR_MENU_OFFSET else invIndex

    fun wrapDegrees(deg: Float): Float {
        var wrapped = deg % FULL_CIRCLE_DEG
        if (wrapped >= HALF_CIRCLE_DEG) wrapped -= FULL_CIRCLE_DEG
        if (wrapped < -HALF_CIRCLE_DEG) wrapped += FULL_CIRCLE_DEG
        return wrapped
    }

    private fun scoreSafeFood(stack: ItemStack): Float? {
        if (stack.isEmpty) return null
        val item = stack.item
        if (item in UNSAFE_FOODS || item == Items.GOLDEN_APPLE || item == Items.ENCHANTED_GOLDEN_APPLE) return null
        val food = stack.foodComponent ?: return null
        return food.nutrition.toFloat() + food.saturation
    }

    private fun findClosestBreakable(
        level: ClientLevel,
        player: LocalPlayer,
        minPos: BlockPos,
        maxPos: BlockPos,
        predicate: (ClientLevel, BlockPos) -> Boolean,
    ): BlockPos? {
        var best: BlockPos? = null
        var bestDistSq = Double.POSITIVE_INFINITY
        for (candidate in BlockPos.betweenClosed(minPos, maxPos)) {
            if (!predicate(level, candidate)) continue
            val dSq = candidate.distToCenterSqr(player.x, player.eyeY, player.z)
            if (dSq < bestDistSq) {
                bestDistSq = dSq
                best = candidate.immutable()
            }
        }
        return best
    }

    private fun isBreakableSuffocator(level: ClientLevel, pos: BlockPos): Boolean {
        val state = level.getBlockState(pos)
        if (state.isAir) return false
        if (state.getDestroySpeed(level, pos) < 0f) return false
        return state.`is`(Blocks.POWDER_SNOW) || state.isSuffocating(level, pos)
    }

    private fun isDryStandableShore(level: ClientLevel, pos: BlockPos): Boolean {
        val floorPos = pos.below()
        val floorState = level.getBlockState(floorPos)
        if (floorState.getCollisionShape(level, floorPos).isEmpty || isShoreHazard(floorState)) return false
        val feetState = level.getBlockState(pos)
        val headState = level.getBlockState(pos.above())
        val feetSafe = feetState.getCollisionShape(level, pos).isEmpty && !isShoreHazard(feetState)
        val headSafe = headState.getCollisionShape(level, pos.above()).isEmpty && !isShoreHazard(headState)
        return feetSafe && headSafe
    }

    private fun isShoreHazard(state: BlockState): Boolean =
        state.fluidState.`is`(FluidTags.LAVA) ||
            state.`is`(BlockTags.FIRE) ||
            state.block in SHORE_HAZARD_BLOCKS
}
