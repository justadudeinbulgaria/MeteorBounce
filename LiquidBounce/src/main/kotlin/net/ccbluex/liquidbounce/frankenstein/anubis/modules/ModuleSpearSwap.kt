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
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleFreeCam
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisMeleeHelpers
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisSlotReturn
import net.ccbluex.liquidbounce.frankenstein.anubis.drop
import net.ccbluex.liquidbounce.frankenstein.anubis.take
import net.ccbluex.liquidbounce.frankenstein.anubis.tick
import net.ccbluex.liquidbounce.utils.aiming.RotationManager
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.input.InputBind
import net.ccbluex.liquidbounce.utils.item.getAttributeValue
import net.ccbluex.liquidbounce.utils.item.isSpear
import net.ccbluex.liquidbounce.utils.raytracing.hasLineOfSight
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.component.DataComponents
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.phys.EntityHitResult

private const val SPEAR_BUFFER_TICKS = 10
private const val SPEAR_POKE_RANGE = 4.4
private const val SPEAR_POKE_MARGIN = 0.125
private const val SPEAR_RIGHT_CLICK_DELAY_TICKS = 2
private const val TICKS_PER_SECOND = 20.0
private const val DEFAULT_BASE_ATTACK_SPEED = 4.0

/**
 * Port of Anubis `SpearLungeModule` — binds a key/mouse trigger to swap to a Lunge spear
 * and pierce-lunge, and optionally swaps to a hotbar spear (`ReachPoke`) when clicking an
 * enemy beyond standard sword reach.
 */
object ModuleSpearSwap : ClientModule(
    name = "SpearSwap",
    category = ModuleCategories.COMBAT,
    aliases = listOf("SpearLunge"),
), AnubisModule {

    private val lungeKey by bind("LungeKey")
    private val reachPoke by boolean("ReachPoke", false)
    private val switchBack by boolean("SwitchBack", true)

    private val slots = AnubisSlotReturn(holdTicks = 1)
    private var pendingLunge = false
    private var pendingTicks = 0

    override fun onEnabled() {
        clearPendingLunge()
        slots.reset()
    }

    override fun onDisabled() {
        clearPendingLunge()
        slots.drop(mc.player, switchBack)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        clearPendingLunge()
        slots.reset()
    }

    @Suppress("unused")
    private val keyboardHandler = handler<KeyboardKeyEvent> { event ->
        handleLungeInput(event.screen) { bind -> bind.matchesKeyPress(event) }
    }

    @Suppress("unused")
    private val mouseHandler = handler<MouseButtonEvent> { event ->
        handleLungeInput(event.screen) { bind -> bind.matchesMousePress(event) }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (!ModuleAutoInvTotem.wantsHotbar) {
            slots.tick(mc.player, switchBack)
        }

        val currentPlayer = mc.player
        val currentLevel = mc.level
        val gameMode = mc.gameMode
        if (currentPlayer == null || currentLevel == null || gameMode == null) {
            clearPendingLunge()
            return@handler
        }

        if (pendingLunge) {
            tryLunge(currentPlayer, currentLevel, gameMode)
        }

        if (reachPoke && mc.options.keyAttack.clickCount > 0) {
            tryReachPoke(currentPlayer, currentLevel, gameMode)
        }
    }

    fun isPastStandardReach(
        distance: Double,
        standardReach: Double,
        maxPokeRange: Double = SPEAR_POKE_RANGE,
    ): Boolean = distance > standardReach && distance <= maxPokeRange

    fun isSpearAttackReady(
        attackStrengthTicker: Int,
        spearAttackSpeed: Double,
        minAttackCharge: Float,
    ): Boolean {
        if (minAttackCharge <= 0.0f) return true
        if (!spearAttackSpeed.isFinite() || spearAttackSpeed <= 0.0) return false
        val delayTicks = (TICKS_PER_SECOND / spearAttackSpeed).toFloat()
        return (attackStrengthTicker.toFloat() / delayTicks) >= minAttackCharge
    }

    fun isSpearStackChargeReady(
        spear: ItemStack,
        attackStrengthTicker: Int,
        baseAttackSpeed: Double = DEFAULT_BASE_ATTACK_SPEED,
        speedMultiplier: Double = 1.0,
    ): Boolean {
        val minCharge = spear.getOrDefault(DataComponents.MINIMUM_ATTACK_CHARGE, 0.0f)
        val spearSpeed = spear.getAttributeValue(Attributes.ATTACK_SPEED, EquipmentSlot.MAINHAND, baseAttackSpeed) *
            speedMultiplier
        return isSpearAttackReady(attackStrengthTicker, spearSpeed, minCharge)
    }

    private fun handleLungeInput(eventScreen: Screen?, matches: (InputBind) -> Boolean) {
        if (eventScreen != null || mc.gui.screen() != null) return
        if (lungeKey.isUnbound || !matches(lungeKey)) return

        val currentPlayer = mc.player ?: return
        if (mc.level == null) return
        if (AnubisMeleeHelpers.bestSpearSlot(currentPlayer.inventory, preferLunge = true, requireLunge = true) < 0) {
            chat("No Lunge spear in your hotbar", this)
            return
        }
        pendingLunge = true
        pendingTicks = 0
    }

    private fun clearPendingLunge() {
        pendingLunge = false
        pendingTicks = 0
    }

    private fun tryLunge(currentPlayer: LocalPlayer, level: ClientLevel, gameMode: MultiPlayerGameMode) {
        if (++pendingTicks > SPEAR_BUFFER_TICKS) {
            clearPendingLunge()
            return
        }
        if (!canStab(currentPlayer, gameMode)) return
        if (currentPlayer.isInWater || currentPlayer.isFallFlying || currentPlayer.isPassenger) return
        if (!currentPlayer.foodData.hasEnoughFood() && !currentPlayer.abilities.instabuild) return

        val slot = AnubisMeleeHelpers.bestSpearSlot(currentPlayer.inventory, preferLunge = true, requireLunge = true)
        if (slot < 0) {
            clearPendingLunge()
            return
        }

        val spear = currentPlayer.inventory.getItem(slot)
        if (executeSpearStab(currentPlayer, level, gameMode, slot, spear)) {
            clearPendingLunge()
        }
    }

    private fun tryReachPoke(currentPlayer: LocalPlayer, level: ClientLevel, gameMode: MultiPlayerGameMode) {
        if (!canStab(currentPlayer, gameMode)) return
        if (currentPlayer.mainHandItem.isSpear || currentPlayer.mainHandItem.has(DataComponents.PIERCING_WEAPON)) return
        if (mc.hitResult is EntityHitResult) return

        val slot = AnubisMeleeHelpers.bestSpearSlot(currentPlayer.inventory, preferLunge = false, requireLunge = false)
        if (slot < 0) return

        val spear = currentPlayer.inventory.getItem(slot)
        if (!isSpearReady(currentPlayer, level, gameMode, spear) || !hasEnemyPastReach(currentPlayer, level)) return

        if (executeSpearStab(currentPlayer, level, gameMode, slot, spear)) {
            while (mc.options.keyAttack.consumeClick()) {
                // Consume the pending left-click so vanilla does not also swing/mine on the same tick.
            }
        }
    }

    private fun executeSpearStab(
        currentPlayer: LocalPlayer,
        level: ClientLevel,
        gameMode: MultiPlayerGameMode,
        slot: Int,
        spear: ItemStack,
    ): Boolean {
        if (!isSpearReady(currentPlayer, level, gameMode, spear)) return false
        val piercing = spear.get(DataComponents.PIERCING_WEAPON) ?: return false
        if (!slots.take(currentPlayer, slot)) return false

        gameMode.ensureHasSentCarriedItem()
        gameMode.piercingAttack(piercing)
        currentPlayer.swing(InteractionHand.MAIN_HAND)
        mc.missTime = maxOf(mc.missTime, 1)
        mc.rightClickDelay = maxOf(mc.rightClickDelay, SPEAR_RIGHT_CLICK_DELAY_TICKS)
        return true
    }
}

