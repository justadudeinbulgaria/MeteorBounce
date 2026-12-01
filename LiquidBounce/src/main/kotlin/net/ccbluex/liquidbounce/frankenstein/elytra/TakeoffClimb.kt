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

import net.minecraft.core.BlockPos
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * The climb-out after a take-off from the ground. The take-off phase ends the tick the elytra opens, a block or so
 * over the floor; the route the search found from the standing cell (and MPPI's corridor along it) runs nearly
 * level just over that floor, so following it at once burns the take-off rocket flat and the glide sinks into the
 * ground. Until the terrain ahead is [CLEARANCE] blocks under the feet, the pilot holds a steep take-off look at the
 * goal and keeps a rocket burning; then the cruise takes over. A floating runway (nothing under the way ahead), a
 * low roof (no steep look the rocket clears) and the Nether keep the take-off they had.
 */
internal object TakeoffClimb {

    /** Blocks of air wanted between the feet and the terrain ahead: the height every route approach keeps over the ground */
    const val CLEARANCE = DimensionProfiles.APPROACH_ABOVE_TARGET

    /** Ticks after the elytra opened that the climb may last (a rocket and a half): never a lasting hold */
    const val WINDOW_TICKS = 40

    /** Blocks ahead along the heading where the terrain counts (the runway under the feet does not) */
    private val AHEAD = listOf(3.0, 6.0, 10.0, 16.0)
    private val STEEP_PITCHES = listOf(-30f, -45f, -60f, -75f)
    private const val HALF = Hitbox.SIZE / 2

    /** Whether take-offs in this dimension climb out (the Nether's roof keeps its own take-off) */
    fun climbs(profile: DimensionFlightProfile): Boolean = !profile.dimensionKey.endsWith("the_nether")

    /**
     * The climb's look this tick ([sinceDeploy]: ticks since the elytra opened), firing a rocket when none burns;
     * null where take-offs do not climb ([climbs]), once clear of the terrain ahead, after the window, without a
     * rocket to climb on, or with no steep look clear
     */
    fun command(
        controller: FlightController, state: FlightState, yaw: Float, world: FlightWorld, profile: DimensionFlightProfile,
        sinceDeploy: Int,
    ): FlightCommand? {
        if (!climbs(profile) || sinceDeploy >= WINDOW_TICKS || state.boostTicks == 0 && state.fireworks == 0) return null
        if (clearanceAhead(world, state.pos, yaw) >= CLEARANCE) return null
        val look = steep(controller, state, yaw, world, profile.takeoffPitch) ?: return null
        return look.copy(useFirework = state.boostTicks == 0)
    }

    /** The take-off look: the profile's pitch first, then steeper, then whatever [FlightController.takeoffLook] finds */
    fun look(controller: FlightController, state: FlightState, yaw: Float, world: FlightWorld, takeoffPitch: Float): FlightCommand? =
        steep(controller, state, yaw, world, takeoffPitch) ?: controller.takeoffLook(state, yaw, world)

    /**
     * Where a route from the ground starts: [CLEARANCE] over the terrain ahead (the climb flies there), under open sky
     * only; under a roof, or on a runway with nothing below the way ahead, the standing cell as before
     */
    fun routeStart(world: FlightWorld, feet: BlockPos, yaw: Float): BlockPos {
        val pos = V3(feet.x + 0.5, feet.y.toDouble(), feet.z + 0.5)
        val raise = CLEARANCE - clearanceAhead(world, pos, yaw)
        // The margin-2 search wants two blocks of air over the hitbox at the start, and the climb its whole height
        val open = TakeoffSpot.headroom(world, pos.x, feet.y, pos.z, limit = CLEARANCE + 2) >= CLEARANCE + 2
        return if (raise > 0 && open) feet.above(raise) else feet
    }

    /** Whole blocks of air under the feet over the terrain ahead along [yaw], at most [CLEARANCE] */
    private fun clearanceAhead(world: FlightWorld, pos: V3, yaw: Float): Int {
        val rad = Math.toRadians(yaw.toDouble())
        return AHEAD.minOf { d -> clearanceBelow(world, pos.x - sin(rad) * d, pos.y, pos.z + cos(rad) * d) }
    }

    /** Blocks of air from the feet at [feetY] down to the highest block under the hitbox at (x, z), at most [CLEARANCE] */
    private fun clearanceBelow(world: FlightWorld, x: Double, feetY: Double, z: Double): Int {
        val top = floor(feetY).toInt() - 1
        val columns = listOf(x - HALF to z - HALF, x - HALF to z + HALF, x + HALF to z - HALF, x + HALF to z + HALF)
            .map { (cx, cz) -> floor(cx).toInt() to floor(cz).toInt() }
        return (0 until CLEARANCE).firstOrNull { n -> columns.any { (cx, cz) -> !world.passable(cx, top - n, cz) } } ?: CLEARANCE
    }

    private fun steep(controller: FlightController, state: FlightState, yaw: Float, world: FlightWorld, takeoffPitch: Float): FlightCommand? =
        (listOf(takeoffPitch) + STEEP_PITCHES).distinct().firstOrNull { controller.boostClear(state, yaw, it, world) }
            ?.let { FlightCommand(yaw, it, true) }
}

/**
 * One take-off's climb-out over its lifetime: [TakeoffClimb.command] runs from the deploy until it first hands back,
 * then never again for that take-off (the raised route sits just over the climb's clearance, so a small sag under it
 * must not flip the look back to the steep one or fire a rocket the cruise did not ask for). While a stop or pause is
 * asked for it does not run at all: the take-off rocket was held back for it, the climb's must be too.
 */
internal class ClimbOut {
    private var handedBack = false

    /** The elytra opened from a take-off: the climb may run again */
    fun deployed() {
        handedBack = false
    }

    /** [climb]'s command, or null once handed back or while [held] (a stop or pause asked for) */
    fun command(held: Boolean, climb: () -> FlightCommand?): FlightCommand? {
        if (handedBack || held) return null
        return climb().also { if (it == null) handedBack = true }
    }
}
