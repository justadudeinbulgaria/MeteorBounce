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

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Flying down to a chosen spot (feet position [spot]): while high above it, level to the open column over
 * the spot, a brake there and a slow sink down the column onto the spot; arriving low from the side, a glide
 * in that touches down gently at the spot; rockets (the reserve) only when the spot is too far for the height
 * left. Pure: [PilotLanding] finds the spot and flies the command.
 */
class LandingApproach {
    /** Flying to the column: terrain on the way is flown over or escaped (a rocket), never landed on */
    private val steer = FlightController(FlightParams(cruiseSpeed = 0.0))
    /** The glide in: touching down at the spot is the point */
    private val glide = FlightController(FlightParams(cruiseSpeed = 0.0, landing = true))
    private val boosting = FlightController(FlightParams(cruiseSpeed = BOOST_SPEED, reserve = 0))

    /** null: the player has sunk below the spot (a glide cannot climb back to it), find another */
    fun command(state: FlightState, spot: V3, world: FlightWorld): FlightCommand? {
        val pos = state.pos
        val flat = V3(pos.x - spot.x, 0.0, pos.z - spot.z).length()
        val height = pos.y - spot.y
        if (height < -BELOW_SPOT) return null
        val tooFar = height < flat / GLIDE_RATIO - REACH_SLACK
        val speed = state.motion.horizontalLength()
        return when {
            tooFar && (state.fireworks > 0 || state.boostTicks > 0) -> boosting.command(state, listOf(pos, spot + V3(0.0, SINK_FLOOR, 0.0)), world)
            // Too far by the cautious reckoning and no rocket left: glide for it all the same (at speed an elytra glides
            // far better than [GLIDE_RATIO]); giving it up would glide on straight ahead
            tooFar -> glide.command(state, listOf(pos, spot), world, land = spot)
            // High above the spot, too fast to glide in (a fast glide in overshoots: it brakes over the spot first, however
            // low), or close enough to sink right onto it
            height > flat * GLIDE_IN_SLOPE + SINK_FLOOR || speed > GLIDE_IN_SPEED ||
                flat <= SINK_REACH -> overSpot(state, spot, flat, height, world)
            else -> glide.command(state, listOf(pos, spot), world, land = spot)
        }
    }

    /**
     * Level to the open column over the spot, then down it. A glide at cruise speed turns only about 6° a tick, far
     * too wide for a narrow column, so it brakes first and then sinks at a walking pace, circling the spot
     */
    private fun overSpot(state: FlightState, spot: V3, flat: Double, height: Double, world: FlightWorld): FlightCommand {
        val pos = state.pos
        // A rocket still burning (the take-off's, or one that brought the spot into reach) would push a brake or a
        // nose-up sink along with it, up into the roof: fly level to the column, clear of terrain, until it is spent
        if (flat > columnRadius(spot, world) || state.boostTicks > 0) {
            return steer.command(state, listOf(pos, V3(spot.x, pos.y, spot.z)), world)
        }
        val motion = state.motion
        // Looking back against the motion brakes: vanilla's turn pull takes a fifth of the speed each tick
        if (motion.horizontalLength() > SINK_SPEED) {
            val brakeYaw = wrap(FlightController.yawTo(V3.ZERO, motion) + 180f)
            if (brakeClear(state, spot, brakeYaw, world)) {
                return FlightCommand(brakeYaw, 0f, false)
            }
            return steer.command(state, listOf(pos, V3(spot.x, pos.y, spot.z)), world)
        }
        // The wide circle sinks gentlest; the tight one where the wide one would touch terrain beside the spot (a ledge,
        // a shaft's wall), and for the last blocks; if the tight circle would also touch terrain above the spot's floor,
        // steer back over the spot clear of that terrain first
        return when {
            height > SINK_FLOOR && sinkClear(state, spot, WIDE, world) -> WIDE.command(pos, motion, spot)
            sinkClear(state, spot, TIGHT, world) -> TIGHT.command(pos, motion, spot)
            else -> backOver(state, spot, world)
        }
    }

    /**
     * Back over the spot, clear of the terrain beside it. Low over the spot every glide ends on the ground being
     * landed on, which [steer] takes for terrain to escape with a rocket: up it goes, down again, and the same again
     * (it hovered on rockets over a dip in a forest canopy). There the landing glide takes it: a gentle touchdown, at
     * the spot when it can, and still a rocket away from a crash or a hazard. Higher up the rocket stands: what every
     * glide ends on there is a cliff beside the spot, not the spot's own ground
     */
    private fun backOver(state: FlightState, spot: V3, world: FlightWorld): FlightCommand {
        val away = steer.command(state, listOf(state.pos, V3(spot.x, state.pos.y, spot.z)), world)
        val low = state.pos.y - spot.y <= LOW_OVER
        return if (away.useFirework && low) glide.command(state, listOf(state.pos, spot), world, land = spot) else away
    }

