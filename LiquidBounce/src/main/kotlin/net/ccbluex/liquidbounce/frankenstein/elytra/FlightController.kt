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

import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Chooses each tick's look and fireworks: aim at the furthest route point the hitbox can reach in a
 * straight line, try pitches near the direct one (then wider), simulate each with [FlightModel] and
 * keep the one that closes most distance without touching terrain, preferring ones that keep the
 * clearance margin. The approach follows Baritone's `ElytraBehavior.solvePitch` (LGPL-3.0).
 */
class FlightController(val params: FlightParams = FlightParams()) {

    /**
     * [touchdown]: where the trial comes down on a floor gently enough to land (no sideways hit, no fall damage);
     * [sideways]: its hit runs into terrain sideways (what vanilla's fly-into-wall damage needs)
     */
    private class Trial(
        val pitch: Float, val hitAt: Int, val progress: Double, val path: List<V3>, val hitSpeed: Double = 0.0, val touchdown: V3? = null,
        val yaw: Float = 0f, val sideways: Boolean = false,
    )

    /** [land]: a landing spot (feet position); a pitch that touches down gently right at it wins over everything else */
    fun command(state: FlightState, route: List<V3>, world: FlightWorld, land: V3? = null): FlightCommand {
        val aim = RouteAhead.aim(state, route, world, params)
        val yaw = yawTo(state.pos, aim)
        val compYaw = if (params.landing) yaw else FlightModel.compensateSlipYaw(state.motion, yaw)
        val direct = pitchTo(state.pos, aim)
        val pitches = candidates(direct)
        val baseYaws = if (kotlin.math.abs(FlightModel.wrapDegrees(compYaw - yaw)) > 1.5f) {
            listOf(compYaw, yaw)
        } else {
            listOf(yaw)
        }
        var trials = baseYaws.flatMap { y -> pitches.map { simulate(state, y, it, world, aim, state.boostTicks) } }
        if (land != null) touchdown(state, yaw, pitches, world, land)?.let { return FlightCommand(it.yaw, it.pitch, false) }
        var clear = trials.filter { it.hitAt < 0 }
        // Landing: coming down gently anywhere beats a rocket; a crash into terrain never does
        val gentle = if (params.landing) trials.filter { it.touchdown != null } else emptyList()
        if (clear.isEmpty() && gentle.isEmpty()) {
            escape(state, yaw, pitches, world, aim)?.let { return it }
            val banked = AVOID_TURNS.flatMap { turn ->
                val y = FlightModel.wrapDegrees(yaw + turn)
                pitches.map { simulate(state, y, it, world, aim, state.boostTicks) }
            }
            val bankedClear = banked.filter { it.hitAt < 0 }
            if (bankedClear.isNotEmpty()) {
                trials = banked
                clear = bankedClear
            }
        }
        val chosen = when {
            // Landing: every pitch comes down somewhere; of the gentle ones, the one nearest the spot
            clear.isEmpty() && gentle.isNotEmpty() -> gentle.maxBy { it.progress }
            // Nothing clears: the one that hits latest buys the most time to replan
            clear.isEmpty() -> trials.maxBy { it.hitAt }
            // Landing: the glide line to the spot, as near as terrain allows (closing distance fastest means diving)
            params.landing -> clear.minBy { kotlin.math.abs(it.pitch - direct) }
            else ->
                clear.sortedByDescending { it.progress }.take(MARGIN_CHECKED)
                    .maxBy { it.progress - MARGIN_PENALTY * marginTicks(it.path, world) }
        }
        // A crash is running into terrain sideways; touching down on a floor is not one
        val crash = if (chosen.hitAt >= 0 && chosen.sideways) chosen.hitSpeed else 0.0
        return FlightCommand(chosen.yaw, chosen.pitch, shouldBoost(state, chosen.yaw, chosen.pitch, world, aim), crash)
    }

