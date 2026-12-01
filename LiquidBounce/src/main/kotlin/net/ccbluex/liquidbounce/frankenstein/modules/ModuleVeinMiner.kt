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
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.BlockAttackEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.inventory.Slots
import net.ccbluex.liquidbounce.utils.inventory.findBestToolToMineBlock
import net.ccbluex.liquidbounce.utils.inventory.findBlocksEndingWith
import net.ccbluex.liquidbounce.utils.raytracing.isFacingBlock
import net.ccbluex.liquidbounce.utils.client.SilentHotbar
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.world.InteractionHand
import net.minecraft.world.phys.Vec3

object ModuleVeinMiner : ClientModule("VeinMiner", ModuleCategories.WORLD) {

    private val range by float("Range", 4.5f, 1f..6f)
    private val maxVeinSize by int("MaxVeinSize", 64, 1..500)
    private val flat by boolean("Flat", false)
    private val checkLOS by boolean("CheckLOS", true)
    private val autoTool by boolean("AutoTool", true)
    private val targets by blocks("Targets", findBlocksEndingWith("_ore"))

    private val currentVein = LinkedHashSet<BlockPos>()
    private var currentBlock: BlockPos? = null

    override fun onDisabled() {
        currentVein.clear()
        currentBlock = null
        val gameMode = mc.gameMode
        if (gameMode != null && gameMode.isDestroying) {
            gameMode.stopDestroyBlock()
        }
    }

    @Suppress("unused")
    private val attackHandler = handler<BlockAttackEvent> { event ->
        val world = mc.level ?: return@handler
        val state = world.getBlockState(event.pos)
        if (state.block !in targets) return@handler

        // If clicking a new block outside current vein or current vein has no reachable blocks, re-initialize
        if (currentVein.isEmpty() || event.pos !in currentVein) {
            currentVein.clear()
            currentBlock = null
            buildVein(world, event.pos)
        }
    }

    @Suppress("unused")
    private val tick = tickHandler {
        val player = mc.player ?: return@tickHandler
        val world = mc.level ?: return@tickHandler
        val gameMode = mc.gameMode ?: return@tickHandler

        // Prune broken blocks or replaced blocks
        currentVein.removeIf { world.getBlockState(it).block !in targets }

        // Let user break blocks manually while holding attack key
        if (mc.options.keyAttack.isDown) {
            return@tickHandler
        }

        val eyes = player.eyePosition
        val rangeSq = range * range

        // Remove distant blocks to prevent queue deadlock
        currentVein.removeIf { it.distToCenterSqr(eyes) > (range + 3.0) * (range + 3.0) }

        if (currentVein.isEmpty()) {
            if (currentBlock != null && gameMode.isDestroying) {
                gameMode.stopDestroyBlock()
            }
            currentBlock = null
            return@tickHandler
        }

        // Stick to active block to preserve breaking progress
        var target = currentBlock
        val isTargetValid = target != null &&
                target in currentVein &&
                (!flat || target.y >= player.y) &&
                target.distToCenterSqr(eyes) <= rangeSq &&
                (!checkLOS || hasLineOfSight(player, eyes, target))

        if (!isTargetValid) {
            target = currentVein.asSequence()
                .filter { !flat || it.y >= player.y }
                .filter { it.distToCenterSqr(eyes) <= rangeSq }
                .filter { !checkLOS || hasLineOfSight(player, eyes, it) }
                .minByOrNull { it.distToCenterSqr(eyes) }
        }

        if (target == null) {
            if (gameMode.isDestroying) {
                gameMode.stopDestroyBlock()
            }
            currentBlock = null
            return@tickHandler
        }

        currentBlock = target

        // Face towards player (eyes - center)
        val side = getVisibleSide(eyes, target)

        // Automatically switch to best tool
        if (autoTool) {
            val state = world.getBlockState(target)
            val bestSlot = Slots.Hotbar.findBestToolToMineBlock(state)?.hotbarIndex
            // Renewed every tick while mining; SilentHotbar restores the original slot once the vein is done
            if (bestSlot != null) {
                SilentHotbar.selectSlotSilently(this, bestSlot, 1)
            }
        }

        if (player.isCreative) {
            if (gameMode.startDestroyBlock(target, side)) {
                player.swing(InteractionHand.MAIN_HAND)
            }
        } else {
            if (!gameMode.isDestroying || gameMode.destroyBlockPos != target) {
                gameMode.startDestroyBlock(target, side)
            }
            if (gameMode.continueDestroyBlock(target, side)) {
                player.swing(InteractionHand.MAIN_HAND)
            }
        }
    }

    private fun hasLineOfSight(player: net.minecraft.world.entity.Entity, eyes: Vec3, pos: BlockPos): Boolean {
        val world = mc.level ?: return false
        val hasExposedFace = Direction.entries.any { dir ->
            val adj = pos.relative(dir)
            world.getBlockState(adj).canBeReplaced()
        }
        if (!hasExposedFace) return false

        val center = Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5)
        return player.isFacingBlock(eyes, center, pos)
    }

    private fun getVisibleSide(eyes: Vec3, pos: BlockPos): Direction {
        return Direction.getApproximateNearest(
            eyes.x - (pos.x + 0.5),
            eyes.y - (pos.y + 0.5),
            eyes.z - (pos.z + 0.5)
        )
    }

    private fun buildVein(world: ClientLevel, origin: BlockPos) {
        val player = mc.player ?: return
        val targetBlock = world.getBlockState(origin).block
        if (targetBlock !in targets) return

        val queue = ArrayDeque<BlockPos>()
        val maxReachDistSq = (range + 3.0) * (range + 3.0)
        val eyes = player.eyePosition

        queue.add(origin)
        currentVein.add(origin)

        while (queue.isNotEmpty() && currentVein.size < maxVeinSize) {
            val current = queue.removeFirst()

            for (direction in Direction.entries) {
                if (currentVein.size >= maxVeinSize) break
                val neighbor = current.relative(direction)
                if (neighbor.distToCenterSqr(eyes) <= maxReachDistSq &&
                    !currentVein.contains(neighbor) &&
                    world.getBlockState(neighbor).block == targetBlock
                ) {
                    queue.add(neighbor)
                    currentVein.add(neighbor)
                }
            }
        }
    }
}
