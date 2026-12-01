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

import net.minecraft.client.player.LocalPlayer
import java.util.concurrent.ConcurrentHashMap

/** A module's contribution to the local player's simulation; null while it changes nothing (spec §6.5). */
internal fun interface SimOverrideProvider {
    fun overridesFor(player: LocalPlayer): SimOverrides?
}

/**
 * Merges provider answers; [ProviderOverrides.excused] holds the exact module name of each provider that returned a
 * value, so LiquidBounce's `Step` never excuses `Step - Meteor` or `Step - Wurst`, whose movement is not modelled.
 */
internal fun mergeProviderResults(results: List<Pair<String, SimOverrides?>>): ProviderOverrides {
    var merged = SimOverrides.NONE
    val excused = HashSet<String>()
    for ((name, overrides) in results) {
        if (overrides == null) continue
        merged = merged.overlaidBy(overrides)
        excused += name
    }
    return ProviderOverrides(merged, excused)
}

/** ModuleStep's rule: Instant mode with no pending wait is exactly a taller step, which native can model. */
internal fun stepInstantOverride(instantRunning: Boolean, ticksWait: Int, height: Float): SimOverrides? =
    if (instantRunning && ticksWait == 0) SimOverrides(stepHeight = height) else null

/**
 * CriticalsJump's rule: the module changes only its own pending auto-jump ([adjustNextJump], set with an enemy in
 * range and cleared by the jump), so only that jump is modelled at [height]; player-initiated jumps stay 0.42.
 */
internal fun criticalsJumpOverride(running: Boolean, active: Boolean, adjustNextJump: Boolean, height: Float): SimOverrides? =
    if (running && active && adjustNextJump) SimOverrides(jumpImpulse = height) else null

internal object SimOverrideProviders {
    private val providers = ConcurrentHashMap<String, SimOverrideProvider>()

    fun register(name: String, provider: SimOverrideProvider) {
        providers[name] = provider
    }

    fun collect(player: LocalPlayer): ProviderOverrides =
        mergeProviderResults(providers.map { (name, provider) -> name to provider.overridesFor(player) })
}
