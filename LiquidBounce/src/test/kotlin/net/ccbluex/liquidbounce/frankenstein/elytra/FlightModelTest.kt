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

import com.google.gson.JsonArray
import com.google.gson.JsonParser
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertTrue

/** Checked against a glide recorded in game (POST /api/v1/client/elytra/debug/record) */
class FlightModelTest {

    private class Tick(val motion: V3, val yaw: Float, val pitch: Float, val boosted: Boolean, val collided: Boolean)

    private val ticks: List<Tick> by lazy {
        val text = javaClass.getResource("/elytra/glide.json")!!.readText()
        (JsonParser.parseString(text) as JsonArray).map { e ->
            val o = e.asJsonObject
            Tick(V3(o["mx"].asDouble, o["my"].asDouble, o["mz"].asDouble), o["yaw"].asFloat, o["pitch"].asFloat,
                o["boosted"].asBoolean, o["collided"].asBoolean)
        }
    }

    private fun close(a: V3, b: V3) = abs(a.x - b.x) < 1e-3 && abs(a.y - b.y) < 1e-3 && abs(a.z - b.z) < 1e-3

    @Test
    fun `each recorded tick is predicted from the one before`() {
        val pairs = ticks.zipWithNext().filter { (a, b) -> !a.boosted && !b.boosted && !a.collided && !b.collided }
        assertTrue(pairs.size > 50, "${pairs.size} unboosted pairs")
        val misses = pairs.filterNot { (a, b) -> close(FlightModel.step(a.motion, b.yaw, b.pitch), b.motion) }
        assertTrue(misses.isEmpty(), "${misses.size} of ${pairs.size} ticks mispredicted, e.g. " +
            misses.take(2).joinToString { (a, b) -> "${FlightModel.step(a.motion, b.yaw, b.pitch)} vs ${b.motion}" })
    }

    @Test
    fun `boosted ticks follow the rocket push`() {
        val pairs = ticks.zipWithNext().filter { (a, b) -> a.boosted && b.boosted && !a.collided && !b.collided }
        assertTrue(pairs.size > 20, "${pairs.size} boosted pairs")
        val misses = pairs.filterNot { (a, b) -> close(FlightModel.boostedStep(a.motion, FlightModel.look(a.yaw, a.pitch), b.yaw, b.pitch), b.motion) }
        assertTrue(misses.isEmpty(), "${misses.size} of ${pairs.size} boosted ticks mispredicted, e.g. " +
            misses.take(2).joinToString { (a, b) -> "${FlightModel.boostedStep(a.motion, FlightModel.look(a.yaw, a.pitch), b.yaw, b.pitch)} vs ${b.motion}" })
    }

    @Test
    fun `looking down speeds up and loses height`() {
        var motion = V3(1.0, 0.0, 0.0)
        var height = 0.0
        repeat(20) {
            motion = FlightModel.step(motion, -90f, 60f)
            height += motion.y
        }
        assertTrue(motion.length() > 1.0 && height < 0, "motion $motion, height $height")
    }

    @Test
    fun `looking straight up at -90 pitch produces finite velocity without division by zero`() {
        val next = FlightModel.step(V3(0.8, 0.1, 0.2), yaw = -90f, pitch = -90f)
        assertTrue(next.x.isFinite() && next.y.isFinite() && next.z.isFinite(), "expected finite motion at -90° pitch, got $next")
    }

    @Test
    fun `compensateSlipYaw counter-steers against lateral velocity and cancels drift`() {
        // Desired travel along +Z (targetYaw = 0°), with sideways +X velocity (mx = 0.45, mz = 1.1)
        val motion = V3(0.45, -0.05, 1.1)
        val compYaw = FlightModel.compensateSlipYaw(motion, targetYaw = 0f, horizonTicks = 10)
        assertTrue(compYaw > 5f, "expected positive counter-steer yaw to cancel +X slip, got $compYaw")
        var cur = motion
        repeat(10) {
            cur = FlightModel.step(cur, compYaw, 0f)
        }
        assertTrue(abs(cur.x) < 0.08, "expected lateral velocity mx damped near 0 after 10 ticks, got ${cur.x}")
    }
}
