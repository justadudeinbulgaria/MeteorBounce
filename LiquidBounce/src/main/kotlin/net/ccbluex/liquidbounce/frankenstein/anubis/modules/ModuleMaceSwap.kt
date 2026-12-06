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
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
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
import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.ccbluex.liquidbounce.utils.item.getAttributeValue
import net.ccbluex.liquidbounce.utils.item.getEnchantment
import net.ccbluex.liquidbounce.utils.kotlin.EventPriorityConvention
import net.ccbluex.liquidbounce.utils.raytracing.findEntityInCrosshair
import net.ccbluex.liquidbounce.utils.raytracing.hasLineOfSight
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.multiplayer.MultiPlayerGameMode
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.MaceItem
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.phys.Vec3

private const val MACE_REACH_MARGIN = 0.35
private const val MACE_BREACH_GAIN = 1.15f
private const val MACE_RIGHT_CLICK_DELAY_TICKS = 2
private const val MACE_CHARGE_READY_THRESHOLD = 0.9f
private const val MACE_ARMOR_DIVISOR = 25.0f
private const val MACE_BREACH_ARMOR_PENETRATION = 0.15f

/**
 * Port of Anubis `MaceModule` — swaps to the highest-scoring hotbar mace during smash
 * hits (or Breach hits when enabled) while respecting unbroken shields, and optionally
 * assists falling smashes on `Direct` or `Delayed` timing.
 */
