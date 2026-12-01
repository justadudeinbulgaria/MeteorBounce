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

import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The R2 ensemble row scores the ensemble's weighted-mean prediction, as KEEP's row scores its point prediction. */
class RemoteAccuracyScoreTest {

    @Test
    fun `hypotheses straddling the true path score the error of their weighted mean`() {
        val actual = Vec3(10.0, 64.0, 3.0)
        val members = listOf(actual.add(-1.0, 0.0, 0.0), actual.add(1.0, 0.0, 0.0))
        assertEquals(0.0, RemoteAccuracy.ensembleError(members, floatArrayOf(0.5f, 0.5f), actual), EPS)
    }

    @Test
    fun `unequal weights pull the scored point toward the heavier member`() {
        val actual = Vec3.ZERO
        val members = listOf(Vec3(1.0, 0.0, 0.0), Vec3(-1.0, 0.0, 0.0))
        // Weighted mean x = 0.75 - 0.25 = 0.5; weights need not be normalised.
        assertEquals(0.5, RemoteAccuracy.ensembleError(members, floatArrayOf(3f, 1f), actual), EPS)
    }

    private companion object {
        const val EPS = 1e-6
    }
}
