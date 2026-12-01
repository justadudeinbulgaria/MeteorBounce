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

package net.ccbluex.liquidbounce.frankenstein.baritone

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneTaskQueue.FailurePolicy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BaritoneTaskQueueTest {

    private val a = BaritoneTask("goto 0 64 0")
    private val b = BaritoneTask("mine diamond_ore 8")
    private val c = BaritoneTask("goto 100 100")

    private fun queueOf(vararg tasks: BaritoneTask) = BaritoneTaskQueue().apply { tasks.forEach(::add) }

    @Test
    fun `start returns first`() {
        val queue = queueOf(a, b)
        assertEquals(a, queue.start())
        assertEquals(0, queue.currentIndex)
    }

    @Test
    fun `start on empty queue returns null`() {
        assertNull(BaritoneTaskQueue().start())
    }

    @Test
    fun `success advances and finishes`() {
        val queue = queueOf(a, b)
        queue.start()
        assertEquals(b, queue.onFinished(success = true))
        assertNull(queue.onFinished(success = true))
        assertNull(queue.currentIndex)
    }

    @Test
    fun `failure with STOP stops`() {
        val queue = queueOf(a, b).apply { failurePolicy = FailurePolicy.STOP }
        queue.start()
        assertNull(queue.onFinished(success = false))
        assertNull(queue.currentIndex)
    }

    @Test
    fun `failure with SKIP advances`() {
        val queue = queueOf(a, b).apply { failurePolicy = FailurePolicy.SKIP }
        queue.start()
        assertEquals(b, queue.onFinished(success = false))
    }

    @Test
    fun `onFinished without a running queue does nothing`() {
        val queue = queueOf(a, b)
        assertNull(queue.onFinished(success = true))
        assertNull(queue.currentIndex)
    }

    @Test
    fun `move keeps the running task current`() {
        val queue = queueOf(a, b, c)
        queue.start()
        queue.onFinished(success = true) // running b (index 1)
        queue.move(1, 0)                 // b first
        assertEquals(listOf(b, a, c), queue.tasks)
        assertEquals(0, queue.currentIndex)
        assertEquals(a, queue.onFinished(success = true))
    }

    @Test
    fun `moving another task across the current one shifts the pointer`() {
        val queue = queueOf(a, b, c)
        queue.start()
        queue.onFinished(success = true) // running b (index 1)
        queue.move(2, 0)                 // c, a, b
        assertEquals(2, queue.currentIndex)
        assertNull(queue.onFinished(success = true))
    }

    @Test
    fun `removing a task before the current one shifts the pointer`() {
        val queue = queueOf(a, b, c)
        queue.start()
        queue.onFinished(success = true) // running b
        queue.remove(0)
        assertEquals(0, queue.currentIndex)
        assertEquals(c, queue.onFinished(success = true))
    }

    @Test
    fun `removing the running task stops the queue`() {
        val queue = queueOf(a, b)
        queue.start()
        queue.remove(0)
        assertNull(queue.currentIndex)
        assertEquals(listOf(b), queue.tasks)
    }

    @Test
    fun `stop then onFinished returns null`() {
        val queue = queueOf(a, b)
        queue.start()
        queue.stop()
        assertNull(queue.onFinished(success = true))
    }

    @Test
    fun `clear empties and stops`() {
        val queue = queueOf(a, b)
        queue.start()
        queue.clear()
        assertEquals(emptyList(), queue.tasks)
        assertNull(queue.currentIndex)
    }
}
