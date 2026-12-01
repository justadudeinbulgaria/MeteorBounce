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

import net.ccbluex.liquidbounce.frankenstein.tungsten.rocketBoostTicks
import net.ccbluex.liquidbounce.frankenstein.tungsten.rocketLifetime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Spec §3.2 Glide: the producer of `boostTicks` (an attached rocket) and its effect in the native glide branch. */
class GlideBoostTest {

    @Test
    fun `rocket life maps to the boost ticks still to come`() {
        assertEquals(16, rocketBoostTicks(life = 0, lifetime = 15), "unticked rocket: pushes at life 0..15")
        assertEquals(6, rocketBoostTicks(life = 10, lifetime = 15), "the coming tick's push counts")
        assertEquals(1, rocketBoostTicks(life = 15, lifetime = 15), "last push")
        assertEquals(0, rocketBoostTicks(life = 16, lifetime = 15), "burnt out")
        assertEquals(0, rocketBoostTicks(life = 40, lifetime = 15), "never negative")
        assertEquals(255, rocketBoostTicks(life = 0, lifetime = 1000), "byte-sized")

        assertEquals(27, rocketLifetime(syncedLifetime = 27, flightDuration = 1), "a known lifetime is used")
        assertEquals(25, rocketLifetime(syncedLifetime = 0, flightDuration = 1), "client rockets: 10*(1+1) + mean 5")
        assertEquals(45, rocketLifetime(syncedLifetime = 0, flightDuration = 3))
        assertEquals(15, rocketLifetime(syncedLifetime = 0, flightDuration = 0))
    }

    @Test
    fun `gliding start with boost ticks flies farther`() = fixture {
        val glide = groundState.copy(
            y = 200f, vx = 0f, vy = 0f, vz = 0f, yaw = -90f, pitch = 0f, onGround = false, gliding = true,
            eyeHeight = 0.4f,
        )
        fun distance(boostTicks: Int): Double {
            world.localState = glide.copy(boostTicks = boostTicks)
            world.control = neutral
            epochs.bumpGlobal()
            val t = engine.local(PredictionPhase.PRE_TICK, 20)
            assertEquals(TrajectorySource.NATIVE, t.source, t.fallbackReason)
            return t.pos(20).subtract(t.pos(0)).horizontalDistance()
        }
        val plain = distance(0)
        val boosted = distance(20)
        assertTrue(boosted > plain + 5.0, "a 20-tick boost must carry the glide farther: $boosted vs $plain")
    }
}
