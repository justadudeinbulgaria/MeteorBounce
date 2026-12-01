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

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesService
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos

/**
 * Coming down: a safe spot (near the goal when arriving, within glide reach otherwise), flown to by
 * [LandingApproach]; a spot that falls out of reach is dropped and another one searched for.
 */
internal class PilotLanding {
    var spot: BlockPos? = null
        private set
    private var glide = FlightController(FlightParams(cruiseSpeed = 0.0))
    private val approach = LandingApproach()
    private var searchedAt = 0L

    fun reset(minSafeY: Double = Double.NEGATIVE_INFINITY) {
        spot = null
        glide = FlightController(FlightParams(cruiseSpeed = 0.0, minSafeY = minSafeY))
    }

    fun command(player: LocalPlayer, goal: BlockPos, arriving: Boolean, state: FlightState): FlightCommand? {
        val level = mc.level ?: return null
        val pos = position(player)
        val world = PilotWorld.flight(level)
        val target = spot ?: find(player, goal, arriving)?.also { spot = it }
        if (target != null) {
            approach.command(state, V3(target.x + 0.5, target.y.toDouble(), target.z + 0.5), world)?.let { return it }
            // Out of reach now (sunk below it, or too far with no rocket left): look for another
            spot = null
        }
        // Nothing safe found yet: glide on and look again
        val ahead = V3(player.deltaMovement.x, 0.0, player.deltaMovement.z) * AHEAD_TICKS
        return glide.command(state, listOf(pos, pos + ahead), world)
    }

    private fun find(player: LocalPlayer, goal: BlockPos, arriving: Boolean): BlockPos? {
        val now = System.currentTimeMillis()
        if (now - searchedAt < SEARCH_INTERVAL_MS) return null
        searchedAt = now
        val level = mc.level ?: return null
        val near = arriving && horizontalDistance(player, goal) < PilotMachine.LAND_DISTANCE * 2
        val zones = if (RulesService.groups.zones) {
            RulesService.activeProfile.rules.zones.filter { it.enabled && it.dimension == RulesService.dimension }
        } else {
            emptyList()
        }
        val blocked = { x: Int, y: Int, z: Int -> zones.any { it.contains(x, y, z) } }
        if (near) return LandingSearch.find(goal.x, goal.z, player.blockY, level.minY, PilotWorld.ground(level), blocked)
        // Coming down early (stopped, paused, out of rockets): the nearest safe spot around, as far as a glide
        // (and the reserve rockets) can reach — over the lava sea, the shore may be to the side or behind
        val reach = ((player.y - level.minY) * LandingApproach.GLIDE_RATIO + PilotItems.fireworks(player) * ROCKET_REACH)
            .toInt().coerceIn(MIN_SEARCH, MAX_SEARCH)
        return LandingSearch.find(player.blockX, player.blockZ, player.blockY, level.minY, PilotWorld.ground(level), blocked, reach)
    }

    private companion object {
        const val AHEAD_TICKS = 20.0
        const val SEARCH_INTERVAL_MS = 1_000L
        /** Extra search radius per reserve rocket */
        const val ROCKET_REACH = 16.0
        const val MIN_SEARCH = 16
        /** Bounds the search's block lookups (it runs on the game thread, at most once a second) */
        const val MAX_SEARCH = 48
    }
}
