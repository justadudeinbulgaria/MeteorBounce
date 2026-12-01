/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * Ported from ThunderHack-Recode (https://github.com/Pan4ur/ThunderHack-Recode)
 */
@file:Suppress("CognitiveComplexMethod", "NestedBlockDepth", "LongMethod", "MaxLineLength")

package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderHoleUtility
import net.ccbluex.liquidbounce.frankenstein.thunder.ThunderModule
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket
import net.minecraft.world.InteractionHand
import net.minecraft.world.item.Items
import net.minecraft.world.level.Level
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3

object ModuleBlocker : ClientModule("Blocker", ModuleCategories.COMBAT), ThunderModule {

    private val antiCev by boolean("AntiCev", true)
    private val antiCiv by boolean("AntiCiv", true)
    private val onBreakPacket by boolean("OnBreakPacket", true)
    private val maxRange by float("MaxRange", 4.5f, 2.0f..6.0f, "m")

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (!onBreakPacket) return@handler
        val packet = event.packet
        if (packet !is ClientboundBlockDestructionPacket) return@handler

        // Packet events fire on the netty thread; placing blocks must happen on the game thread
        mc.execute { onBlockDestruction(packet) }
    }

    private fun onBlockDestruction(packet: ClientboundBlockDestructionPacket) {
        if (!running) return
        val player = mc.player ?: return
        val level = mc.level ?: return
        val gameMode = mc.gameMode ?: return

        // 1. Ignore own block breaking and ignore reset packets (progress < 0)
        if (packet.id == player.id) return
        if (packet.progress < 0) return

        val targetPos = packet.pos
        val feetPos = player.blockPosition()
        val headBlock = feetPos.above(2)

        var blockTarget: BlockPos? = null

        // Detect AntiCev (opponent mining player's ceiling)
        if (antiCev && targetPos == headBlock) {
            val reinforcePos = headBlock.above()
            if (ThunderHoleUtility.isReplaceable(level, reinforcePos)) {
                blockTarget = reinforcePos
            }
        }

        // Detect AntiCiv (opponent mining player's surround blocks)
        if (blockTarget == null && antiCiv) {
            val surround = ThunderHoleUtility.getSurroundPoses(player.position())
            if (targetPos in surround) {
                for (side in ThunderHoleUtility.VECTOR_PATTERN) {
                    val candidate = targetPos.offset(side)
                    if (candidate != feetPos && ThunderHoleUtility.isReplaceable(level, candidate)) {
                        if (player.distanceToSqr(candidate.x + 0.5, candidate.y + 0.5, candidate.z + 0.5) <= maxRange * maxRange) {
                            blockTarget = candidate
                            break
                        }
                    }
                }
            }
        }

        if (blockTarget != null) {
            // Find existing solid neighbor block to click against (NEVER click air)
            val supportHit = findSupportHitResult(level, blockTarget) ?: return

            var slot = -1
            for (i in 0..8) {
                val stack = player.inventory.getItem(i)
                if (stack.`is`(Items.OBSIDIAN) || stack.`is`(Items.CRYING_OBSIDIAN) || stack.`is`(Items.ENDER_CHEST)) {
                    slot = i
                    break
                }
            }

            // Silent switch: gameMode syncs the slot itself and SilentHotbar restores it next tick
            if (slot != -1 && SilentHotbar.selectSlotSilently(this, slot, 1)) {
                gameMode.useItemOn(player, InteractionHand.MAIN_HAND, supportHit)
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
}
