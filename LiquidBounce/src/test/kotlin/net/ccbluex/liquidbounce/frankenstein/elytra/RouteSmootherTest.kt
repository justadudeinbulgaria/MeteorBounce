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
package net.ccbluex.liquidbounce.frankenstein.elytra

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RouteSmootherTest {

    private fun line(n: Int) = (0..n).map { V3(it.toDouble(), 64.0, 0.0) }

    @Test
    fun `a straight clear line keeps only its ends`() {
        assertEquals(listOf(V3(0.0, 64.0, 0.0), V3(20.0, 64.0, 0.0)), RouteSmoother.smooth(line(20)) { _, _ -> true })
    }

    @Test
    fun `a wall between keeps the corner`() {
        // Around a block at (5, 64, 0): east to x 5 at z 3, then back to z 0 and on to x 10
        val route = (0..5).map { V3(it.toDouble(), 64.0, 3.0) } + (0..3).map { V3(5.0, 64.0, 3.0 - it) } +
            (6..10).map { V3(it.toDouble(), 64.0, 0.0) }
        val blocked = { a: V3, b: V3 -> !(minOf(a.z, b.z) < 1.0 && minOf(a.x, b.x) < 5.0 && maxOf(a.x, b.x) > 4.0) }
        val smooth = RouteSmoother.smooth(route, clear = blocked)
        assertEquals(route.first(), smooth.first())
        assertEquals(route.last(), smooth.last())
        assertEquals(3, smooth.size, "$smooth")
    }

    @Test
    fun `a long route whose far part is never clear is smoothed in checks bounded by the leg length`() {
        // A 10,000-block route whose tail lies in chunks not loaded yet (never clear there): a kept point must not scan
        // the whole rest of the route, or one route costs tens of millions of raycasts
        val route = line(10_000)
        var checks = 0
        val smooth = RouteSmoother.smooth(route, maxLeg = 128.0) { a, b ->
            checks++
            (b - a).length() <= 128.0 && b.x < 2_000
        }
        assertEquals(route.last(), smooth.last())
        assertTrue(checks < 2_000_000, "$checks checks")
    }

    @Test
    fun `ends are always kept`() {
        val route = listOf(V3(0.0, 0.0, 0.0), V3(1.0, 0.0, 0.0))
        assertEquals(route, RouteSmoother.smooth(route) { _, _ -> false })
    }
}
