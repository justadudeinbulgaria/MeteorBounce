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

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.core.BlockPos
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class BaritoneEventsTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    private val ran = ArrayList<String>()
    private val queue get() = BaritoneService.queue

    private val idle = BaritoneStatus.IDLE.copy(available = true, source = BaritoneStatus.Source.BUNDLED)
    private val going = idle.copy(process = BaritoneProcess.GOTO, goalText = "1 2 3", goal = BlockPos(1, 2, 3), distance = 9.0)

    @BeforeEach
    fun setUp() {
        queue.clear()
        queue.failurePolicy = BaritoneTaskQueue.FailurePolicy.STOP
        ran.clear()
        BaritoneEvents.runCommand = { ran += it }
    }

    private fun queueOf(vararg commands: String) {
        commands.forEach { queue.add(BaritoneTask(it)) }
    }

    @Test
    fun `starting the queue runs the first task`() {
        queueOf("goto 1 2 3", "mine stone 4")
        BaritoneEvents.startQueue()
        assertEquals(listOf("goto 1 2 3"), ran)
    }

    @Test
    fun `reaching the goal runs the next task`() {
        queueOf("goto 1 2 3", "mine stone 4")
        BaritoneEvents.startQueue()
        BaritoneEvents.onSnapshot(going, idle.copy(reachedGoal = true))
        assertEquals(listOf("goto 1 2 3", "mine stone 4"), ran)
    }

    @Test
    fun `a failed task stops the queue with STOP`() {
        queueOf("goto 1 2 3", "mine stone 4")
        BaritoneEvents.startQueue()
        BaritoneEvents.onSnapshot(going, idle.copy(lastFailure = "No path found"))
        assertEquals(listOf("goto 1 2 3"), ran)
        assertFalse(queue.isRunning)
    }

    @Test
    fun `a command that throws counts as a failure`() {
        queueOf("goto nowhere", "mine stone 4")
        queue.failurePolicy = BaritoneTaskQueue.FailurePolicy.SKIP
        BaritoneEvents.runCommand = { ran += it; if (it == "goto nowhere") error("bad coordinates") }
        BaritoneEvents.startQueue()
        assertEquals(listOf("goto nowhere", "mine stone 4"), ran)
    }

    @Test
    fun `cancelling a queued task stops the queue`() {
        queueOf("goto 1 2 3", "mine stone 4")
        BaritoneEvents.startQueue()
        BaritoneEvents.onSnapshot(going, idle)
        assertFalse(queue.isRunning)
        assertEquals(listOf("goto 1 2 3"), ran)
    }

    @Test
    fun `changing world stops the queue and starts nothing`() {
        queueOf("goto 1 2 3", "mine stone 4")
        BaritoneEvents.startQueue()
        EventManager.callEvent(WorldChangeEvent(null))
        assertFalse(queue.isRunning)
        BaritoneEvents.onSnapshot(going, idle.copy(reachedGoal = true))
        assertEquals(listOf("goto 1 2 3"), ran)
    }

    @Test
    fun `a queued command that finishes instantly on tick 0 advances the queue instead of hanging`() {
        queueOf("goto 0 64 0", "mine stone 4")
        BaritoneEvents.startQueue()
        assertEquals(listOf("goto 0 64 0"), ran)

        BaritoneEvents.onSnapshot(idle, idle.copy(reachedGoal = true))
        assertEquals(listOf("goto 0 64 0", "mine stone 4"), ran)
    }

    @Test
    fun `a queued command that starts no process advances after grace ticks instead of hanging`() {
        queueOf("set allowSprint true", "mine stone 4")
        BaritoneEvents.startQueue()
        assertEquals(listOf("set allowSprint true"), ran)

        // Tick 1: grace tick; Tick 2: advances cleanly
        BaritoneEvents.onSnapshot(idle, idle)
        assertEquals(listOf("set allowSprint true"), ran)
        BaritoneEvents.onSnapshot(idle, idle)
        assertEquals(listOf("set allowSprint true", "mine stone 4"), ran)
    }
}
