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

import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.utils.item.getAttributeValue
import net.ccbluex.liquidbounce.utils.item.isSpear
import net.minecraft.core.component.DataComponents
import net.minecraft.resources.ResourceKey
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.ai.attributes.Attributes
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.item.AxeItem
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.MaceItem
import net.minecraft.world.item.enchantment.Enchantment
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.acos
import kotlin.math.sqrt

/**
 * Pure melee, shield, mace, spear, and friend helpers ported from Anubis `MeleeAttacks`,
 * `ShieldBreakerModule`, `MaceModule`, and `SpearLungeModule`.
 */
object AnubisMeleeHelpers {

    private const val SHIELD_DISABLE_WINDOW_MS = 5_000L
    private const val DEFAULT_BLOCK_ANGLE_DEG = 90.0
    private const val HORIZONTAL_EPSILON_SQ = 1.0e-8

    private const val WEIGHT_WIND_BURST_PRIMARY = 100_000
    private const val WEIGHT_BREACH_NON_SMASH = 10_000
    private const val WEIGHT_DENSITY = 1_000
    private const val WEIGHT_BREACH = 400
    private const val WEIGHT_SHARPNESS = 100
    private const val WEIGHT_SMITE = 50
    private const val WEIGHT_SECONDARY = 10

    private val shieldBrokenUntilMs = ConcurrentHashMap<Int, Long>()

    /**
     * Returns true if [stack] can disable a raised shield (axe or `WEAPON` component with positive disable seconds).
     */
    fun disablesShield(stack: ItemStack): Boolean {
        if (stack.isEmpty) {
            return false
        }
        val weapon = stack.get(DataComponents.WEAPON)
        return (weapon != null && weapon.disableBlockingForSeconds() > 0f) || stack.item is AxeItem
    }

    /**
     * Returns true if [living] is actively blocking (or within [leadTicks] of block delay)
     * facing toward [attackerPos].
     */
    fun isShieldBlocking(living: LivingEntity, attackerPos: Vec3, leadTicks: Int = 0): Boolean {
        val activeBlocking = living.itemBlockingWith
        val candidate = activeBlocking ?: if (leadTicks > 0 && living.isUsingItem) living.useItem else null
        if (candidate == null || candidate.isEmpty) {
            return false
        }

        val blocks = candidate.get(DataComponents.BLOCKS_ATTACKS) ?: return false
        if (activeBlocking == null && living.ticksUsingItem + leadTicks < blocks.blockDelayTicks()) {
            return false
        }

        val dx = attackerPos.x - living.x
        val dz = attackerPos.z - living.z
        val horizSq = dx * dx + dz * dz
        if (horizSq < HORIZONTAL_EPSILON_SQ) {
            return true
        }

        val facing = living.calculateViewVector(0f, living.yHeadRot)
        val invLen = 1.0 / sqrt(horizSq)
        val dot = (dx * invLen) * facing.x + (dz * invLen) * facing.z
        val angleDeg = Math.toDegrees(acos(dot.coerceIn(-1.0, 1.0)))
        val reductions = blocks.damageReductions()
        if (reductions.isEmpty()) {
            return angleDeg <= DEFAULT_BLOCK_ANGLE_DEG
        }
        return reductions.any { angleDeg <= it.horizontalBlockingAngle().toDouble() }
    }

    fun noteShieldBroken(
        entityId: Int,
        nowMs: Long = System.currentTimeMillis(),
        durationMs: Long = SHIELD_DISABLE_WINDOW_MS,
    ) {
        shieldBrokenUntilMs[entityId] = nowMs + durationMs
    }

    fun isShieldBroken(entityId: Int, nowMs: Long = System.currentTimeMillis()): Boolean {
        val until = shieldBrokenUntilMs[entityId] ?: return false
        if (nowMs >= until) {
            shieldBrokenUntilMs.remove(entityId, until)
            return false
        }
        return true
    }

    fun clearShieldCooldowns() {
        shieldBrokenUntilMs.clear()
    }

    /**
     * Scores a mace for smash or breach-swap selection.
     *
     * - When `smash == false` (BreachSwap), `Breach` dominates so non-smash hits still punch through armor.
     * - When `smash == true && pickWindBurst == true`, `WindBurst` dominates with damage enchants as tiebreakers.
     * - When `smash == true && pickWindBurst == false` (Damage pick), `Density` > `Breach` > `Sharpness` > `Smite` > `WindBurst`.
     */
    fun scoreMace(
        densityLevel: Int,
        windBurstLevel: Int,
        breachLevel: Int,
        sharpnessLevel: Int,
        smiteLevel: Int,
        pickWindBurst: Boolean,
        smash: Boolean,
    ): Int {
        if (!smash) {
            return breachLevel * WEIGHT_BREACH_NON_SMASH +
                sharpnessLevel * WEIGHT_SHARPNESS +
                smiteLevel * WEIGHT_SMITE +
                densityLevel * WEIGHT_SECONDARY +
                windBurstLevel
        }

        val baseDamageScore = densityLevel * WEIGHT_DENSITY +
            breachLevel * WEIGHT_BREACH +
            sharpnessLevel * WEIGHT_SHARPNESS +
            smiteLevel * WEIGHT_SMITE

        return if (pickWindBurst) {
            windBurstLevel * WEIGHT_WIND_BURST_PRIMARY + baseDamageScore
        } else {
            baseDamageScore + windBurstLevel * WEIGHT_SECONDARY
        }
    }

