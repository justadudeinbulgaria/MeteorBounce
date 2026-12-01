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



package net.ccbluex.liquidbounce.frankenstein.smart.automation

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SmartActionFeedTest {

    private val feed = SmartActionFeed()

    @Test
    fun `entries carry the feature id and come back newest first`() {
        assertTrue(feed.report(SmartFeature.AUTO_TOOL, "AutoTool → Diamond Pickaxe", 1_000))
        assertTrue(feed.report(SmartFeature.FAST_PLACE, "FastPlace on (building)", 2_000))
        assertEquals(listOf("fastPlace", "autoTool"), feed.snapshot().map { it.feature })
        assertEquals(1_000, feed.snapshot().last().at)
    }

    @Test
    fun `a repeat inside the rolling window is coalesced`() {
        feed.report(SmartFeature.FAST_PLACE, "FastPlace on (building)", 0)
        for (t in 5_000L..60_000L step 5_000L) {
            assertFalse(feed.report(SmartFeature.FAST_PLACE, "FastPlace on (building)", t))
        }
        val only = feed.snapshot().single()
        assertEquals(13, only.count)
        assertEquals(0, only.at)
        assertEquals(60_000, only.lastAt)
    }

    @Test
    fun `a repeat after the window is a new entry`() {
        feed.report(SmartFeature.FAST_PLACE, "FastPlace on (building)", 0)
        assertTrue(feed.report(SmartFeature.FAST_PLACE, "FastPlace on (building)", 10_001))
        assertEquals(2, feed.snapshot().size)
    }

    @Test
    fun `alternating texts coalesce into two entries`() {
        for (i in 0 until 40) {
            val text = if (i % 2 == 0) "AutoTool → Pickaxe" else "AutoTool → Shovel"
            feed.report(SmartFeature.AUTO_TOOL, text, i * 50L)
        }
        assertEquals(2, feed.snapshot().size)
    }

    @Test
    fun `the ring keeps the last 20 with increasing seq`() {
        for (i in 0 until 25) feed.report(SmartFeature.ACTIVITY_PROFILES, "Profile Combat: enabled M$i", i.toLong())
        val all = feed.snapshot()
        assertEquals(20, all.size)
        assertEquals("Profile Combat: enabled M24", all.first().text)
        assertEquals("Profile Combat: enabled M5", all.last().text)
        assertEquals(all.map { it.seq }.sortedDescending(), all.map { it.seq })
    }

    @Test
    fun `a coalesced entry keeps its seq and its place in the feed`() {
        feed.report(SmartFeature.AUTO_TOOL, "AutoTool → Pickaxe", 1_000)
        feed.report(SmartFeature.FAST_PLACE, "FastPlace on (building)", 2_000)
        val firstSeq = feed.snapshot().last().seq
        assertFalse(feed.report(SmartFeature.AUTO_TOOL, "AutoTool → Pickaxe", 3_000))
        val all = feed.snapshot()
        assertEquals(listOf("fastPlace", "autoTool"), all.map { it.feature })
        assertEquals(firstSeq, all.last().seq)
        assertEquals(2, all.last().count)
        assertEquals(3_000, all.last().lastAt)
    }

    @Test
    fun `a report older than the entry does not move lastAt back`() {
        feed.report(SmartFeature.AUTO_TOOL, "AutoTool → Pickaxe", 5_000)
        assertFalse(feed.report(SmartFeature.AUTO_TOOL, "AutoTool → Pickaxe", 1_000))
        val only = feed.snapshot().single()
        assertEquals(5_000, only.lastAt)
        assertEquals(2, only.count)
    }

    @Test
    fun `a feed needs a positive capacity`() {
        assertFailsWith<IllegalArgumentException> { SmartActionFeed(capacity = 0) }
    }
}
