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

package net.ccbluex.liquidbounce.frankenstein.baritone.accel

import baritone.api.BaritoneAPI
import baritone.api.utils.BlockOptionalMetaLookup
import baritone.cache.FasterWorldScanner
import net.minecraft.core.BlockPos

/**
 * Checks the native block scan against Baritone's own on the chunks around the player, and times
 * both. Behind the bridge API's debug route; runs on the game thread.
 */
object ScanComparison {

    data class Result(
        val block: String,
        val hits: Int,
        val identical: Boolean,
        val firstDifference: String?,
        val javaMillis: Double?,
        val nativeMillis: Double?
    )

    private const val BENCH_ROUNDS = 5

    fun run(block: String, radius: Int, bench: Boolean): Result {
        val lookup = BlockOptionalMetaLookup(block)
        val java = scan(lookup, radius, native = false)
        val native = scan(lookup, radius, native = true)
        val difference = firstDifference(java, native)

        if (!bench) return Result(block, java.size, difference == null, difference, null, null)
        // Alternate the order so neither side always pays for the other's garbage
        val nativeFirst = time { scan(lookup, radius, native = true) }
        val javaTime = time { scan(lookup, radius, native = false) }
        val nativeTime = (nativeFirst + time { scan(lookup, radius, native = true) }) / 2
        return Result(block, java.size, difference == null, difference, javaTime, nativeTime)
    }

    private fun scan(lookup: BlockOptionalMetaLookup, radius: Int, native: Boolean): List<BlockPos> {
        val ctx = BaritoneAPI.getProvider().primaryBaritone.playerContext
        NativeSectionScanner.forceJava = !native
        try {
            return FasterWorldScanner.INSTANCE.scanChunkRadius(ctx, lookup, -1, 0, radius)
        } finally {
            NativeSectionScanner.forceJava = false
        }
    }

    private fun firstDifference(java: List<BlockPos>, native: List<BlockPos>): String? {
        if (java.size != native.size) return "java found ${java.size}, native ${native.size}"
        val index = java.indices.firstOrNull { java[it] != native[it] } ?: return null
        return "position $index: java ${java[index]}, native ${native[index]}"
    }

    /** Mean milliseconds per full scan over [BENCH_ROUNDS] rounds, after one warm-up */
    private inline fun time(scan: () -> Unit): Double {
        scan()
        val start = System.nanoTime()
        repeat(BENCH_ROUNDS) { scan() }
        return (System.nanoTime() - start) / 1_000_000.0 / BENCH_ROUNDS
    }
}
