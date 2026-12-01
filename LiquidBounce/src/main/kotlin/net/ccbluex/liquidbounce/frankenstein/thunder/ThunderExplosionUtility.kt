/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * Ported from ThunderHack-Recode (https://github.com/Pan4ur/ThunderHack-Recode)
 */
@file:Suppress("CognitiveComplexMethod", "NestedBlockDepth", "LongMethod", "MaxLineLength")

package net.ccbluex.liquidbounce.frankenstein.thunder

import net.ccbluex.liquidbounce.utils.entity.getEffectiveDamage
import net.ccbluex.liquidbounce.utils.item.getEnchantment
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.damagesource.CombatRules
import net.minecraft.world.damagesource.DamageSource
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.enchantment.Enchantments
import net.minecraft.world.level.ClipContext
import net.minecraft.world.level.Level
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * High-performance explosion damage and exposure calculator ported from ThunderHack-Recode.
 *
 * Replaces vanilla Minecraft's dense 3D volume exposure check (~100 rays)
 * with an optimized 8-corner lerp box sampling algorithm (~8 rays),
 * providing up to a 12x reduction in raycast evaluation time during crystal and anchor combat.
 * Accurate to Minecraft 1.21.4 mechanics including client-side enchantment EPF compensation.
 */
object ThunderExplosionUtility {

    /**
     * ThunderHack 8-corner fast exposure calculation with 5% inward inset to prevent flush collider clipping.
     */
    fun getFastExposure(
        source: Vec3,
        box: AABB,
        level: Level,
        ignoreTerrain: Boolean = false,
        target: LivingEntity? = null
    ): Float {
        var miss = 0
        var total = 0
        val collisionContext = target?.let { CollisionContext.of(it) } ?: CollisionContext.empty()

        // Inset corners by 5% to avoid starting rays flush against touching floor or wall blocks
        val minX = box.minX + (box.maxX - box.minX) * 0.05
        val maxX = box.maxX - (box.maxX - box.minX) * 0.05
        val minY = box.minY + (box.maxY - box.minY) * 0.05
        val maxY = box.maxY - (box.maxY - box.minY) * 0.05
        val minZ = box.minZ + (box.maxZ - box.minZ) * 0.05
        val maxZ = box.maxZ - (box.maxZ - box.minZ) * 0.05

        for (k in 0..1) {
            val x = if (k == 0) minX else maxX
            for (l in 0..1) {
                val y = if (l == 0) minY else maxY
                for (m in 0..1) {
                    val z = if (m == 0) minZ else maxZ
                    val sample = Vec3(x, y, z)
                    val clip = ClipContext(
                        sample,
                        source,
                        ClipContext.Block.COLLIDER,
                        ClipContext.Fluid.NONE,
                        collisionContext
                    )
                    val hit = level.clip(clip)
                    if (hit.type == HitResult.Type.MISS) {
                        miss++
                    } else if (ignoreTerrain) {
                        val hitBlock = level.getBlockState(hit.blockPos).block
                        if (hitBlock.explosionResistance < 100f) {
                            miss++
                        }
                    }
                    total++
                }
            }
        }
        return if (total == 0) 0f else miss.toFloat() / total.toFloat()
    }

    /**
     * Whether [damage] would kill [player], keeping half a heart of margin for prediction error.
     */
    fun wouldKill(player: LivingEntity, damage: Float) =
        damage >= player.health + player.absorptionAmount - 0.5f

    /**
     * Calculates anchor or crystal damage against a target entity using ThunderHack's fast exposure.
     *
     * @param source The explosion center (crystal or anchor position)
     * @param target The target entity
     * @param power Explosion power (6.0 for End Crystal, 5.0 for Respawn Anchor)
     * @param predictTicks Extrapolation ticks for target movement prediction
     * @param optimized Whether to use ThunderHack 8-corner exposure
     * @param ignoreTerrain Whether terrain with blast resistance < 100 is ignored
     */
    fun calculateDamage(
        source: Vec3,
        target: LivingEntity,
        power: Float = 6f,
        predictTicks: Int = 0,
        optimized: Boolean = true,
        ignoreTerrain: Boolean = false
    ): Float {
        if (power <= 0f) return 0f
        val explosionRange = power * 2f

        val predictedPos = if (predictTicks > 0 && target is Player) {
            ThunderPredictUtility.predictPositionCached(target, predictTicks)
        } else {
            target.position()
        }

        val distanceSq = predictedPos.distanceToSqr(source)
        if (distanceSq > explosionRange * explosionRange) return 0f

        val targetBox = if (predictTicks > 0 && target is Player) {
            val delta = predictedPos.subtract(target.position())
            target.boundingBox.move(delta)
        } else {
            target.boundingBox
        }

        val exposure = getFastExposure(source, targetBox, target.level(), ignoreTerrain, target)

        val distance = sqrt(distanceSq)
        val distanceDecay = (1.0 - (distance / explosionRange.toDouble())).coerceIn(0.0, 1.0)
        val pre1 = exposure.toDouble() * distanceDecay
        val preprocessedDamage = (pre1 * pre1 + pre1) / 2.0 * 7.0 * explosionRange.toDouble() + 1.0
        if (preprocessedDamage <= 0.0) return 0f

        val damageSource = DamageSource(target.level().damageSources().explosion(null).typeHolder(), source)
        var damage = target.getEffectiveDamage(damageSource, preprocessedDamage.toFloat())

        // Fix client-side enchantment calculation:
        // LivingEntity.getDamageAfterMagicAbsorb skips EnchantmentHelper when level is ClientLevel.
        // Compensate Protection & Blast Protection EPF for accurate CPvP lethal damage threshold calculation.
        if (target.level() !is ServerLevel && damage > 0f) {
            var epf = 0
            val armorSlots = arrayOf(
                net.minecraft.world.entity.EquipmentSlot.HEAD,
                net.minecraft.world.entity.EquipmentSlot.CHEST,
                net.minecraft.world.entity.EquipmentSlot.LEGS,
                net.minecraft.world.entity.EquipmentSlot.FEET
            )
            for (slot in armorSlots) {
                val item = target.getItemBySlot(slot)
                if (item.isEmpty) continue
                val prot = item.getEnchantment(Enchantments.PROTECTION)
                val blastProt = item.getEnchantment(Enchantments.BLAST_PROTECTION)
                epf += prot * 1 + blastProt * 2
            }
            if (epf > 0) {
                val clampedEpf = min(20, epf).toFloat()
                damage = CombatRules.getDamageAfterMagicAbsorb(damage, clampedEpf)
            }
        }

        return max(0f, damage)
    }
}
