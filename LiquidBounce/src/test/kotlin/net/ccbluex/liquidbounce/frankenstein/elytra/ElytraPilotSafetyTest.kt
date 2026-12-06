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

import net.ccbluex.liquidbounce.utils.aiming.data.Rotation
import net.minecraft.world.item.component.FireworkExplosion
import net.minecraft.world.item.component.Fireworks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ElytraPilotSafetyTest {

    @Test
    fun `effectiveFlightRotation prefers active silent RotationManager rotation over free-looking player camera`() {
        val silentRot = Rotation(yaw = -135f, pitch = -12f)
        assertEquals(-135f to -12f, effectiveFlightRotation(silentRot, playerYaw = 45f, playerPitch = 30f))
        assertEquals(45f to 30f, effectiveFlightRotation(null, playerYaw = 45f, playerPitch = 30f))
    }

    @Test
    fun `MPPI boost is gated by cruiseSpeed reserve fireworks and active boost cooldown`() {
        val params = FlightParams(cruiseSpeed = 1.6, reserve = 3)
        val slowWithRockets = FlightState(
            pos = V3.ZERO,
            motion = V3(1.0, 0.0, 0.0),
            yaw = 0f,
            pitch = 0f,
            boostTicks = 0,
            fireworks = 10,
        )
        assertTrue(shouldAllowMppiBoost(wantBoost = true, slowWithRockets, params))
        assertFalse(shouldAllowMppiBoost(wantBoost = false, slowWithRockets, params))

        // Already at or above cruiseSpeed -> must not waste fireworks
        val fast = slowWithRockets.copy(motion = V3(1.65, 0.0, 0.0))
        assertFalse(shouldAllowMppiBoost(wantBoost = true, fast, params))

        // At or below landing reserve -> must keep reserve rockets
        val atReserve = slowWithRockets.copy(fireworks = 3)
        assertFalse(shouldAllowMppiBoost(wantBoost = true, atReserve, params))

        // Rocket still burning -> must not stack fireworks
        val burning = slowWithRockets.copy(boostTicks = 8)
        assertFalse(shouldAllowMppiBoost(wantBoost = true, burning, params))
    }

    @Test
    fun `bumpReplanPending stays due across ticks until dispatched`() {
        assertFalse(isCruiseReplanDue(ticksSinceReplan = 5, nearEnd = false, bumpPending = false))
        assertTrue(isCruiseReplanDue(ticksSinceReplan = 5, nearEnd = false, bumpPending = true))
        assertTrue(isCruiseReplanDue(ticksSinceReplan = 20, nearEnd = true, bumpPending = false))
        assertTrue(isCruiseReplanDue(ticksSinceReplan = 100, nearEnd = false, bumpPending = false))
    }

    @Test
    fun `PilotItems rejects explosive star fireworks and accepts plain flight fireworks`() {
        assertTrue(isSafeBoostFireworkData(isFireworkRocket = true, fireworks = null))
        assertTrue(isSafeBoostFireworkData(isFireworkRocket = true, fireworks = Fireworks(2, emptyList())))
        assertFalse(
            isSafeBoostFireworkData(
                isFireworkRocket = true,
                fireworks = Fireworks(1, listOf(FireworkExplosion.DEFAULT)),
            ),
        )
        assertFalse(isSafeBoostFireworkData(isFireworkRocket = false, fireworks = null))
        assertFalse(isSafeBoostFireworkData(isFireworkRocket = false, fireworks = Fireworks(1, emptyList())))
    }
}
