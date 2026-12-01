/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * Ported from ThunderHack-Recode (https://github.com/Pan4ur/ThunderHack-Recode)
 */
@file:Suppress("CognitiveComplexMethod", "NestedBlockDepth", "LongMethod", "MaxLineLength")

package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.misc.FriendManager
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderExplosionUtility
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderHoleUtility
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderModule
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.RespawnAnchorBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3

object ModuleAutoAnchor : ClientModule("AutoAnchor", ModuleCategories.COMBAT), ThunderModule {

    private val ak47 by boolean("AK-47", true)
    private val targetRange by float("TargetRange", 10.0f, 1.0f..15.0f, "m")
    private val placeRange by float("PlaceRange", 5.0f, 1.0f..6.0f, "m")
    private val minDamage by float("MinDamage", 6.0f, 1.0f..20.0f, "hp")
    private val maxSelfDamage by float("MaxSelfDamage", 8.0f, 0.0f..20.0f, "hp")
    private val predictTicks by int("PredictTicks", 3, 0..20, "ticks")
    private val selfPredictTicks by int("SelfPredictTicks", 2, 0..20, "ticks")
    private val useOptimizedCalc by boolean("UseOptimizedCalc", true)
    private val placeDelay by int("PlaceDelay", 0, 0..10, "ticks")
    private val explodeDelay by int("ExplodeDelay", 0, 0..10, "ticks")

    private var placeDelayCounter = 0
    private var explodeDelayCounter = 0

    override fun onEnabled() {
        placeDelayCounter = 0
        explodeDelayCounter = 0
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player ?: return@handler
        val level = mc.level ?: return@handler
        val gameMode = mc.gameMode ?: return@handler
        val connection = mc.connection ?: return@handler

        if (level.dimension() == Level.NETHER) return@handler

        if (placeDelayCounter > 0) placeDelayCounter--
        if (explodeDelayCounter > 0) explodeDelayCounter--

        val glowstoneSlot = findGlowstoneSlot(player)
        val anchorSlot = findHotbarItem(Items.RESPAWN_ANCHOR)

        // Offhand glowstone check: if offhand holds glowstone, right click will recharge instead of detonate!
        val offhandHasGlowstone = player.offhandItem.`is`(Items.GLOWSTONE)

        val target = findBestTarget(player) ?: return@handler
        val bestPlacement = findBestAnchorPos(player, target) ?: return@handler

        val currentBlock = level.getBlockState(bestPlacement)
        val isAnchor = currentBlock.`is`(Blocks.RESPAWN_ANCHOR)

        if (isAnchor) {
            val charges = currentBlock.getValue(RespawnAnchorBlock.CHARGE)
            val topSurfaceHit = BlockHitResult(
                Vec3(bestPlacement.x + 0.5, bestPlacement.y + 1.0, bestPlacement.z + 0.5),
                Direction.UP,
                bestPlacement,
                false
            )

            if (charges == 0 && glowstoneSlot != -1) {
                // Charge anchor
                switchSlot(glowstoneSlot)
                gameMode.useItemOn(player, InteractionHand.MAIN_HAND, topSurfaceHit)

                if (ak47 && !offhandHasGlowstone) {
                    val detonateSlot = findDetonationSlot(player)
                    if (detonateSlot != -1) {
                        switchSlot(detonateSlot)
                        gameMode.useItemOn(player, InteractionHand.MAIN_HAND, topSurfaceHit)
                    }
                }
            } else if (charges > 0 && explodeDelayCounter <= 0 && !offhandHasGlowstone) {
                // Detonate charged anchor
                val detonateSlot = findDetonationSlot(player)
                if (detonateSlot != -1) {
                    switchSlot(detonateSlot)
                    gameMode.useItemOn(player, InteractionHand.MAIN_HAND, topSurfaceHit)
                    explodeDelayCounter = explodeDelay
                }
            }
        } else if (placeDelayCounter <= 0 && anchorSlot != -1 && glowstoneSlot != -1 && hasEnoughGlowstone(player, glowstoneSlot)) {
            // Place new anchor against a valid support block
            val supportHit = findSupportHitResult(level, bestPlacement) ?: return@handler

            switchSlot(anchorSlot)
            gameMode.useItemOn(player, InteractionHand.MAIN_HAND, supportHit)
            placeDelayCounter = placeDelay

            if (ak47 && !offhandHasGlowstone) {
                val anchorTopHit = BlockHitResult(
                    Vec3(bestPlacement.x + 0.5, bestPlacement.y + 1.0, bestPlacement.z + 0.5),
                    Direction.UP,
                    bestPlacement,
                    false
                )
                // Charge with glowstone
                switchSlot(glowstoneSlot)
                gameMode.useItemOn(player, InteractionHand.MAIN_HAND, anchorTopHit)

                // Detonate with non-glowstone (Anchor is valid!)
                val detonateSlot = findDetonationSlot(player)
                if (detonateSlot != -1) {
                    switchSlot(detonateSlot)
                    gameMode.useItemOn(player, InteractionHand.MAIN_HAND, anchorTopHit)
                }
            }
        }
    }

    private fun findSupportHitResult(level: Level, targetPos: BlockPos): BlockHitResult? {
        for (side in Direction.entries) {
            val neighbor = targetPos.relative(side)
            val state = level.getBlockState(neighbor)
            if (state.isSolidRender() && !state.canBeReplaced()) {
                val hitVec = Vec3(
                    neighbor.x + 0.5 + side.opposite.stepX * 0.5,
                    neighbor.y + 0.5 + side.opposite.stepY * 0.5,
                    neighbor.z + 0.5 + side.opposite.stepZ * 0.5
                )
                return BlockHitResult(hitVec, side.opposite, neighbor, false)
            }
        }
        return null
    }

    private fun hasEnoughGlowstone(player: Player, slot: Int): Boolean {
        return player.inventory.getItem(slot).count >= 1
    }

    private fun findGlowstoneSlot(player: Player): Int {
        for (i in 0..8) {
            if (player.inventory.getItem(i).`is`(Items.GLOWSTONE)) return i
        }
        return -1
    }

    /**
     * In Minecraft, any item other than Glowstone (including Respawn Anchors and empty hands)
     * detonates a charged Respawn Anchor!
     */
    private fun findDetonationSlot(player: Player): Int {
        for (i in 0..8) {
            if (!player.inventory.getItem(i).`is`(Items.GLOWSTONE)) {
                return i
            }
        }
        return -1
    }

    private fun findHotbarItem(item: net.minecraft.world.item.Item): Int {
        val player = mc.player ?: return -1
        for (i in 0..8) {
            if (player.inventory.getItem(i).`is`(item)) return i
        }
        return -1
    }

    private fun findBestTarget(player: Player): Player? {
        val level = mc.level ?: return null
        var bestPlayer: Player? = null
        var bestDistSq = (targetRange * targetRange).toDouble()

        for (p in level.players()) {
            if (p == player || p.isSpectator || !p.isAlive || FriendManager.isFriend(p)) continue
            val distSq = player.distanceToSqr(p)
            if (distSq < bestDistSq) {
                bestDistSq = distSq
                bestPlayer = p
            }
        }
        return bestPlayer
    }

    private fun findBestAnchorPos(player: Player, target: Player): BlockPos? {
        val level = mc.level ?: return null
        val targetPos = target.blockPosition()
        val range = placeRange.toInt().coerceAtMost(6)

        var bestPos: BlockPos? = null
        var bestDamage = Float.NEGATIVE_INFINITY

        for (x in -range..range) {
            for (y in -2..3) {
                for (z in -range..range) {
                    val pos = targetPos.offset(x, y, z)
                    val center = Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)

                    if (player.distanceToSqr(center) > (placeRange * placeRange)) continue

                    val state = level.getBlockState(pos)
                    val isAnchor = state.`is`(Blocks.RESPAWN_ANCHOR)
                    val isAirOrReplaceable = ThunderHoleUtility.isReplaceable(level, pos)

                    if (!isAnchor && !isAirOrReplaceable) continue
                    if (!isAnchor && findSupportHitResult(level, pos) == null) continue
                    // A new anchor can't be placed where an entity (usually the target itself) stands
                    if (!isAnchor && level.getEntities(null, AABB(pos)).isNotEmpty()) continue

                    val targetDmg = ThunderExplosionUtility.calculateDamage(
                        center, target, power = 5f,
                        predictTicks = predictTicks,
                        optimized = useOptimizedCalc
                    )
                    if (targetDmg < minDamage) continue

                    val selfDmg = ThunderExplosionUtility.calculateDamage(
                        center, player, power = 5f,
                        predictTicks = selfPredictTicks,
                        optimized = useOptimizedCalc
                    )
                    if (selfDmg > maxSelfDamage || ThunderExplosionUtility.wouldKill(player, selfDmg)) continue

                    val score = targetDmg - selfDmg
                    if (score > bestDamage) {
                        bestDamage = score
                        bestPos = pos
                    }
                }
            }
        }
        return bestPos
    }

    /**
     * Silent switch: gameMode syncs the slot on use and SilentHotbar restores the real slot next tick,
     * so several switches within one tick only cost one packet each.
     */
    private fun switchSlot(slot: Int) {
        SilentHotbar.selectSlotSilently(this, slot, 1)
    }
}
