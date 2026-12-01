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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TrajectoryTest {

    private fun line(): Trajectory = Trajectory.of(
        source = TrajectorySource.NATIVE,
        startX = 100.25, startY = 64.0, startZ = -3.5,
        xs = floatArrayOf(100.25f, 101.25f, 102.25f), ys = floatArrayOf(64f, 64f, 65f), zs = floatArrayOf(-3.5f, -3.5f, -3.5f),
        flags = intArrayOf(0, 0, 1 shl 9),
        eyeHeights = floatArrayOf(1.62f, 1.62f, 1.27f),
    )

    @Test
    fun `trajectory lerp and box`() {
        val t = line()
        assertEquals(2, t.ticks)
        assertEquals(100.25, t.posAt(0.0).x, 1e-9)
        assertEquals(101.75, t.posAt(1.5).x, 1e-5)
        assertEquals(64.5, t.posAt(1.5).y, 1e-5)
        assertEquals(102.25, t.posAt(9.0).x, 1e-5) // clamps to the last tick
        val box = t.boxAt(2.0)
        assertEquals(1.5, box.maxY - box.minY, 1e-5) // crouching eye height -> crouching box
        assertEquals(0.6, box.maxX - box.minX, 1e-5)
        assertEquals(66.27, t.eyeAt(2.0).y, 1e-4)
        assertEquals(2, t.firstTick(1 shl 9))
        assertEquals(-1, t.firstTick(1 shl 3))
    }

    @Test
    fun `shifted drops index 0`() {
        val s = line().shifted()
        assertEquals(TrajectorySource.STALE_SHIFTED, s.source)
        assertEquals(1, s.ticks)
        assertEquals(101.25, s.posAt(0.0).x, 1e-5)
    }

    @Test
    fun `constant trajectory has the live position at every tick`() {
        val c = Trajectory.constant(1.5, 70.0, 2.5, ticks = 4, reason = "off-thread miss")
        assertEquals(TrajectorySource.CONSTANT, c.source)
        assertEquals(4, c.ticks)
        assertEquals(70.0, c.posAt(3.0).y, 1e-9)
        assertEquals("off-thread miss", c.fallbackReason)
    }
}