    /**
     * Returns the best hotbar slot (`0..8`) containing an unbroken mace, or `-1` if none qualifies.
     */
    fun bestMaceSlot(
        inventory: Inventory,
        pickWindBurst: Boolean = false,
        smash: Boolean = true,
        requireBreachWhenNotSmash: Boolean = true,
    ): Int {
        var bestSlot = -1
        var bestScore = Int.MIN_VALUE
        val selected = inventory.selectedSlot

        for (slot in 0 until Inventory.SELECTION_SIZE) {
            val stack = inventory.getItem(slot)
            if (stack.item !is MaceItem || stack.nextDamageWillBreak()) {
                continue
            }

            val breachLevel = enchantmentLevel(stack, Enchantments.BREACH)
            if (!smash && requireBreachWhenNotSmash && breachLevel <= 0) {
                continue
            }

            val score = scoreMace(
                densityLevel = enchantmentLevel(stack, Enchantments.DENSITY),
                windBurstLevel = enchantmentLevel(stack, Enchantments.WIND_BURST),
                breachLevel = breachLevel,
                sharpnessLevel = enchantmentLevel(stack, Enchantments.SHARPNESS),
                smiteLevel = enchantmentLevel(stack, Enchantments.SMITE),
                pickWindBurst = pickWindBurst,
                smash = smash,
            )

            if (score > bestScore || (score == bestScore && slot == selected)) {
                bestScore = score
                bestSlot = slot
            }
        }
        return bestSlot
    }

    /**
     * Returns the highest-damage unbroken shield-disabling axe slot in the hotbar (`0..8`), or `-1`.
     */
    fun bestAxeSlot(inventory: Inventory): Int {
        var bestSlot = -1
        var bestDamage = Double.NEGATIVE_INFINITY
        val selected = inventory.selectedSlot

        for (slot in 0 until Inventory.SELECTION_SIZE) {
            val stack = inventory.getItem(slot)
            if (!disablesShield(stack) || stack.nextDamageWillBreak()) {
                continue
            }

            val sharpness = enchantmentLevel(stack, Enchantments.SHARPNESS)
            val sharpBonus = if (sharpness > 0) 0.5 * sharpness + 0.5 else 0.0
            val damage = stack.getAttributeValue(Attributes.ATTACK_DAMAGE, EquipmentSlot.MAINHAND, 1.0) + sharpBonus

            if (damage > bestDamage || (damage == bestDamage && slot == selected)) {
                bestDamage = damage
                bestSlot = slot
            }
        }
        return bestSlot
    }

    /**
     * Returns the best unbroken spear slot in the hotbar (`0..8`), or `-1`.
     *
     * When [preferLunge] is true, picks the highest `Lunge` level (requiring `> 0` if [requireLunge] is set).
     * When [preferLunge] is false (e.g. ReachPoke), picks the lowest `Lunge` level so hunger isn't wasted.
     */
    fun bestSpearSlot(
        inventory: Inventory,
        preferLunge: Boolean = true,
        requireLunge: Boolean = false,
    ): Int {
        var bestSlot = -1
        var bestLevel = if (preferLunge) -1 else Int.MAX_VALUE
        val selected = inventory.selectedSlot

        for (slot in 0 until Inventory.SELECTION_SIZE) {
            val stack = inventory.getItem(slot)
            val isSpearItem = stack.isSpear || stack.has(DataComponents.KINETIC_WEAPON)
            if (!isSpearItem || stack.nextDamageWillBreak()) {
                continue
            }

            val lungeLevel = enchantmentLevel(stack, Enchantments.LUNGE)
            if (preferLunge && requireLunge && lungeLevel <= 0) {
                continue
            }

            if (isBetterSpearCandidate(lungeLevel, bestLevel, preferLunge, bestSlot < 0, slot == selected)) {
                bestLevel = lungeLevel
                bestSlot = slot
            }
        }
        return bestSlot
    }

    fun isFriend(entity: Entity): Boolean = FriendManager.isFriend(entity)
}

private fun isBetterSpearCandidate(
    lungeLevel: Int,
    bestLevel: Int,
    preferLunge: Boolean,
    noBestYet: Boolean,
    isSelected: Boolean,
): Boolean {
    if (!preferLunge) {
        return noBestYet || lungeLevel < bestLevel
    }
    return lungeLevel > bestLevel || (lungeLevel > 0 && lungeLevel == bestLevel && isSelected)
}

private fun enchantmentLevel(stack: ItemStack, key: ResourceKey<Enchantment>): Int {
    for (entry in stack.enchantments.entrySet()) {
        if (entry.key.`is`(key)) {
            return entry.intValue
        }
    }
    return 0
}
