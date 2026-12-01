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

package net.ccbluex.liquidbounce.frankenstein.boat

import net.minecraft.core.BlockPos
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.hypot
import kotlin.math.roundToInt

class BoatWorldView(
    private val level: Level,
    private val referenceY: Int = 64
) : SurfaceQuery, DriftWorld {

    companion object {
        fun isHullObstacle(hasHullCollision: Boolean, isHullWater: Boolean, hasHeadCollision: Boolean): Boolean =
            (!isHullWater && hasHullCollision) || hasHeadCollision
    }

    override fun surfaceAt(x: Int, z: Int): BoatSurface {
        val atRef = surfaceAt(x, referenceY, z)
        if (atRef.isBoatable) return atRef
        if (!isWall(x, referenceY, z)) {
            for (drop in 1..2) {
                val lowerY = referenceY - drop
                val lowerSurf = surfaceAt(x, lowerY, z)
                if (lowerSurf.isBoatable && !isWall(x, lowerY, z)) {
                    return lowerSurf
                }
            }
        }
        return atRef
    }

    override fun passable(x: Int, z: Int): Boolean =
        !isWall(x, referenceY, z) && surfaceAt(x, z).isBoatable

    override fun surfaceAt(x: Int, y: Int, z: Int): BoatSurface {
        val pos = BlockPos(x, y, z)
        if (!level.hasChunk(x shr 4, z shr 4)) {
            return BoatSurface.LAND
        }
        val stateAtPos = level.getBlockState(pos)
        val fluidAtPos = stateAtPos.fluidState
        if (fluidAtPos.`is`(FluidTags.WATER)) {
            return if (fluidAtPos.isSource) BoatSurface.WATER_SOURCE else BoatSurface.WATER_FLOWING
        }

        if (stateAtPos.getCollisionShape(level, pos).isEmpty) {
            val below = BlockPos(x, y - 1, z)
            val stateBelow = level.getBlockState(below)
            classifyDirect(stateBelow)?.let { return it }
        } else {
            val direct = classifyDirect(stateAtPos)
            if (direct != null && direct.isIce) {
                val above = BlockPos(x, y + 1, z)
                if (level.getBlockState(above).getCollisionShape(level, above).isEmpty) {
                    return direct
                }
            }
        }
        return BoatSurface.LAND
    }

    private fun classifyDirect(state: BlockState): BoatSurface? {
        val block = state.block
        if (block === Blocks.BLUE_ICE) return BoatSurface.BLUE_ICE
        if (block === Blocks.ICE || block === Blocks.PACKED_ICE || block === Blocks.FROSTED_ICE) {
            return BoatSurface.ICE
        }
        val fluid = state.fluidState
        if (fluid.`is`(FluidTags.WATER)) {
            return if (fluid.isSource) BoatSurface.WATER_SOURCE else BoatSurface.WATER_FLOWING
        }
        return null
    }

    fun isWall(x: Int, y: Int, z: Int): Boolean {
        if (!level.hasChunk(x shr 4, z shr 4)) return true
        val pos = BlockPos(x, y, z)
        val state = level.getBlockState(pos)
        val isHullWater = state.fluidState.`is`(FluidTags.WATER)
        val hasHullCollision = !state.getCollisionShape(level, pos).isEmpty
        val headPos = BlockPos(x, y + 1, z)
        val headState = level.getBlockState(headPos)
        val hasHeadCollision = !headState.fluidState.`is`(FluidTags.WATER) &&
            !headState.getCollisionShape(level, headPos).isEmpty
        return isHullObstacle(hasHullCollision, isHullWater, hasHeadCollision)
    }

    override fun lowerWaterRun(
        startX: Int,
        startY: Int,
        startZ: Int,
        goalX: Int,
        goalZ: Int,
        maxBlocks: Int
    ): Int {
        if (maxBlocks <= 0) return 0
        val dx = (goalX - startX).toDouble()
        val dz = (goalZ - startZ).toDouble()
        val dist = hypot(dx, dz)
        val ux = if (dist > 1e-4) dx / dist else 1.0
        val uz = if (dist > 1e-4) dz / dist else 0.0
        var run = 0
        for (step in 0 until maxBlocks) {
            val bx = startX + (ux * step).roundToInt()
            val bz = startZ + (uz * step).roundToInt()
            val surf = surfaceAt(bx, startY, bz)
            if (surf == BoatSurface.WATER_SOURCE) {
                run++
            } else {
                break
            }
        }
        return run
    }
}
