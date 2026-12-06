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

import dev.babbaj.pathfinder.NetherPathfinder
import net.minecraft.core.BlockPos

/** A route from the native search: cells (y from the dimension's lowest block), and whether it reaches the goal */
data class RouteResult(val cells: List<BlockPos>, val finished: Boolean)

/**
 * The native elytra pathfinder for MeteorBounce's own pilot, through the `dev.babbaj.pathfinder`
 * bindings Baritone also uses. Coordinates are blocks with y counted from the dimension's lowest block.
 */
internal object ElytraNative {

    /** Chunk memory: 24 two-byte "entirely solid" markers, then 24 section bitmaps */
    const val CHUNK_BYTES = 48L + 24 * SectionBits.BYTES
    const val SECTIONS = 24

    val available: Boolean
        get() = runCatching {
            NetherPathfinder.isThisSystemSupported() && NetherPathfinder.hasPathFindEx() && NetherPathfinder.hasLockedWrites()
        }.getOrDefault(false)

    fun newContext(maxHeight: Int, dimension: Int = NetherPathfinder.DIMENSION_NETHER): Long =
        NetherPathfinder.newContext(0, null, dimension, maxHeight, false)

    fun free(ctx: Long) = NetherPathfinder.freeContext(ctx)

    /** Makes a running search on [ctx] stop soon */
    fun cancel(ctx: Long) {
        NetherPathfinder.cancel(ctx)
    }

    /** Publishes [chunk] whole at chunk (x, z) in [ctx], replacing any old one under the store's lock; false if refused */
    fun insertChunk(ctx: Long, x: Int, z: Int, chunk: ChunkBuffer): Boolean = NetherPathfinder.insertChunk(ctx, x, z, chunk.memory)

    /** One block under the store's lock; false when [ctx] has no chunk there */
    fun setBlock(ctx: Long, x: Int, y: Int, z: Int, solid: Boolean): Boolean = NetherPathfinder.setBlock(ctx, x, y, z, solid)

    fun cull(ctx: Long, chunkX: Int, chunkZ: Int, maxDistanceBlocks: Int) =
        NetherPathfinder.cullFarChunks(ctx, chunkX, chunkZ, maxDistanceBlocks)

    /** The straight line between the points passes through air only (unloaded chunks are solid) */
    fun visible(ctx: Long, from: V3, to: V3): Boolean =
        NetherPathfinder.isVisible(ctx, NetherPathfinder.CACHE_MISS_SOLID, from.x, from.y, from.z, to.x, to.y, to.z)

    /** Every segment from[i] → to[i] passes through air only */
    fun visibleAll(ctx: Long, from: List<V3>, to: List<V3>): Boolean {
        require(from.size == to.size)
        val src = DoubleArray(from.size * 3)
        val dst = DoubleArray(to.size * 3)
        from.forEachIndexed { i, p -> src[i * 3] = p.x; src[i * 3 + 1] = p.y; src[i * 3 + 2] = p.z }
        to.forEachIndexed { i, p -> dst[i * 3] = p.x; dst[i * 3 + 1] = p.y; dst[i * 3 + 2] = p.z }
        return NetherPathfinder.isVisibleMulti(ctx, NetherPathfinder.CACHE_MISS_SOLID, from.size, src, dst, false) == -1
    }

    /** A route with [margin] blocks of clearance, [zones] (9 doubles each) and cells below [lowY] costing [lowFactor] */
    @Suppress("LongParameterList")
    fun pathFind(
        ctx: Long, from: BlockPos, to: BlockPos, margin: Int, timeoutMs: Int, zones: DoubleArray, lowY: Int, lowFactor: Double,
    ): RouteResult? {
        val segment = NetherPathfinder.pathFindEx(ctx, from.x, from.y, from.z, to.x, to.y, to.z, margin, timeoutMs, zones, lowY, lowFactor)
            ?: return null
        return RouteResult(segment.packed.map(::unpack), segment.finished)
    }

    /** Baritone's BetterBlockPos.serializeToLong, reversed */
    private fun unpack(v: Long) = BlockPos((v shr 38).toInt(), ((v shl 26) shr 52).toInt(), ((v shl 38) shr 38).toInt())
}
