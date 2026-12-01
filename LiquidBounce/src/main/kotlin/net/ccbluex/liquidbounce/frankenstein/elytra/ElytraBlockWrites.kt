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
package net.ccbluex.liquidbounce.frankenstein.elytra

import it.unimi.dsi.fastutil.ints.IntArrayList
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState

/**
 * Block changes for the native elytra store, captured where they happen (the render thread, from a single block
 * update or a whole section update) and applied in order on the feed's writer through the locked set-block.
 * Heights outside the stored range are dropped; y is stored from the dimension's lowest block.
 */
internal class ElytraBlockWrites(private val minY: Int, private val maxHeight: Int) {

    /** x, y, z, solid (1 or 0) per write */
    private val writes = IntArrayList()

    val isEmpty: Boolean get() = writes.isEmpty

    /** Copies [pos] at once: section updates hand out one mutable position */
    fun add(pos: BlockPos, state: BlockState) {
        val y = pos.y - minY
        if (y < 0 || y >= maxHeight) return
        writes.add(pos.x)
        writes.add(y)
        writes.add(pos.z)
        writes.add(if (solid(state)) 1 else 0)
    }

    fun apply(ctx: Long) {
        for (i in 0 until writes.size step 4) {
            ElytraNative.setBlock(ctx, writes.getInt(i), writes.getInt(i + 1), writes.getInt(i + 2), writes.getInt(i + 3) != 0)
        }
    }

    companion object {
        /** Solid = anything but air and mushrooms (Baritone's rule) */
        fun solid(state: BlockState) = !state.isAir && !state.`is`(Blocks.RED_MUSHROOM) && !state.`is`(Blocks.BROWN_MUSHROOM)
    }
}