    /**
     * Horizontal speed lost on running into terrain sideways within the simulated ticks at the current
     * look (vanilla's fly-into-wall damage); 0 when clear or when the glide just touches down on a floor
     */
    fun predictedCrash(state: FlightState, world: FlightWorld): Double {
        var pos = state.pos
        var motion = state.motion
        val look = FlightModel.look(state.yaw, state.pitch)
        for (tick in 0 until params.simTicks) {
            motion = if (tick < state.boostTicks) {
                FlightModel.boostedStep(motion, look, state.yaw, state.pitch)
            } else {
                FlightModel.step(motion, state.yaw, state.pitch)
            }
            if (Hitbox.hitsSideways(world, pos, motion)) return motion.horizontalLength()
            if (Hitbox.hits(world, pos, motion, HARD_GROW)) return 0.0
            pos += motion
        }
        return 0.0
    }

    /**
     * The take-off look whose rocket stays clear of terrain: steeper at the same heading first, then
     * straight up, then turned aside, then shallower under a low roof (a cave, a portal hut); null when
     * every look would carry the player into a block
     */
    fun takeoffLook(state: FlightState, yaw: Float, world: FlightWorld): FlightCommand? {
        val looks = TAKEOFF_PITCHES.map { yaw to it } + (yaw to STRAIGHT_UP) +
            TAKEOFF_TURNS.flatMap { turn -> TAKEOFF_PITCHES.map { yaw + turn to it } } +
            (listOf(0f) + TAKEOFF_TURNS).flatMap { turn -> SHALLOW_TAKEOFF_PITCHES.map { yaw + turn to it } }
        return looks.firstOrNull { (y, p) -> boostClear(state, y, p, world) }?.let { (y, p) -> FlightCommand(y, p, true) }
    }

    /** A rocket now, at (yaw, pitch), keeps the flight clear of terrain while it burns */
    fun boostClear(state: FlightState, yaw: Float, pitch: Float, world: FlightWorld): Boolean =
        simulate(state, yaw, pitch, world, state.pos, ROCKET_TICKS).hitAt < 0

    /** A glide (with any burning rocket) at (yaw, pitch) stays clear of terrain and above minSafeY over simTicks */
    fun glideClear(state: FlightState, yaw: Float, pitch: Float, world: FlightWorld): Boolean =
        simulate(state, yaw, pitch, world, state.pos, state.boostTicks).hitAt < 0

    private fun simulate(state: FlightState, yaw: Float, pitch: Float, world: FlightWorld, aim: V3, boostTicks: Int): Trial {
        var pos = state.pos
        var motion = state.motion
        val look = FlightModel.look(yaw, pitch)
        val start = (aim - pos).length()
        var closest = start
        val path = ArrayList<V3>(params.simTicks)
        for (tick in 0 until params.simTicks) {
            motion = if (tick < boostTicks) FlightModel.boostedStep(motion, look, yaw, pitch) else FlightModel.step(motion, yaw, pitch)
            if (pos.y + motion.y < params.minSafeY) {
                return Trial(pitch, tick, start - closest, path, motion.horizontalLength(), touchdown = null, yaw = yaw, sideways = false)
            }
            if (Hitbox.hits(world, pos, motion, HARD_GROW)) {
                val down = V3(pos.x + motion.x, pos.y, pos.z + motion.z)
                val sideways = Hitbox.hitsSideways(world, pos, motion)
                val gentle = motion.y > -SAFE_DESCENT && !sideways && Hitbox.landsSafely(world, down, -motion.y + HARD_GROW)
                val touchdown = if (gentle) down else null
                return Trial(pitch, tick, start - closest, path, motion.horizontalLength(), touchdown, yaw, sideways)
            }
            pos += motion
            path += pos
            closest = minOf(closest, (aim - pos).length())
        }
        return Trial(pitch, -1, start - closest + SPEED_WEIGHT * motion.length(), path, yaw = yaw)
    }

