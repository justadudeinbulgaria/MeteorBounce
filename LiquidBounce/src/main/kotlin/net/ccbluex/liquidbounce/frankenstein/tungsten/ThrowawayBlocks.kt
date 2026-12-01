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
package net.ccbluex.liquidbounce.frankenstein.tungsten

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.BlockItem
import net.minecraft.world.item.Item
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.level.block.EntityBlock
import net.minecraft.world.level.block.FallingBlock
import java.util.Locale

/**
 * Throwaway blocks for Tungsten placements, with the same rule as `AwarenessService.hasUsableThrowaway`: Baritone's
 * `acceptableThrowawayItems` when it is set, otherwise full-cube blocks that are neither containers nor falling blocks.
 */
internal object ThrowawayBlocks {

    /** Block ids (without `minecraft:`) from Baritone's `acceptableThrowawayItems`, or null when it is unset or empty */
    fun parseConfigured(setting: String?): Set<String>? = setting
        ?.split(',')
        ?.map { it.trim().removePrefix("minecraft:").lowercase(Locale.ENGLISH) }
        ?.filter { it.isNotEmpty() }
        ?.toSet()
        ?.takeIf { it.isNotEmpty() }

    fun isThrowaway(item: Item, configured: Set<String>?, level: BlockGetter): Boolean {
        val block = (item as? BlockItem)?.block ?: return false
        return if (configured != null) {
            BuiltInRegistries.BLOCK.getKey(block).path.lowercase(Locale.ENGLISH) in configured
        } else {
            block !is EntityBlock && block !is FallingBlock &&
                block.defaultBlockState().isCollisionShapeFullBlock(level, BlockPos.ZERO)
        }
    }

    /** Total number of throwaway blocks in [stacks] (item and stack size) */
    fun count(stacks: List<Pair<Item, Int>>, configured: Set<String>?, level: BlockGetter): Int =
        stacks.sumOf { (item, size) -> if (isThrowaway(item, configured, level)) size else 0 }
}