    /** Reverse-look braking stays clear of walls (touching the spot's own floor is safe) */
    private fun brakeClear(state: FlightState, spot: V3, brakeYaw: Float, world: FlightWorld): Boolean {
        var pos = state.pos
        var motion = state.motion
        repeat(BRAKE_CHECK_TICKS) {
            val next = FlightModel.step(motion, brakeYaw, 0f)
            if (Hitbox.hits(world, pos, next, 0.0)) return pos.y + next.y < spot.y + FLOOR_SLACK
            pos += next
            motion = next
        }
        return true
    }

    /**
     * Sinking over the spot: nose up an elytra sinks slowly at a walking pace, and circling the spot (look along the
     * circle, turned in by [pull] degrees per block outside [radius]) keeps the speed nose-up lift needs; hovering
     * right over the spot it would fall faster than is safe
     */
    private class Sink(val radius: Double, val pull: Double, val pitch: Float) {
        fun command(pos: V3, motion: V3, spot: V3): FlightCommand {
            val flat = V3(pos.x - spot.x, 0.0, pos.z - spot.z).length()
            val around = (pos.x - spot.x) * motion.z - (pos.z - spot.z) * motion.x
            val offset = (QUARTER_TURN - pull * (flat - radius)).coerceIn(0.0, 2 * QUARTER_TURN).toFloat()
            return FlightCommand(wrap(FlightController.yawTo(pos, spot) - if (around >= 0) offset else -offset), pitch, false)
        }
    }

    /** [sink] flown on for a second from [state] touches no terrain but the spot's own floor */
    private fun sinkClear(state: FlightState, spot: V3, sink: Sink, world: FlightWorld): Boolean {
        var pos = state.pos
        var motion = state.motion
        repeat(SINK_CHECK_TICKS) {
            val command = sink.command(pos, motion, spot)
            val next = FlightModel.step(motion, command.yaw, command.pitch)
            if (Hitbox.hits(world, pos, next, 0.0)) return pos.y + next.y < spot.y + FLOOR_SLACK
            pos += next
            motion = next
        }
        return true
    }

    private var radiusSpot: V3? = null
    private var radius = 0.0

    /**
     * The widest circle around the spot that is open air all the way down the column (a spot down a shaft gets a
     * narrow one); worked out once per spot
     */
    private fun columnRadius(spot: V3, world: FlightWorld): Double {
        if (spot == radiusSpot) return radius
        val floor = spot.y + SINK_FLOOR
        radius = COLUMN_RADII.firstOrNull { r ->
            (0 until CIRCLE_POINTS).all { i ->
                val a = i * 2 * PI / CIRCLE_POINTS
                !Hitbox.hits(world, V3(spot.x + cos(a) * r, floor, spot.z + sin(a) * r), V3(0.0, COLUMN_HEIGHT, 0.0), CIRCLE_CLEARANCE)
            }
        } ?: COLUMN_RADII.last()
        radiusSpot = spot
        return radius
    }

    companion object {
        /** Blocks forward per block lost when gliding to a spot (cautious: elytras do better at speed) */
        const val GLIDE_RATIO = 4.0
        /** Blocks of height a glide in may lack and still reach the spot (elytras do better than [GLIDE_RATIO] at speed) */
        private const val REACH_SLACK = 3.0
        /** Steeper than this (height per block) the spot is come down to from over it; a steep glide in overshoots */
        private const val GLIDE_IN_SLOPE = 0.3
        /** The sink over the spot ends this high above it, where the glide in takes over */
        private const val SINK_FLOOR = 4.0
        /** Fastest horizontal speed (blocks per tick) to sink at; faster, the approach brakes first */
        private const val SINK_SPEED = 0.5
        /** Slow and this close to the spot (blocks, horizontally), the sink takes it all the way down */
        private const val SINK_REACH = 3.0
        /** Circles about 2.4 blocks wide, at about 0.24 blocks a tick forward and 0.22 down */
        private val WIDE = Sink(radius = 1.0, pull = 30.0, pitch = -35f)
        /** Circles within a block of the spot, at about 0.2 blocks a tick down */
        private val TIGHT = Sink(radius = 0.0, pull = 120.0, pitch = -25f)
        /** Ticks of the wide circle checked for terrain ahead */
        private const val SINK_CHECK_TICKS = 20
        private const val BRAKE_CHECK_TICKS = 3
        /** Coming down this close above the spot's height is coming down on its floor */
        private const val FLOOR_SLACK = 0.5
        private const val QUARTER_TURN = 90.0
        private val COLUMN_RADII = listOf(12.0, 10.0, 8.0, 6.0, 5.0, 4.0)
        private const val CIRCLE_POINTS = 16
        /** Air wanted around the hitbox on the circle */
        private const val CIRCLE_CLEARANCE = 1.0
        /** Height above the sink's floor checked for open air */
        private const val COLUMN_HEIGHT = 30.0
        private const val BOOST_SPEED = 1.2
        /** Fastest speed (blocks per tick) to start the glide in at */
        private const val GLIDE_IN_SPEED = 1.0
        /** This low above the spot (blocks) a slow glide comes down on the ground round the spot within its look-ahead */
        private const val LOW_OVER = 6.0
        /** Blocks below the spot at which it is out of reach (a glide cannot climb) */
        private const val BELOW_SPOT = 1.0
    }
}

private fun wrap(yaw: Float): Float = ((yaw + 180f) % 360f + 360f) % 360f - 180f