    /** The look that comes down gently nearest [spot] (turning a little helps against sideways drift); null when none is close */
    private fun touchdown(state: FlightState, yaw: Float, pitches: List<Float>, world: FlightWorld, spot: V3): Trial? {
        if (V3(state.pos.x - spot.x, 0.0, state.pos.z - spot.z).length() > TOUCHDOWN_SEARCH) return null
        return TOUCHDOWN_TURNS.flatMap { turn -> pitches.map { simulate(state, yaw + turn, it, world, spot, state.boostTicks) } }
            .mapNotNull { t -> t.touchdown?.let { t to V3(it.x - spot.x, 0.0, it.z - spot.z).length() } }
            .filter { (t, d) -> d < TOUCHDOWN_RADIUS && t.touchdown!!.y > spot.y - 1 }
            .minByOrNull { it.second }?.first
    }

    private fun marginTicks(path: List<V3>, world: FlightWorld): Int =
        path.withIndex().count { (i, p) -> i % 2 == 0 && Hitbox.hits(world, p, V3.ZERO, params.margin) }

    /**
     * Every glide hits terrain (a stall, a bump): the best pitch a rocket clears, using the reserve if
     * need be (it is kept for landing, and a crash is worse); null without fireworks or with none clear.
     */
    private fun escape(state: FlightState, yaw: Float, pitches: List<Float>, world: FlightWorld, aim: V3): FlightCommand? {
        if (state.fireworks <= 0 || state.boostTicks > 0) return null
        // Climb or fly level away from it: a rocket dive is never a way out
        val yaws = listOf(yaw) + AVOID_TURNS.map { FlightModel.wrapDegrees(yaw + it) }
        for (candYaw in yaws) {
            val best = pitches.filter { it <= 0f }
                .map { simulate(state, candYaw, it, world, aim, ROCKET_TICKS) }
                .filter { it.hitAt < 0 }
                .maxByOrNull { it.progress }
            if (best != null) return FlightCommand(candYaw, best.pitch, true)
        }
        return null
    }

    /** Below cruise speed, above the reserve, no rocket burning, and the boosted flight stays clear */
    private fun shouldBoost(state: FlightState, yaw: Float, pitch: Float, world: FlightWorld, aim: V3): Boolean {
        if (state.boostTicks > 0 || state.fireworks <= params.reserve || state.motion.length() >= params.cruiseSpeed) return false
        return simulate(state, yaw, pitch, world, aim, ROCKET_TICKS).hitAt < 0
    }

    private fun candidates(direct: Float): List<Float> {
        val near = (0..NEAR_STEPS).flatMap { i -> listOf(direct - i * NEAR_STEP, direct + i * NEAR_STEP) }
        val wide = (-90..90 step 10).map { it.toFloat() }
        return (near + wide).map { it.coerceIn(-90f, 90f) }.distinct()
    }

