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

import net.ccbluex.liquidbounce.render.engine.type.BoundingBox2f
import kotlin.test.Test
import kotlin.test.assertEquals

class HudLayoutTest {

    private fun box(key: String, group: String, x: Float, y: Float, w: Float, h: Float, growsUp: Boolean = false) =
        HudLayout.Box(key, group, BoundingBox2f(x, y, x + w, y + h), growsUp)

    @Test
    fun `a card overlapping an earlier one in its corner moves below it`() {
        val placed = HudLayout.resolve(
            listOf(box("a", "tl", 4f, 10f, 100f, 40f), box("b", "tl", 4f, 30f, 100f, 40f)),
            screenW = 960f, screenH = 540f, gap = 2f,
        )
        assertEquals(BoundingBox2f(4f, 10f, 104f, 50f), placed["a"])
        assertEquals(BoundingBox2f(4f, 52f, 104f, 92f), placed["b"])
    }

    @Test
    fun `cards anchored to the bottom stack upwards`() {
        val placed = HudLayout.resolve(
            listOf(box("a", "bl", 4f, 480f, 100f, 50f, growsUp = true), box("b", "bl", 4f, 470f, 100f, 40f, growsUp = true)),
            screenW = 960f, screenH = 540f, gap = 2f,
        )
        assertEquals(BoundingBox2f(4f, 480f, 104f, 530f), placed["a"])
        assertEquals(BoundingBox2f(4f, 438f, 104f, 478f), placed["b"])
    }

    @Test
    fun `a chain of three cards is pushed past every earlier card`() {
        val placed = HudLayout.resolve(
            listOf(box("a", "tl", 0f, 0f, 50f, 20f), box("b", "tl", 0f, 5f, 50f, 20f), box("c", "tl", 0f, 10f, 50f, 20f)),
            screenW = 960f, screenH = 540f, gap = 0f,
        )
        assertEquals(20f, placed["b"]!!.yMin)
        assertEquals(40f, placed["c"]!!.yMin)
    }

    @Test
    fun `a card moves past a card from another corner instead of overlapping it`() {
        val placed = HudLayout.resolve(
            listOf(box("centre", "tc", 100f, 40f, 160f, 50f), box("left", "tl", 120f, 60f, 100f, 40f)),
            screenW = 960f, screenH = 540f, gap = 2f,
        )
        assertEquals(BoundingBox2f(100f, 40f, 260f, 90f), placed["centre"])
        assertEquals(BoundingBox2f(120f, 92f, 220f, 132f), placed["left"])
    }

    @Test
    fun `cards that do not touch are left alone`() {
        val boxes = listOf(
            box("a", "tl", 0f, 0f, 50f, 20f),
            box("b", "tr", 900f, 0f, 50f, 20f),
            box("c", "tl", 60f, 0f, 50f, 20f),
        )
        val placed = HudLayout.resolve(boxes, screenW = 960f, screenH = 540f)
        boxes.forEach { assertEquals(it.rect, placed[it.key]) }
    }

    @Test
    fun `a column that runs off the screen continues beside it`() {
        val placed = HudLayout.resolve(
            listOf(box("a", "tl", 8f, 10f, 100f, 60f), box("b", "tl", 8f, 12f, 120f, 60f), box("c", "tl", 8f, 14f, 100f, 60f)),
            screenW = 960f, screenH = 140f, gap = 2f,
        )
        assertEquals(BoundingBox2f(8f, 72f, 128f, 132f), placed["b"])
        // c no longer fits below b: it starts a new column right of the widest card, at the top
        assertEquals(BoundingBox2f(130f, 10f, 230f, 70f), placed["c"])
    }

    @Test
    fun `after a wrap later cards fill the new column`() {
        val placed = HudLayout.resolve(
            listOf(
                box("a", "tl", 8f, 10f, 100f, 60f), box("b", "tl", 8f, 12f, 100f, 60f),
                box("c", "tl", 8f, 14f, 100f, 60f), box("d", "tl", 8f, 16f, 50f, 50f),
            ),
            screenW = 960f, screenH = 140f, gap = 2f,
        )
        assertEquals(BoundingBox2f(110f, 10f, 210f, 70f), placed["c"])
        assertEquals(BoundingBox2f(110f, 72f, 160f, 122f), placed["d"])
    }

    @Test
    fun `a stack wraps more than once when a column is blocked`() {
        // A tall card from another corner blocks the second column: the third card goes to the top
        // of the third column
        val placed = HudLayout.resolve(
            listOf(
                box("tall", "x", 102f, 0f, 100f, 140f),
                box("a", "tl", 0f, 10f, 100f, 60f), box("b", "tl", 0f, 12f, 100f, 60f), box("c", "tl", 0f, 14f, 100f, 60f),
            ),
            screenW = 400f, screenH = 140f, gap = 2f,
        )
        assertEquals(BoundingBox2f(204f, 10f, 304f, 70f), placed["c"])
    }

    @Test
    fun `right-anchored columns wrap to the left`() {
        val placed = HudLayout.resolve(
            listOf(
                HudLayout.Box("a", "tr", BoundingBox2f(852f, 10f, 952f, 70f), growsUp = false, growsLeft = true),
                HudLayout.Box("b", "tr", BoundingBox2f(852f, 12f, 952f, 72f), growsUp = false, growsLeft = true),
                HudLayout.Box("c", "tr", BoundingBox2f(852f, 14f, 952f, 74f), growsUp = false, growsLeft = true),
            ),
            screenW = 960f, screenH = 140f, gap = 2f,
        )
        assertEquals(BoundingBox2f(750f, 10f, 850f, 70f), placed["c"])
    }

    @Test
    fun `offsets for a placed card reproduce its bounds for every anchor`() {
        val rect = BoundingBox2f(300f, 120f, 420f, 190f)
        for (horizontal in net.ccbluex.liquidbounce.utils.render.Alignment.ScreenAxisX.entries) {
            for (vertical in net.ccbluex.liquidbounce.utils.render.Alignment.ScreenAxisY.entries) {
                val (h, v) = HudGeometry.offsetsFor(rect, horizontal, vertical, 960f, 540f)
                val back = HudGeometry.bounds(horizontal, h, vertical, v, rect.width, rect.height, 960f, 540f)
                assertEquals(rect, back, "$horizontal/$vertical")
            }
        }
    }

    @Test
    fun `cards are kept inside the screen`() {
        val placed = HudLayout.resolve(
            listOf(box("a", "tr", 900f, -10f, 100f, 40f), box("b", "bl", -5f, 520f, 50f, 40f, growsUp = true)),
            screenW = 960f, screenH = 540f,
        )
        assertEquals(BoundingBox2f(860f, 0f, 960f, 40f), placed["a"])
        assertEquals(BoundingBox2f(0f, 500f, 50f, 540f), placed["b"])
    }
}
