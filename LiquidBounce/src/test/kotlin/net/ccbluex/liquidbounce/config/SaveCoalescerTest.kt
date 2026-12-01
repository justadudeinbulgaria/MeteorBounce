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
package net.ccbluex.liquidbounce.config

import kotlin.test.Test
import kotlin.test.assertEquals

class SaveCoalescerTest {

    @Test
    fun `changes in quick succession are saved once after a quiet period`() {
        var saves = 0
        val coalescer = SaveCoalescer(quietMs = 500) { saves++ }
        coalescer.request(nowMs = 0)
        coalescer.request(nowMs = 200)
        coalescer.request(nowMs = 400)
        coalescer.poll(nowMs = 800)
        assertEquals(0, saves)
        coalescer.poll(nowMs = 900)
        assertEquals(1, saves)
        coalescer.poll(nowMs = 2000)
        assertEquals(1, saves)
    }

    @Test
    fun `a change during a save is saved again`() {
        var saves = 0
        lateinit var coalescer: SaveCoalescer
        coalescer = SaveCoalescer(quietMs = 500) {
            saves++
            if (saves == 1) coalescer.request(nowMs = 600)
        }
        coalescer.request(nowMs = 0)
        coalescer.poll(nowMs = 600)
        coalescer.poll(nowMs = 1100)
        assertEquals(2, saves)
    }

    @Test
    fun `flush saves a pending change at once and nothing otherwise`() {
        var saves = 0
        val coalescer = SaveCoalescer(quietMs = 500) { saves++ }
        coalescer.flush()
        assertEquals(0, saves)
        coalescer.request(nowMs = 0)
        coalescer.flush()
        assertEquals(1, saves)
        coalescer.poll(nowMs = 10_000)
        assertEquals(1, saves)
    }
}