    companion object {
        private const val NEAR_STEP = 2f
        private const val NEAR_STEPS = 20
        private const val MARGIN_CHECKED = 5
        private const val MARGIN_PENALTY = 0.5
        private const val SPEED_WEIGHT = 0.1
        private const val HARD_GROW = 0.01
        /** Falling slower than this (blocks per tick) a touchdown deals no fall damage (vanilla resets the fall below 0.5) */
        private const val SAFE_DESCENT = 0.5
        private const val TOUCHDOWN_RADIUS = 1.2
        /** Touchdowns are looked for this close to the spot (blocks, horizontally) */
        private const val TOUCHDOWN_SEARCH = 16.0
        private val TOUCHDOWN_TURNS = listOf(0f, 10f, -10f, 20f, -20f, 35f, -35f)
        private val AVOID_TURNS = listOf(15f, -15f, 30f, -30f, 50f, -50f)
        /** A flight-duration-1 rocket boosts for at least about this many ticks */
        const val ROCKET_TICKS = 20
        private const val LINGERING_BOOST = 5
        private const val STRAIGHT_UP = -90f
        private val TAKEOFF_PITCHES = listOf(-30f, -45f, -60f, -75f)
        private val SHALLOW_TAKEOFF_PITCHES = listOf(-20f, -10f, 0f)
        private val TAKEOFF_TURNS = listOf(45f, -45f, 90f, -90f, 135f, -135f, 180f)

        /**
         * Ticks a rocket used [sinceRocket] ticks ago still pushes for; [rocketAttached]: one is attached to the player now.
         * A longer-burning rocket (flight duration 2–3), or any rocket on a slow server, pushes past the usual
         * [ROCKET_TICKS]: while one is attached it counts a few ticks more, looked at again every tick
         */
        fun boostLeft(sinceRocket: Int, rocketAttached: Boolean): Int = when {
            sinceRocket < ROCKET_TICKS -> ROCKET_TICKS - sinceRocket
            rocketAttached -> LINGERING_BOOST
            else -> 0
        }

        fun yawTo(from: V3, to: V3): Float = Math.toDegrees(atan2(-(to.x - from.x), to.z - from.z)).toFloat()

        fun pitchTo(from: V3, to: V3): Float {
            val d = to - from
            return (-Math.toDegrees(atan2(d.y, sqrt(d.x * d.x + d.z * d.z)))).toFloat()
        }
    }
}

/** The point the controller aims at: along the route from the nearest point, as far as the hitbox can fly straight */
internal object RouteAhead {
    private const val SPACING = 2.0

    fun aim(state: FlightState, route: List<V3>, world: FlightWorld, params: FlightParams): V3 {
        if (route.isEmpty()) return state.pos + state.motion
        val reach = params.lookahead * (state.motion.length() / params.cruiseSpeed).coerceIn(0.5, 1.5)
        val ahead = pointsAhead(state.pos, route, reach)
        // The first point is the player's own projection on the route; with nothing in clear sight (grazing a
        // block) the next point along the route, never the player's own position
        val further = ahead.drop(1)
        return further.lastOrNull { Hitbox.clearLine(world, state.pos, it, 0.0) } ?: further.firstOrNull() ?: route.last()
    }

    /** Points every [SPACING] blocks along the route, from the nearest point on it to [reach] blocks further */
    private fun pointsAhead(pos: V3, route: List<V3>, reach: Double): List<V3> {
        if (route.size == 1) return route
        val (leg, projection) = nearestOnRoute(pos, route)
        val rest = listOf(projection) + route.subList(leg + 1, route.size)
        val out = arrayListOf(projection)
        var travelled = 0.0
        for (i in 0 until rest.lastIndex) {
            val a = rest[i]
            val d = rest[i + 1] - a
            val length = d.length()
            var t = SPACING
            while (t < length && travelled + t <= reach) {
                out += a + d * (t / length)
                t += SPACING
            }
            travelled += length
            if (travelled > reach) break
            out += rest[i + 1]
        }
        return out
    }

    /** The leg nearest to [pos] and the nearest point on it: on a long leg the nearest corner can lie far behind */
    private fun nearestOnRoute(pos: V3, route: List<V3>): Pair<Int, V3> {
        var best = 0 to route.first()
        var bestDistance = Double.MAX_VALUE
        for (i in 0 until route.lastIndex) {
            val a = route[i]
            val d = route[i + 1] - a
            val lengthSqr = d.lengthSqr()
            val t = if (lengthSqr == 0.0) 0.0 else (dot(pos - a, d) / lengthSqr).coerceIn(0.0, 1.0)
            val point = a + d * t
            val distance = (point - pos).lengthSqr()
            if (distance < bestDistance) {
                bestDistance = distance
                best = i to point
            }
        }
        return best
    }

    private fun dot(a: V3, b: V3) = a.x * b.x + a.y * b.y + a.z * b.z
}
