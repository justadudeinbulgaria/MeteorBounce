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
package net.ccbluex.liquidbounce.integration.loading

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal class NativeMeteorSplashRendererTest {

    @Test
    fun `MeteorSimulation clamps huge dt so meteors never teleport during stalls`() {
        val meteor = MeteorParticle(
            x = 200f,
            y = 40f,
            vx = -60f,
            vy = 140f,
            size = 2.5f,
            bounces = 0,
            maxBounces = 2,
        )
        val simulation = MeteorSimulation(mutableListOf(meteor))

        simulation.step(dtSeconds = 5.0f, width = 800, height = 450)

        // Clamped dt <= 0.05s means y moves by roughly ~7-10px, nowhere near 700px
        assertTrue(meteor.y < 80f, "Expected clamped step y < 80f, got ${meteor.y}")
        assertTrue(meteor.y > 40f, "Expected meteor to advance downward, got ${meteor.y}")
    }

    @Test
    fun `MeteorSimulation bounces meteor upward at waterline and spawns ripple`() {
        val width = 800
        val height = 450
        val waterline = MeteorSimulation.waterlineY(height)
        val meteor = MeteorParticle(
            x = 400f,
            y = waterline - 2f,
            vx = -40f,
            vy = 220f,
            size = 3.0f,
            bounces = 0,
            maxBounces = 2,
        )
        val simulation = MeteorSimulation(mutableListOf(meteor))

        simulation.step(dtSeconds = 0.03f, width = width, height = height)

        assertTrue(meteor.vy < 0f, "Expected upward velocity after bounce, got ${meteor.vy}")
        assertEquals(1, meteor.bounces)
        assertTrue(simulation.ripples.isNotEmpty(), "Expected splash ripple on waterline impact")
        assertEquals(waterline, simulation.ripples.first().y, 0.01f)
    }

    @Test
    fun `MeteorSimulation respawns meteors above top edge after exceeding maxBounces or bounds`() {
        val width = 800
        val height = 450
        val waterline = MeteorSimulation.waterlineY(height)
        val spentMeteor = MeteorParticle(
            x = 300f,
            y = waterline - 1f,
            vx = -30f,
            vy = 220f,
            size = 2.2f,
            bounces = 2,
            maxBounces = 2,
        )
        val offscreenMeteor = MeteorParticle(
            x = -120f,
            y = 120f,
            vx = -80f,
            vy = 100f,
            size = 2.0f,
            bounces = 0,
            maxBounces = 2,
        )
        val simulation = MeteorSimulation(mutableListOf(spentMeteor, offscreenMeteor))

        simulation.step(dtSeconds = 0.03f, width = width, height = height)

        assertEquals(2, simulation.meteors.size)
        simulation.meteors.forEach { m ->
            assertTrue(m.y <= 0f, "Expected respawned meteor above top edge, got y=${m.y}")
            assertEquals(0, m.bounces, "Expected reset bounce count on respawn")
            assertTrue(m.vy > 0f, "Expected downward initial velocity on respawn")
        }
    }

    @Test
    fun `indeterminateSweep stays within 0 to 1 and advances smoothly over time`() {
        val samples = listOf(-3.5, 0.0, 0.15, 0.5, 1.1, 2.75, 42.3)
            .map { NativeMeteorSplashRenderer.indeterminateSweep(it) }

        samples.forEach { value ->
            assertTrue(value in 0f..1f, "Expected sweep in 0..1, got $value")
        }

        val t0 = NativeMeteorSplashRenderer.indeterminateSweep(0.2)
        val t1 = NativeMeteorSplashRenderer.indeterminateSweep(0.45)
        val t2 = NativeMeteorSplashRenderer.indeterminateSweep(0.7)
        assertNotEquals(t0, t1)
        assertNotEquals(t1, t2)
    }
}
