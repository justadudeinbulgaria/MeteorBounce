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
import kotlin.test.assertTrue

class HudDefaultsTest {

    private fun overlaps(a: BoundingBox2f, b: BoundingBox2f) =
        a.xMin < b.xMax && b.xMin < a.xMax && a.yMin < b.yMax && b.yMin < a.yMax

    /**
     * Vanilla's hotbar with the XP bar, hearts, hunger and the armour row above it (49 px with one row of
     * hearts), and the chat area. Below 480 GUI px wide
     * (the 854×480 window at GUI scale 2) only about 100 px are left beside both, so the chat is
     * checked from 480 px up.
     */
    private fun vanillaAreas(w: Float, h: Float) = listOfNotNull(
        "hotbar" to BoundingBox2f(w / 2 - 91, h - 49, w / 2 + 91, h),
        ("chat" to BoundingBox2f(0f, h - 130, 330f, h - 14)).takeIf { w >= 480f },
    )

    @Test
    fun `the default HUD turns on only the cards most players need`() {
        val on = HudDefaults.all.filterValues { it.enabled }.keys
        assertEquals(
            setOf(
                "Performance",
                "Equipment Durability Status",
                "Elytra Flight Telemetry",
                "Baritone",
                "Automation Simulation",
                "SplitClient",
            ),
            on,
        )
    }

    @Test
    fun `default cards stay clear of each other, the hotbar and the chat`() {
        for ((w, h) in listOf(960f to 540f, 640f to 360f, 480f to 270f, 427f to 240f)) {
            val boxes = HudDefaults.all.filterValues { it.enabled }.mapValues { (_, spec) -> spec.bounds(w, h) }
            val all = boxes.toList() + vanillaAreas(w, h)
            for ((name, rect) in boxes) {
                assertTrue(rect.xMin >= 0 && rect.yMin >= 0 && rect.xMax <= w && rect.yMax <= h, "$name outside $w×$h: $rect")
                for ((other, otherRect) in all) {
                    if (other != name) assertTrue(!overlaps(rect, otherRect), "$name overlaps $other at $w×$h")
                }
            }
        }
    }

    @Test
    fun `with every card on auto-stack leaves no overlaps on a 1080p screen at GUI scale 2`() =
        assertNoOverlapsWithEveryCard(960f, 540f)

    /**
     * All eighteen cards cover 85 % of a 640×360 screen: no card finds room near its own place any more,
     * and [HudColumns] sorts them into four columns.
     */
    @Test
    fun `with every card on auto-stack leaves no overlaps on a 1080p screen at GUI scale 3`() =
        assertNoOverlapsWithEveryCard(640f, 360f)

    @Test
    fun `with every card on but one auto-stack leaves no overlaps on a 1080p screen at GUI scale 3`() {
        for (name in HudDefaults.all.keys) {
            assertNoOverlapsWithEveryCard(640f, 360f, except = setOf(name))
        }
    }

    private fun assertNoOverlapsWithEveryCard(w: Float, h: Float, except: Set<String> = emptySet()) {
        val boxes = HudDefaults.all.filterKeys { it !in except }.map { (name, spec) ->
            HudLayout.Box(name, spec.horizontal to spec.vertical, spec.bounds(w, h), spec.growsUp, spec.growsLeft)
        }
        val placed = HudLayout.resolve(boxes, w, h).toList()
        assertEquals(boxes.size, placed.size)
        for ((name, rect) in placed) {
            assertTrue(rect.xMin >= 0 && rect.yMin >= 0 && rect.xMax <= w && rect.yMax <= h, "$name outside $w×$h: $rect")
        }
        for (i in placed.indices) {
            for (j in i + 1 until placed.size) {
                assertTrue(
                    !overlaps(placed[i].second, placed[j].second),
                    "${placed[i].first} overlaps ${placed[j].first} at $w×$h: $placed",
                )
            }
        }
    }
}
