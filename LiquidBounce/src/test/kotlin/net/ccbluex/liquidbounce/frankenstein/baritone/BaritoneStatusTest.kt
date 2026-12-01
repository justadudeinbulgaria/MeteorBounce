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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BaritoneStatusTest {

    private val active = BaritoneStatus.IDLE.copy(available = true, source = BaritoneStatus.Source.BUNDLED)

    @Test
    fun `headline for mining with progress`() {
        val status = active.copy(
            process = BaritoneProcess.MINE,
            goalText = "diamond_ore",
            progress = BaritoneProgress(12, 64)
        )
        assertEquals("Mining diamond_ore: 12/64", status.headline())
    }

    @Test
    fun `headline for mining without a target count`() {
        val status = active.copy(process = BaritoneProcess.MINE, goalText = "stone", progress = BaritoneProgress(3, null))
        assertEquals("Mining stone: 3", status.headline())
    }

    @Test
    fun `headline for goto`() {
        val status = active.copy(process = BaritoneProcess.GOTO, goalText = "100 64 -200")
        assertEquals("Going to 100 64 -200", status.headline())
    }

    @Test
    fun `headline when idle`() {
        assertEquals("Idle", active.headline())
    }

    @Test
    fun `detail shows distance and eta`() {
        val status = active.copy(process = BaritoneProcess.GOTO, goalText = "x", distance = 152.4, etaTicks = 600)
        assertEquals("152 m · ETA 0:30", status.detail())
    }

    @Test
    fun `detail eta over an hour`() {
        val status = active.copy(process = BaritoneProcess.GOTO, distance = 9000.0, etaTicks = 20 * 3725)
        assertEquals("9000 m · ETA 1:02:05", status.detail())
    }

    @Test
    fun `paused detail names the owners`() {
        val status = active.copy(process = BaritoneProcess.GOTO, pausedBy = listOf("KillAura", "AutoEat - Meteor"))
        assertEquals("Paused by KillAura, AutoEat - Meteor", status.detail())
    }

    @Test
    fun `failure detail`() {
        val status = active.copy(lastFailure = "No path found")
        assertEquals("Failed: No path found", status.detail())
    }

    @Test
    fun `idle without failure has no detail`() {
        assertNull(active.detail())
    }

    @Test
    fun `unavailable`() {
        val status = BaritoneStatus.unavailable("not installed")
        assertEquals("Baritone unavailable: not installed", status.headline())
        assertEquals(false, status.available)
        assertEquals(false, status.isActive)
    }
}
