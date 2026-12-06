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

import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneTransition.CANCELLED
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneTransition.FAILED
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneTransition.GOAL_REACHED
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneTransition.PAUSED
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneTransition.RESUMED
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneTransition.STARTED
import net.minecraft.core.BlockPos
import kotlin.test.Test
import kotlin.test.assertEquals

class BaritoneTransitionsTest {

    private val idle = BaritoneStatus.IDLE.copy(available = true, source = BaritoneStatus.Source.BUNDLED)
    private val going = idle.copy(
        process = BaritoneProcess.GOTO, goalText = "10 64 10", goal = BlockPos(10, 64, 10), distance = 40.0
    )

    @Test
    fun `idle to goto starts`() = assertEquals(listOf(STARTED), transitions(idle, going))

    @Test
    fun `goto ends near the goal`() =
        assertEquals(listOf(GOAL_REACHED), transitions(going.copy(distance = 1.2), idle))

    @Test
    fun `goto ends after Baritone reports the goal`() =
        assertEquals(listOf(GOAL_REACHED), transitions(going, idle.copy(reachedGoal = true)))

    @Test
    fun `mine ends with its target count`() {
        val mining = idle.copy(process = BaritoneProcess.MINE, goalText = "stone", progress = BaritoneProgress(5, 5))
        assertEquals(listOf(GOAL_REACHED), transitions(mining, idle))
    }

    @Test
    fun `goto ends with a failure`() =
        assertEquals(listOf(FAILED), transitions(going, idle.copy(lastFailure = "No path found")))

    @Test
    fun `goto ends otherwise is cancelled`() = assertEquals(listOf(CANCELLED), transitions(going, idle))

    @Test
    fun `a new goal while running starts again`() =
        assertEquals(listOf(STARTED), transitions(going, going.copy(goalText = "0 70 0")))

    @Test
    fun `switching process starts`() =
        assertEquals(listOf(STARTED), transitions(going, going.copy(process = BaritoneProcess.MINE, goalText = "stone")))

    @Test
    fun `progress alone is no transition`() =
        assertEquals(emptyList(), transitions(going, going.copy(distance = 30.0, etaTicks = 100)))

    @Test
    fun `first pause`() = assertEquals(listOf(PAUSED), transitions(going, going.copy(pausedBy = listOf("KillAura"))))

    @Test
    fun `another owner joining is no new pause`() = assertEquals(
        emptyList(),
        transitions(going.copy(pausedBy = listOf("KillAura")), going.copy(pausedBy = listOf("KillAura", "user")))
    )

    @Test
    fun `last pause released`() =
        assertEquals(listOf(RESUMED), transitions(going.copy(pausedBy = listOf("KillAura")), going))

    @Test
    fun `unavailable stays quiet`() {
        val off = BaritoneStatus.unavailable("not installed")
        assertEquals(emptyList(), transitions(off, off))
    }

    @Test
    fun `explicitlyStopped emits CANCELLED even when near goal or with reachedGoal or lastFailure`() {
        assertEquals(
            listOf(CANCELLED),
            transitions(going.copy(distance = 0.5), idle.copy(explicitlyStopped = true)),
        )
        assertEquals(
            listOf(CANCELLED),
            transitions(going, idle.copy(reachedGoal = true, explicitlyStopped = true)),
        )
        assertEquals(
            listOf(CANCELLED),
            transitions(going, idle.copy(lastFailure = "No path found", explicitlyStopped = true)),
        )
    }
}
