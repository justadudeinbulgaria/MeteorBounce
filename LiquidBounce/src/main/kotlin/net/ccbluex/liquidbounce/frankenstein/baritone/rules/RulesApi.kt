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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

/** Checks rules sent by the UI or an import before they replace the current ones */
object RulesApi {
    fun validate(json: String): Result<RulesState> = RuleCodec.decode(json).mapCatching { state ->
        require(state.profiles.any { it.name == state.active }) { "Active profile '${state.active}' does not exist" }
        require(state.profiles.map { it.name }.toSet().size == state.profiles.size) { "Two profiles share a name" }
        for (builtIn in Profiles.builtIns) {
            require(state.profiles.any { it.name == builtIn.name }) { "Built-in profile '${builtIn.name}' cannot be removed" }
        }
        for ((dimension, profile) in state.perDimension) {
            require(state.profiles.any { it.name == profile }) { "Profile '$profile' for $dimension does not exist" }
        }
        state.profiles.forEach(RuleChecks::check)
        state
    }

    /** [name] made the active profile (any letter case) */
    fun withActive(state: RulesState, name: String): Result<RulesState> {
        val profile = state.profiles.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return Result.failure(IllegalArgumentException(
                "No profile named '$name'; profiles: ${state.profiles.joinToString { it.name }}"))
        return Result.success(state.copy(active = profile.name))
    }

    /** A user zone around a point; its id follows its name so adding the same name replaces it */
    fun zoneAt(name: String, dimension: String, x: Int, y: Int, z: Int, radius: Int, mode: ZoneMode, cost: Double) =
        Zone.sphere("user-${name.lowercase()}", name, dimension, x, y, z, radius, mode, cost)

    /** [zone] added to the profile in effect in [dimension], replacing a zone with the same name */
    fun withZone(state: RulesState, zone: Zone, dimension: String): RulesState =
        mapProfile(state, Profiles.activeFor(state, dimension).name) { rules ->
            rules.copy(zones = rules.zones.filterNot { it.name.equals(zone.name, ignoreCase = true) } + zone)
        }

    /** The profile in effect in [dimension] without zones named [name]; null when it has none */
    fun withoutZone(state: RulesState, name: String, dimension: String): RulesState? {
        val profile = Profiles.activeFor(state, dimension)
        if (profile.rules.zones.none { it.name.equals(name, ignoreCase = true) }) return null
        return mapProfile(state, profile.name) { rules -> rules.copy(zones = rules.zones.filterNot { it.name.equals(name, ignoreCase = true) }) }
    }

    /** [zone] added to the active profile, replacing a zone with the same name */
    fun withZone(state: RulesState, zone: Zone): RulesState = withZone(state, zone, NO_DIMENSION)

    /** The active profile without zones named [name]; null when it has none */
    fun withoutZone(state: RulesState, name: String): RulesState? = withoutZone(state, name, NO_DIMENSION)

    private const val NO_DIMENSION = ""

    private fun mapProfile(state: RulesState, name: String, change: (RuleSet) -> RuleSet) = state.copy(profiles = state.profiles.map {
        if (it.name == name) it.copy(rules = change(it.rules)) else it
    })
}
