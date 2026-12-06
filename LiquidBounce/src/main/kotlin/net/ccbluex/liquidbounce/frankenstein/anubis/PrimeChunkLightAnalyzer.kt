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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis

import kotlin.math.abs

/**
 * Pure below-Y=0 block-light and redstone anomaly analyzer ported from Anubis `PrimeChunkFinderModule`.
 *
 * Maintains an LRU cache of up to [maxTrackedChunks] chunk light snapshots and flags chunks
 * that experience unexpected block-light nibble mutations or active redstone updates below Y=0.
 */
class PrimeChunkLightAnalyzer(private val maxTrackedChunks: Int = 5_000) {

    data class LightAnomaly(
        val chunkKey: Long,
        val sectionY: Int,
        val localX: Int,
        val localY: Int,
        val localZ: Int,
        val oldLight: Int,
        val newLight: Int,
    )

    private val capacity = maxTrackedChunks.coerceAtLeast(1)
    private val chunkLight = object : LinkedHashMap<Long, MutableMap<Int, ByteArray>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, MutableMap<Int, ByteArray>>): Boolean {
            return size > capacity
        }
    }
    private val flagged = LinkedHashSet<Long>()
    private val redstoneNotifiedMs = HashMap<Long, Long>()
    private val ownChunks = HashSet<Long>()

    fun markOwnChunk(chunkKey: Long) {
        ownChunks.add(chunkKey)
    }

    /**
     * Records a baseline block-light nibble array (`2048` bytes) for [chunkKey] and [sectionY].
     *
     * Sections at or above Y=0 (`sectionY >= 0`) are ignored.
     */
    fun baselineSection(chunkKey: Long, sectionY: Int, nibbles: ByteArray) {
        if (sectionY >= 0 || nibbles.size != SECTION_BYTES) {
            return
        }
        val sections = chunkLight.getOrPut(chunkKey) { HashMap() }
        sections[sectionY] = nibbles.copyOf()
    }

    /**
     * Updates stored light nibbles for [chunkKey] and [sectionY], returning the strongest
     * nibble delta as a [LightAnomaly] if a below-Y=0 baseline changed on a non-own chunk.
     */
    fun onLightUpdate(
        chunkKey: Long,
        sectionY: Int,
        nibbles: ByteArray,
        @Suppress("UNUSED_PARAMETER") nowMs: Long,
    ): LightAnomaly? {
        if (sectionY >= 0 || nibbles.size != SECTION_BYTES) {
            return null
        }

        val sections = chunkLight[chunkKey]
        if (sections == null) {
            baselineSection(chunkKey, sectionY, nibbles)
            return null
        }

        val previous = sections[sectionY]
        sections[sectionY] = nibbles.copyOf()
        if (previous == null || chunkKey in ownChunks) {
            return null
        }

        val anomaly = findStrongestDelta(chunkKey, sectionY, previous, nibbles)
        if (anomaly != null) {
            flagChunk(chunkKey)
        }
        return anomaly
    }

    /**
     * Records a block update at [posY] for [chunkKey].
     *
     * Flags the chunk if `posY < 0 && isRedstoneBlock` (on a non-own chunk) and returns `true`
     * when a fresh notification should fire (respecting the 15-second per-chunk cooldown).
     */
    fun onRedstoneUpdate(
        chunkKey: Long,
        posY: Int,
        isRedstoneBlock: Boolean,
        nowMs: Long,
    ): Boolean {
        if (posY >= 0 || !isRedstoneBlock || chunkKey in ownChunks) {
            return false
        }

        flagChunk(chunkKey)
        val lastNotified = redstoneNotifiedMs[chunkKey]
        if (lastNotified == null || nowMs - lastNotified >= REDSTONE_COOLDOWN_MS) {
            redstoneNotifiedMs[chunkKey] = nowMs
            return true
        }
        return false
    }

    fun flaggedChunks(): Set<Long> = flagged.toSet()

    fun hasTrackedChunk(chunkKey: Long): Boolean = chunkKey in chunkLight

    fun reset() {
        chunkLight.clear()
        flagged.clear()
        redstoneNotifiedMs.clear()
        ownChunks.clear()
    }

    private fun flagChunk(chunkKey: Long) {
        flagged.remove(chunkKey)
        flagged.add(chunkKey)
        while (flagged.size > MAX_FLAGGED_CHUNKS) {
            val iterator = flagged.iterator()
            if (iterator.hasNext()) {
                iterator.next()
                iterator.remove()
            }
        }
    }

    private fun findStrongestDelta(
        chunkKey: Long,
        sectionY: Int,
        previous: ByteArray,
        current: ByteArray,
    ): LightAnomaly? {
        var bestIndex = -1
        var bestOld = 0
        var bestNew = 0
        var bestDiff = 0

        for (i in 0 until SECTION_BYTES) {
            val prevByte = previous[i].toInt() and 0xFF
            val currByte = current[i].toInt() and 0xFF
            val xor = prevByte xor currByte
            if (xor == 0) {
                continue
            }

            if ((xor and 0x0F) != 0) {
                val oldVal = prevByte and 0x0F
                val newVal = currByte and 0x0F
                val delta = abs(newVal - oldVal)
                if (delta > bestDiff) {
                    bestDiff = delta
                    bestIndex = i shl 1
                    bestOld = oldVal
                    bestNew = newVal
                }
            }
            if ((xor and 0xF0) != 0) {
                val oldVal = (prevByte ushr 4) and 0x0F
                val newVal = (currByte ushr 4) and 0x0F
                val delta = abs(newVal - oldVal)
                if (delta > bestDiff) {
                    bestDiff = delta
                    bestIndex = (i shl 1) + 1
                    bestOld = oldVal
                    bestNew = newVal
                }
            }
        }

        if (bestIndex < 0) {
            return null
        }

        return LightAnomaly(
            chunkKey = chunkKey,
            sectionY = sectionY,
            localX = bestIndex and 15,
            localY = (bestIndex ushr 8) and 15,
            localZ = (bestIndex ushr 4) and 15,
            oldLight = bestOld,
            newLight = bestNew,
        )
    }

    companion object {
        const val SECTION_BYTES = 2048
        private const val MAX_FLAGGED_CHUNKS = 256
        private const val REDSTONE_COOLDOWN_MS = 15_000L
    }
}
