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
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderHoleUtility
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderModule
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.boss.enderdragon.EndCrystal
import net.minecraft.world.entity.player.Player
import net.minecraft.world.item.Item
import net.minecraft.world.item.Items
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.piston.PistonBaseBlock
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3

object ModulePistonAura : ClientModule("PistonAura", ModuleCategories.COMBAT), ThunderModule {

    private val targetRange by float("TargetRange", 10.0f, 1.0f..12.0f, "m")
    private val placeRange by float("PlaceRange", 4.5f, 1.0f..7.0f, "m")
    private val placeDelay by int("PlaceDelay", 1, 0..10, "ticks")

    private var delayTimer = 0
    private var pistonPushTimer = 0

    override fun onEnabled() {
        delayTimer = 0
        pistonPushTimer = 0
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player ?: return@handler
        val level = mc.level ?: return@handler
        val gameMode = mc.gameMode ?: return@handler
        val connection = mc.connection ?: return@handler

        if (delayTimer > 0) {
            delayTimer--
            return@handler
        }

        // 1. Detonate crystals pushed into target's position
        val target = findTarget(player) ?: return@handler
        val targetChest = target.blockPosition().above()

        // Only crystals that were actually pushed into the target. A crystal waiting in front of the
        // piston still overlaps this area (its box is 2 wide), so filter by block position.
        val pushedCrystals = level.getEntitiesOfClass(
            EndCrystal::class.java,
            AABB(targetChest).inflate(1.0)
        ) { it.blockPosition() == targetChest }
        for (crystal in pushedCrystals) {
            if (!crystal.isAlive) continue
            if (player.distanceToSqr(crystal) > (placeRange * placeRange)) continue

            connection.send(ServerboundAttackPacket(crystal.id))
            // swing() already sends the swing packet
            player.swing(InteractionHand.MAIN_HAND)
            delayTimer = placeDelay
            pistonPushTimer = 0
            return@handler
        }

        if (pistonPushTimer > 0) {
            pistonPushTimer--
            return@handler
        }

        val pistonSlot = findHotbarItem(Items.PISTON, Items.STICKY_PISTON)
        val crystalSlot = findHotbarItem(Items.END_CRYSTAL)
        val redstoneSlot = findHotbarItem(Items.REDSTONE_BLOCK, Items.REDSTONE_TORCH)

        if (pistonSlot == -1 || crystalSlot == -1 || redstoneSlot == -1) return@handler

        // 2. Find setup orientation around target
        for (dir in arrayOf(Direction.NORTH, Direction.SOUTH, Direction.EAST, Direction.WEST)) {
            val crystalPos = targetChest.relative(dir)
            val pistonPos = crystalPos.relative(dir)
            val redstonePos = pistonPos.relative(dir)
            val crystalBasePos = crystalPos.below()

            if (player.distanceToSqr(pistonPos.x + 0.5, pistonPos.y + 0.5, pistonPos.z + 0.5) > placeRange * placeRange) continue

            // End crystal base MUST be Obsidian or Bedrock
            val baseState = level.getBlockState(crystalBasePos)
            if (!baseState.`is`(Blocks.OBSIDIAN) && !baseState.`is`(Blocks.BEDROCK)) continue

            val pistonState = level.getBlockState(pistonPos)
            val isPistonPlaced = pistonState.`is`(Blocks.PISTON) || pistonState.`is`(Blocks.STICKY_PISTON)
            val isCrystalEntityPresent = level.getEntitiesOfClass(EndCrystal::class.java, AABB(crystalPos).inflate(0.5)).isNotEmpty()

            // Step 2A: Place piston facing towards crystal (opposite of dir)
            if (!isPistonPlaced && ThunderHoleUtility.isReplaceable(level, pistonPos)) {
                val supportHit = findSupportHitResult(level, pistonPos) ?: continue

                // Spoof rotation facing 'dir' so piston faces 'dir.opposite'
                val requiredYaw = dir.toYRot()
                connection.send(ServerboundMovePlayerPacket.Rot(requiredYaw, 0f, player.onGround(), player.horizontalCollision))

                if (!SilentHotbar.selectSlotSilently(this, pistonSlot, 1)) return@handler
                gameMode.useItemOn(player, InteractionHand.MAIN_HAND, supportHit)
                delayTimer = placeDelay
                return@handler
            }

            // Verify piston is facing correctly towards crystal
            if (isPistonPlaced) {
                val facing = pistonState.getValue(PistonBaseBlock.FACING)
                if (facing != dir.opposite) continue
            }

            // Step 2B: Place crystal on verified base
            if (isPistonPlaced && !isCrystalEntityPresent && level.isEmptyBlock(crystalPos)) {
                if (!SilentHotbar.selectSlotSilently(this, crystalSlot, 1)) return@handler
                val hit = BlockHitResult(
                    Vec3(crystalBasePos.x + 0.5, crystalBasePos.y + 1.0, crystalBasePos.z + 0.5),
                    Direction.UP,
                    crystalBasePos,
                    false
                )
                gameMode.useItemOn(player, InteractionHand.MAIN_HAND, hit)
                delayTimer = placeDelay
                return@handler
            }

            // Step 2C: Place redstone to power piston AFTER crystal is in position
            if (isPistonPlaced && isCrystalEntityPresent && ThunderHoleUtility.isReplaceable(level, redstonePos)) {
                val supportHit = findSupportHitResult(level, redstonePos) ?: continue
                if (!SilentHotbar.selectSlotSilently(this, redstoneSlot, 1)) return@handler
                gameMode.useItemOn(player, InteractionHand.MAIN_HAND, supportHit)
                delayTimer = placeDelay
                pistonPushTimer = 2 // Wait 2 ticks for piston extension
                return@handler
            }
        }
    }

    private fun findSupportHitResult(level: net.minecraft.world.level.Level, targetPos: BlockPos): BlockHitResult? {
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

    private fun findTarget(player: Player): Player? {
        val level = mc.level ?: return null
        var best: Player? = null
        var bestDistSq = (targetRange * targetRange).toDouble()

        for (p in level.players()) {
            if (p == player || p.isSpectator || !p.isAlive || FriendManager.isFriend(p)) continue
            val distSq = player.distanceToSqr(p)
            if (distSq < bestDistSq) {
                bestDistSq = distSq
                best = p
            }
        }
        return best
    }

    private fun findHotbarItem(vararg items: Item): Int {
        val player = mc.player ?: return -1
        for (i in 0..8) {
            val item = player.inventory.getItem(i).item
            if (item in items) return i
        }
        return -1
    }
}