private fun canStab(currentPlayer: LocalPlayer, gameMode: MultiPlayerGameMode): Boolean {
    if (mc.gui.screen() != null || ModuleAutoInvTotem.wantsHotbar || ModuleFreeCam.running) return false
    if (mc.missTime > 0 || gameMode.isDestroying) return false
    if (currentPlayer.isSpectator || currentPlayer.isDeadOrDying) return false
    return !currentPlayer.isUsingItem && !currentPlayer.isHandsBusy
}

private fun isSpearReady(
    currentPlayer: LocalPlayer,
    level: ClientLevel,
    gameMode: MultiPlayerGameMode,
    spear: ItemStack,
): Boolean {
    if (gameMode.isSpectator || !spear.isItemEnabled(level.enabledFeatures())) return false
    val baseSpeed = currentPlayer.getAttributeBaseValue(Attributes.ATTACK_SPEED)
    val heldSpeed = currentPlayer.mainHandItem.getAttributeValue(Attributes.ATTACK_SPEED, EquipmentSlot.MAINHAND, baseSpeed)
    val speedMultiplier = if (heldSpeed > 0.0) {
        currentPlayer.getAttributeValue(Attributes.ATTACK_SPEED) / heldSpeed
    } else {
        1.0
    }
    return ModuleSpearSwap.isSpearStackChargeReady(
        spear = spear,
        attackStrengthTicker = currentPlayer.attackStrengthTicker,
        baseAttackSpeed = baseSpeed,
        speedMultiplier = speedMultiplier,
    )
}

private fun hasEnemyPastReach(currentPlayer: LocalPlayer, level: ClientLevel): Boolean {
    val look = RotationManager.currentRotation?.directionVector ?: currentPlayer.getViewVector(1.0f)
    val eye = currentPlayer.eyePosition
    val end = eye.add(look.scale(SPEAR_POKE_RANGE))
    val standardReach = currentPlayer.entityInteractionRange()
    val searchBox = currentPlayer.boundingBox.expandTowards(look.scale(SPEAR_POKE_RANGE)).inflate(1.0)

    for (entity in level.getEntities(currentPlayer, searchBox)) {
        if (!isPokeEnemy(currentPlayer, entity)) continue
        val hit = entity.boundingBox.inflate(SPEAR_POKE_MARGIN).clip(eye, end)
        if (hit.isEmpty) continue
        val hitPos = hit.get()
        if (ModuleSpearSwap.isPastStandardReach(eye.distanceTo(hitPos), standardReach) &&
            hasLineOfSight(eye, hitPos, currentPlayer)
        ) {
            return true
        }
    }
    return false
}

private fun isPokeEnemy(currentPlayer: LocalPlayer, entity: Entity): Boolean {
    if (entity !is LivingEntity || entity === currentPlayer || entity is ArmorStand) return false
    if (!entity.isAlive || entity.isSpectator || AnubisMeleeHelpers.isFriend(entity)) return false
    return entity !is Player || !entity.isCreative
}
