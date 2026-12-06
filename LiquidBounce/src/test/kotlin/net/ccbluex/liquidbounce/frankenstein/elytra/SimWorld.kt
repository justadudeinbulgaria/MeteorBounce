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

/** A test world of solid blocks, and a closed-loop flight through it with [FlightModel] */
class SimWorld : FlightWorld {
    private val solid = HashSet<Long>()

    fun fill(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int) {
        for (x in x0..x1) for (y in y0..y1) for (z in z0..z1) solid += key(x, y, z)
    }

    fun clear(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int) {
        for (x in x0..x1) for (y in y0..y1) for (z in z0..z1) solid -= key(x, y, z)
    }

    private val hazard = HashSet<Long>()
    private val water = HashSet<Long>()

    /** Solid blocks that are not safe to land on (lava, magma, …) */
    fun fillHazard(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int) {
        fill(x0, y0, z0, x1, y1, z1)
        for (x in x0..x1) for (y in y0..y1) for (z in z0..z1) hazard += key(x, y, z)
    }

    /** Water blocks: safe to land in, but not valid dry standing ground for take-off */
    fun fillWater(x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int) {
        fill(x0 = x0, y0 = y0, z0 = z0, x1 = x1, y1 = y1, z1 = z1)
        for (x in x0..x1) for (y in y0..y1) for (z in z0..z1) water += key(x, y, z)
    }

    override fun passable(x: Int, y: Int, z: Int) = key(x, y, z) !in solid

    override fun landable(x: Int, y: Int, z: Int) = key(x, y, z) in solid && key(x, y, z) !in hazard

    override fun isWater(x: Int, y: Int, z: Int) = key(x, y, z) in water

    /** The fall-flying hitbox (0.6 cube, feet at [pos]) touches a solid block */
    fun touches(pos: V3): Boolean {
        val x0 = floor(pos.x - 0.3).toInt(); val x1 = floor(pos.x + 0.3).toInt()
        val y0 = floor(pos.y).toInt(); val y1 = floor(pos.y + 0.6).toInt()
        val z0 = floor(pos.z - 0.3).toInt(); val z1 = floor(pos.z + 0.3).toInt()
        for (x in x0..x1) for (y in y0..y1) for (z in z0..z1) if (!passable(x, y, z)) return true
        return false
    }

    /** [path]: the feet position after each tick */
    class Run(
        val collisions: Int, val closestToEnd: Double, val fireworksUsed: Int, val commands: List<FlightCommand>,
        val path: List<V3> = emptyList(),
    )

    /** Flies [ticks] ticks from [start] along [route]; a collision is counted and the move undone */
    fun fly(controller: FlightController, start: FlightState, route: List<V3>, ticks: Int): Run =
        fly(start, route, ticks) { state, _ -> controller.command(state, route, this) }

    /** As [fly], with each tick's command from [pilot] (given the state and the tick) */
    fun fly(start: FlightState, route: List<V3>, ticks: Int, pilot: (FlightState, Int) -> FlightCommand): Run {
        var state = start
        var collisions = 0
        var used = 0
        var closest = Double.MAX_VALUE
        val commands = ArrayList<FlightCommand>()
        val path = ArrayList<V3>()
        repeat(ticks) { tick ->
            val command = pilot(state, tick)
            commands += command
            var boost = state.boostTicks
            var fireworks = state.fireworks
            if (command.useFirework && boost == 0 && fireworks > 0) {
                boost = ROCKET_TICKS
                fireworks--
                used++
            }
            val look = FlightModel.look(command.yaw, command.pitch)
            val motion = if (boost > 0) {
                FlightModel.boostedStep(state.motion, look, command.yaw, command.pitch)
            } else {
                FlightModel.step(state.motion, command.yaw, command.pitch)
            }
            val next = state.pos + motion
            val hit = touches(next)
            if (hit) collisions++
            val pos = if (hit) state.pos else next
            state = FlightState(pos, if (pos === next) motion else motion * 0.0, command.yaw, command.pitch,
                maxOf(0, boost - 1), fireworks)
            closest = minOf(closest, (pos - route.last()).length())
            path += pos
        }
        return Run(collisions, closest, used, commands, path)
    }

    private fun key(x: Int, y: Int, z: Int) = (x.toLong() and 0x3FFFFFF) shl 38 or ((y.toLong() and 0xFFF) shl 26) or (z.toLong() and 0x3FFFFFF)

    companion object {
        const val ROCKET_TICKS = 22
    }
}
