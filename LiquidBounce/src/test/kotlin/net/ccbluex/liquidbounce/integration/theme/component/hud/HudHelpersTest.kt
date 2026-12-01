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
package net.ccbluex.liquidbounce.integration.theme.component.hud

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HudHelpersTest {

    @Test
    fun `numbers ignore the system locale`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.GERMANY)
        try {
            assertEquals("19.5", HudFormat.oneDecimal(19.5))
            assertEquals("1234.6", HudFormat.oneDecimal(1234.56))
            assertEquals("0.0", HudFormat.oneDecimal(-0.04))
            assertEquals("-3.2", HudFormat.oneDecimal(-3.21))
            assertEquals("42", HudFormat.whole(41.6))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `non-finite numbers show as unknown`() {
        assertEquals(HudFormat.UNKNOWN, HudFormat.oneDecimal(Double.NaN))
        assertEquals(HudFormat.UNKNOWN, HudFormat.whole(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `a target lingers for a while after it was last seen`() {
        val alive = mutableSetOf("zombie")
        val sticky = StickyTarget<String>(lingerMs = 1500) { it in alive }
        assertEquals("zombie", sticky.update("zombie", nowMs = 0))
        assertEquals("zombie", sticky.update(null, nowMs = 1000))
        assertNull(sticky.update(null, nowMs = 1600))
    }

    @Test
    fun `a target that is no longer valid is dropped at once`() {
        val alive = mutableSetOf("zombie")
        val sticky = StickyTarget<String>(lingerMs = 1500) { it in alive }
        sticky.update("zombie", nowMs = 0)
        alive.clear()
        assertNull(sticky.update(null, nowMs = 100))
    }

    @Test
    fun `an invalid active target is ignored and clear forgets everything`() {
        val sticky = StickyTarget<String>(lingerMs = 1500) { it != "dead" }
        sticky.update("pig", nowMs = 0)
        assertEquals("pig", sticky.update("dead", nowMs = 10))
        sticky.clear()
        assertNull(sticky.update(null, nowMs = 20))
    }

    @Test
    fun `the ring buffer keeps the newest samples in order`() {
        val buffer = RingBuffer(3)
        assertNull(buffer.last())
        listOf(1f, 2f, 3f, 4f).forEach(buffer::add)
        assertEquals(3, buffer.size)
        assertEquals(listOf(2f, 3f, 4f), (0 until buffer.size).map { buffer[it] })
        assertEquals(4f, buffer.last())
    }

    @Test
    fun `the sampler records every tenth tick and leaves unknown values out`() {
        var tps: Double? = 19.0
        var ping: Int? = null
        val sampler = TelemetrySampler(tpsSource = { tps }, pingSource = { ping }, everyTicks = 10)
        repeat(9) { sampler.onTick() }
        assertNull(sampler.tps)
        sampler.onTick()
        assertEquals(19.0, sampler.tps)
        assertNull(sampler.pingMs)
        assertEquals(1, sampler.tpsHistory.size)
        assertEquals(0, sampler.pingHistory.size)

        tps = null
        ping = 42
        repeat(10) { sampler.onTick() }
        assertNull(sampler.tps)
        assertEquals(42, sampler.pingMs)
        assertEquals(1, sampler.tpsHistory.size)
        assertEquals(1, sampler.pingHistory.size)
    }
}
