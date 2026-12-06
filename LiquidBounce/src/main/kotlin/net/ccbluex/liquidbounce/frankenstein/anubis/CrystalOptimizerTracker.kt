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

/**
 * Pure ghost/stubborn tracker for optimistic client-side End Crystal removal.
 *
 * Tracks crystals discarded optimistically on attack and rolls back / marks any entity
 * ID as stubborn if the server keeps it alive or fails to confirm removal within
 * [restoreGhostTicks] ticks.
 */
class CrystalOptimizerTracker(private val restoreGhostTicks: Int = 8) {

    private val ghosts = HashMap<Int, Int>()
    private val stubborn = HashSet<Int>()

    fun canOptimize(entityId: Int): Boolean = entityId !in stubborn && entityId !in ghosts

    fun recordOptimisticRemove(entityId: Int, currentTick: Int) {
        if (canOptimize(entityId)) {
            ghosts[entityId] = currentTick
        }
    }

    fun onServerConfirmRemove(entityId: Int) {
        ghosts.remove(entityId)
        stubborn.remove(entityId)
    }

    fun onServerEntityStillAlive(entityId: Int) {
        ghosts.remove(entityId)
        stubborn.add(entityId)
    }

    /**
     * Checks pending ghost removals against [currentTick].
     *
     * Returns any entity IDs whose confirmation window expired and were marked stubborn.
     */
    fun tick(currentTick: Int): List<Int> {
        if (ghosts.isEmpty()) {
            return emptyList()
        }

        val timeoutTicks = restoreGhostTicks.coerceAtLeast(1)
        val timedOut = ArrayList<Int>()
        val iterator = ghosts.entries.iterator()
        while (iterator.hasNext()) {
            val (entityId, removedAtTick) = iterator.next()
            if (currentTick - removedAtTick >= timeoutTicks) {
                iterator.remove()
                stubborn.add(entityId)
                timedOut.add(entityId)
            }
        }
        return timedOut
    }

    fun isStubborn(entityId: Int): Boolean = entityId in stubborn

    fun hasGhost(entityId: Int): Boolean = entityId in ghosts

    fun reset() {
        ghosts.clear()
        stubborn.clear()
    }
}
