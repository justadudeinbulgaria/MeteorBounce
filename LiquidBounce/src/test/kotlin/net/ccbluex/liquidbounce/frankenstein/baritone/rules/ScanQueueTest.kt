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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ScanQueueTest {

    private fun drain(queue: ScanQueue): List<Pair<Int, Int>> =
        generateSequence { queue.next() }.map { (it shr 32).toInt() to it.toInt() }.toList()

    @Test
    fun `the circle comes first, then only the route columns outside it, each once`() {
        val queue = ScanQueue()
        queue.start(100, -50, 10, listOf(100 to -50, 130 to -50, 131 to -50), margin = 1)
        val all = drain(queue)
        assertTrue(queue.isEmpty)
        assertEquals(all.size, all.toSet().size)
        val inCircle = all.takeWhile { (x, z) -> (x - 100) * (x - 100) + (z + 50) * (z + 50) <= 100 }
        assertEquals((-10..10).sumOf { dx -> (-10..10).count { dz -> dx * dx + dz * dz <= 100 } }, inCircle.size)
        assertEquals(all.drop(inCircle.size).toSet(), (129..132).flatMap { x -> (-51..-49).map { z -> x to z } }.toSet())
    }

    @Test
    fun `a cleared queue is empty`() {
        val queue = ScanQueue()
        queue.start(0, 0, 4, emptyList(), margin = 0)
        queue.next()
        queue.clear()
        assertTrue(queue.isEmpty)
        assertEquals(null, queue.next())
    }
}