object ModuleMaceSwap : ClientModule(
    name = "MaceSwap",
    category = ModuleCategories.COMBAT,
    aliases = listOf("AnubisMace"),
), AnubisModule {

    enum class Pick(override val tag: String) : Tagged {
        DAMAGE("Damage"),
        WIND_BURST("WindBurst"),
    }

    enum class SmashTiming(override val tag: String) : Tagged {
        DELAYED("Delayed"),
        DIRECT("Direct"),
    }

    private val autoSwap by boolean("AutoSwap", true)
    private val pick by enumChoice("Pick", Pick.DAMAGE).visibleWhen { autoSwap }
    private val breachSwap by boolean("BreachSwap", false).visibleWhen { autoSwap }
    private val swapBack by boolean("SwapBack", true).visibleWhen { autoSwap || smashAssist }
    private val smashAssist by boolean("SmashAssist", false)
    private val smashTiming by enumChoice("SmashTiming", SmashTiming.DELAYED).visibleWhen { smashAssist }
    private val minFall by float("MinFall", 3.0f, 1.5f..30.0f).visibleWhen { smashAssist }
    private val mobs by boolean("Mobs", false).visibleWhen { smashAssist }

    private val slots = AnubisSlotReturn(holdTicks = 1)
    private var smashed = false
    private var pendingSmashAttack = false

    override fun onEnabled() {
        smashed = false
        pendingSmashAttack = false
        slots.reset()
    }

    override fun onDisabled() {
        smashed = false
        pendingSmashAttack = false
        slots.drop(mc.player, swapBack)
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        smashed = false
        pendingSmashAttack = false
        slots.reset()
    }

    // Run after ShieldBreaker so an axe break on the same hit is never overwritten by a mace swap.
    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent>(priority = EventPriorityConvention.READ_FINAL_STATE) { event ->
        if (event.isCancelled || !autoSwap) return@handler
        val currentPlayer = mc.player ?: return@handler
        val target = event.entity as? LivingEntity ?: return@handler
        if (target === currentPlayer || !target.isAlive) return@handler
        val skipShielded = shouldSkipAutoSwapForShield(
            isShieldBlocking = AnubisMeleeHelpers.isShieldBlocking(target, currentPlayer.position()),
            isShieldBroken = AnubisMeleeHelpers.isShieldBroken(target.id),
            holdingShieldBreaker = AnubisMeleeHelpers.disablesShield(currentPlayer.mainHandItem),
            fromSmashAssist = pendingSmashAttack,
        )
        if (skipShielded) return@handler

        val smash = MaceItem.canSmashAttack(currentPlayer)
        if (!smash && !breachSwap) return@handler

        val maceSlot = AnubisMeleeHelpers.bestMaceSlot(
            inventory = currentPlayer.inventory,
            pickWindBurst = pick == Pick.WIND_BURST,
            smash = smash,
            requireBreachWhenNotSmash = true,
        )
        if (maceSlot < 0) return@handler

        if (!smash) {
            val candidateDamage = estimatePostArmorDamage(currentPlayer, currentPlayer.inventory.getItem(maceSlot), target)
            val heldDamage = estimatePostArmorDamage(currentPlayer, currentPlayer.mainHandItem, target)
            if (candidateDamage < heldDamage * MACE_BREACH_GAIN) return@handler
        }

        if (slots.take(currentPlayer, maceSlot)) {
            mc.gameMode?.ensureHasSentCarriedItem()
            if (smash) {
                smashed = true
            }
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val currentPlayer = mc.player
        if (currentPlayer != null && shouldResetSmashLock(currentPlayer.onGround(), currentPlayer.deltaMovement.y)) {
            smashed = false
        }
        if (!ModuleAutoInvTotem.wantsHotbar) {
            slots.tick(currentPlayer, swapBack)
        }
        if (smashAssist) {
            trySmashAssist()
        }
    }

    fun shouldResetSmashLock(onGround: Boolean, verticalVelocity: Double): Boolean =
        onGround || verticalVelocity > 0.0

    fun shouldDeferSmashForShield(
        isShieldBlocking: Boolean,
        isShieldBroken: Boolean,
    ): Boolean = isShieldBlocking && !isShieldBroken

    fun shouldSkipAutoSwapForShield(
        isShieldBlocking: Boolean,
        isShieldBroken: Boolean,
        holdingShieldBreaker: Boolean,
        fromSmashAssist: Boolean,
    ): Boolean {
        if (!isShieldBlocking) return false
        if (!isShieldBroken) return true
        return !fromSmashAssist && holdingShieldBreaker
    }

    /**
     * Pure smash-assist trigger decision used by `SmashAssist` and unit tests.
     */
    fun shouldTriggerSmash(
        fallDistance: Double,
        minFall: Float,
        inReach: Boolean,
        timing: SmashTiming,
        verticalSpeed: Double,
        canHoldNextTick: Boolean = false,
        shouldDelayDirect: Boolean = false,
    ): Boolean {
        if (!inReach || verticalSpeed >= 0.0) return false
        if (fallDistance < minFall.toDouble() || fallDistance <= MaceItem.SMASH_ATTACK_FALL_THRESHOLD) return false
        if (!canHoldNextTick) return true
        return timing == SmashTiming.DIRECT && !shouldDelayDirect
    }

    private fun trySmashAssist() {
        if (ModuleAutoInvTotem.wantsHotbar || ModuleFreeCam.running || mc.gui.screen() != null) return
        val currentPlayer = mc.player ?: return
        val currentLevel = mc.level ?: return
        val gameMode = mc.gameMode ?: return
        if (!canPerformSmashTick(currentPlayer, gameMode)) return

        val hasMace = currentPlayer.mainHandItem.item is MaceItem ||
            (autoSwap && AnubisMeleeHelpers.bestMaceSlot(currentPlayer.inventory, pick == Pick.WIND_BURST, smash = true) >= 0)
        if (!hasMace) return

        val target = findSmashTarget(currentPlayer, mobs) ?: return
        if (tryBreakBlockingShield(currentPlayer, currentLevel, gameMode, target)) return

        val canHold = canHoldOneTick(currentPlayer, currentLevel, target)
        val chargeSoon = currentPlayer.getAttackStrengthScale(0.5f) <= MACE_CHARGE_READY_THRESHOLD &&
            currentPlayer.getAttackStrengthScale(1.5f) > MACE_CHARGE_READY_THRESHOLD
        val delayDirect = chargeSoon || target.hurtTime > 0 || currentPlayer.isSprinting

        val trigger = shouldTriggerSmash(
            fallDistance = currentPlayer.fallDistance,
            minFall = minFall,
            inReach = true,
            timing = smashTiming,
            verticalSpeed = currentPlayer.deltaMovement.y,
            canHoldNextTick = canHold,
            shouldDelayDirect = delayDirect,
        )
        if (!trigger) {
            if (currentPlayer.isSprinting) {
                currentPlayer.isSprinting = false
            }
            mc.missTime = maxOf(mc.missTime, 1)
            return
        }

        pendingSmashAttack = true
        try {
            gameMode.attack(currentPlayer, target)
        } finally {
            pendingSmashAttack = false
        }
        currentPlayer.swing(InteractionHand.MAIN_HAND)
        smashed = true
        mc.missTime = maxOf(mc.missTime, 1)
        mc.rightClickDelay = maxOf(mc.rightClickDelay, MACE_RIGHT_CLICK_DELAY_TICKS)
    }

    private fun canPerformSmashTick(currentPlayer: LocalPlayer, gameMode: MultiPlayerGameMode): Boolean {
        if (smashed || mc.missTime > 0 || gameMode.isDestroying) return false
        if (currentPlayer.isSpectator || currentPlayer.isDeadOrDying) return false
        if (currentPlayer.isUsingItem || currentPlayer.isHandsBusy) return false
        return MaceItem.canSmashAttack(currentPlayer) &&
            currentPlayer.deltaMovement.y < 0.0 &&
            currentPlayer.fallDistance >= minFall.toDouble()
    }

    private fun tryBreakBlockingShield(
        currentPlayer: LocalPlayer,
        currentLevel: ClientLevel,
        gameMode: MultiPlayerGameMode,
        target: LivingEntity,
    ): Boolean {
        val blocking = AnubisMeleeHelpers.isShieldBlocking(target, currentPlayer.position())
        val broken = AnubisMeleeHelpers.isShieldBroken(target.id)
        if (!shouldDeferSmashForShield(blocking, broken)) return false

        if (canHoldOneTick(currentPlayer, currentLevel, target) && (autoSwap || swapBack)) {
            val axeSlot = AnubisMeleeHelpers.bestAxeSlot(currentPlayer.inventory)
            if (axeSlot >= 0 && slots.take(currentPlayer, axeSlot)) {
                gameMode.ensureHasSentCarriedItem()
                gameMode.attack(currentPlayer, target)
                currentPlayer.swing(InteractionHand.MAIN_HAND)
                AnubisMeleeHelpers.noteShieldBroken(target.id)
                mc.missTime = maxOf(mc.missTime, 1)
            }
        }
        return true
    }
}

private fun findSmashTarget(currentPlayer: LocalPlayer, includeMobs: Boolean): LivingEntity? {
    val reach = currentPlayer.entityInteractionRange()
    val rotation = Rotation(currentPlayer.yRot, currentPlayer.xRot)
    val hit = currentPlayer.findEntityInCrosshair(reach, rotation) { entity ->
        isEligibleSmashTarget(currentPlayer, entity, includeMobs)
    } ?: return null

    val target = hit.entity as? LivingEntity ?: return null
    if (!hasLineOfSight(currentPlayer.eyePosition, hit.location, currentPlayer)) return null
    return target
}

private fun isEligibleSmashTarget(currentPlayer: LocalPlayer, entity: Entity, includeMobs: Boolean): Boolean {
    if (entity !is LivingEntity || entity === currentPlayer || entity is ArmorStand) return false
    if (!entity.isAlive || entity.isSpectator || AnubisMeleeHelpers.isFriend(entity)) return false
    return if (entity is Player) !entity.isCreative else includeMobs
}

private fun canHoldOneTick(currentPlayer: LocalPlayer, level: ClientLevel, target: LivingEntity): Boolean {
    val motion = currentPlayer.deltaMovement
    if (!level.noCollision(currentPlayer, currentPlayer.boundingBox.move(motion))) return false

    val reach = currentPlayer.entityInteractionRange() - MACE_REACH_MARGIN
    if (reach <= 0.0) return false

    val nextEye = currentPlayer.eyePosition.add(motion)
    val targetStep = Vec3(target.x - target.xo, target.y - target.yo, target.z - target.zo)
    val nextBox = target.boundingBox.move(targetStep).inflate(target.pickRadius.toDouble())
    if (nextBox.contains(nextEye)) return true

    val lookEnd = nextEye.add(currentPlayer.getViewVector(1.0f).scale(reach))
    val aim = nextBox.clip(nextEye, lookEnd)
    return aim.isPresent && hasLineOfSight(nextEye, aim.get(), currentPlayer)
}

private fun estimatePostArmorDamage(currentPlayer: LocalPlayer, stack: ItemStack, target: LivingEntity): Float {
    val charge = currentPlayer.getAttackStrengthScale(0.5f)
    val baseAttack = stack.getAttributeValue(Attributes.ATTACK_DAMAGE, EquipmentSlot.MAINHAND, 1.0)
    var damage = baseAttack.toFloat() * (0.2f + 0.8f * charge * charge)

    val sharpness = stack.getEnchantment(Enchantments.SHARPNESS)
    if (sharpness > 0) {
        damage += charge * (0.5f * sharpness + 0.5f)
    }

    val armor = target.armorValue.toFloat()
    val toughness = target.getAttributeValue(Attributes.ARMOR_TOUGHNESS).toFloat()
    val armorRatio = (armor - damage / (2.0f + toughness / 4.0f))
        .coerceIn(armor * 0.2f, 20.0f) / MACE_ARMOR_DIVISOR
    val breach = stack.getEnchantment(Enchantments.BREACH)
    val reduction = (armorRatio - MACE_BREACH_ARMOR_PENETRATION * breach).coerceIn(0.0f, 1.0f)
    return damage * (1.0f - reduction)
}
