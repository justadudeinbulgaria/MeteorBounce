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

import kotlin.math.floor

/** Whether a block is free to fly through (the world, or a test world) */
fun interface FlightWorld {
    fun passable(x: Int, y: Int, z: Int): Boolean

    /** A solid block that is safe to land on (not lava, fire, magma, …) */
    fun landable(x: Int, y: Int, z: Int): Boolean = !passable(x, y, z)

    /** Whether the block contains a fluid such as water (valid for emergency landing, not for standing take-off) */
    fun isWater(x: Int, y: Int, z: Int): Boolean = false
}

/** Where the player is and how it moves; [boostTicks] left on an attached rocket */
data class FlightState(val pos: V3, val motion: V3, val yaw: Float, val pitch: Float, val boostTicks: Int, val fireworks: Int)

/** [crashSpeed]: every pitch tried hits terrain; the horizontal speed at impact on the chosen one (else 0) */
data class FlightCommand(val yaw: Float, val pitch: Float, val useFirework: Boolean, val crashSpeed: Double = 0.0)

data class FlightParams(
    /** Blocks of air wanted around the hitbox */
    val margin: Double = 2.0,
    /** Below this speed (blocks per tick) a firework is used */
    val cruiseSpeed: Double = 1.6,
    /** Fireworks kept for landing */
    val reserve: Int = 3,
    val simTicks: Int = 25,
    /** How far ahead along the route the controller aims at full cruise speed */
    val lookahead: Double = 32.0,
    /** Landing: a gentle touchdown is the point (chosen over a rocket escape); a crash into terrain still escapes */
    val landing: Boolean = false,
    /** Minimum world Y floor (e.g. End void guard); dipping below counts as an unsafe floor violation */
    val minSafeY: Double = Double.NEGATIVE_INFINITY,
)

/** The fall-flying hitbox (0.6 blocks a side, feet at the position) against a [FlightWorld] */
internal object Hitbox {
    const val SIZE = 0.6
    private const val HALF = SIZE / 2

    /** Any solid block in the box swept from [pos] by [motion], grown by [grow] on every side */
    fun hits(world: FlightWorld, pos: V3, motion: V3, grow: Double): Boolean {
        val x0 = floor(minOf(pos.x, pos.x + motion.x) - HALF - grow).toInt()
        val x1 = floor(maxOf(pos.x, pos.x + motion.x) + HALF + grow).toInt()
        val y0 = floor(minOf(pos.y, pos.y + motion.y) - grow).toInt()
        val y1 = floor(maxOf(pos.y, pos.y + motion.y) + SIZE + grow).toInt()
        val z0 = floor(minOf(pos.z, pos.z + motion.z) - HALF - grow).toInt()
        val z1 = floor(maxOf(pos.z, pos.z + motion.z) + HALF + grow).toInt()
        for (x in x0..x1) for (y in y0..y1) for (z in z0..z1) if (!world.passable(x, y, z)) return true
        return false
    }

    /** Every solid block under the box at [pos] lowered by [drop] is safe to land on, and there is at least one */
    fun landsSafely(world: FlightWorld, pos: V3, drop: Double): Boolean {
        val y = floor(pos.y - drop).toInt()
        var solid = false
        for (x in floor(pos.x - HALF).toInt()..floor(pos.x + HALF).toInt()) {
            for (z in floor(pos.z - HALF).toInt()..floor(pos.z + HALF).toInt()) {
                if (world.passable(x, y, z)) continue
                if (!world.landable(x, y, z)) return false
                solid = true
            }
        }
        return solid
    }

    /**
     * Running into something sideways (what vanilla's fly-into-wall damage needs): the box swept by
     * the horizontal motion only, at its own height, so standing or touching down on a floor does not count
     */
    fun hitsSideways(world: FlightWorld, pos: V3, motion: V3): Boolean {
        val x0 = floor(minOf(pos.x, pos.x + motion.x) - HALF).toInt()
        val x1 = floor(maxOf(pos.x, pos.x + motion.x) + HALF).toInt()
        val y0 = floor(pos.y + INSET).toInt()
        val y1 = floor(pos.y + SIZE - INSET).toInt()
        val z0 = floor(minOf(pos.z, pos.z + motion.z) - HALF).toInt()
        val z1 = floor(maxOf(pos.z, pos.z + motion.z) + HALF).toInt()
        for (x in x0..x1) for (y in y0..y1) for (z in z0..z1) if (!world.passable(x, y, z)) return true
        return false
    }

    private const val INSET = 0.01

    /** A straight sweep from [from] to [to] in steps of half a block */
    fun clearLine(world: FlightWorld, from: V3, to: V3, grow: Double): Boolean {
        val d = to - from
        val steps = maxOf(1, (d.length() * 2).toInt())
        val stepMotion = d * (1.0 / steps)
        var p = from
        repeat(steps) {
            if (hits(world, p, stepMotion, grow)) return false
            p += stepMotion
        }
        return true
    }
}
