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

import net.ccbluex.liquidbounce.LiquidBounce.logger
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService

/**
 * Applies the rule layers' Baritone overrides (Planning, block rules, module links and situation,
 * High load) through [Overrides]. Layers are merged in [ORDER]; a later layer wins for the same setting. The state
 * (what we wrote and what it replaced) is saved, so a crash cannot strand an override.
 */
object RuleOverrides {

    private val layers = LinkedHashMap<String, Map<String, (String) -> String>>()

    internal const val WALK_ONLY_LAYER = "walkOnly"

    /** Merge order; a later layer wins a setting (walkOnly overrides every other layer) */
    private val ORDER = listOf("planning", "blocks", "awareness", "recovery", "load", WALK_ONLY_LAYER)

    private val applier = Overrides.Applier(BaritoneService::getSetting) { name, value ->
        BaritoneService.setSetting(name, value).onFailure { logger.warn("[Baritone] Could not set {}: {}", name, it.message) }
    }

    @Volatile
    var state: Overrides.State = Overrides.State.EMPTY
        private set

    /** Saves [state] (set by ModuleBaritone) */
    var onChange: (Overrides.State) -> Unit = {}

    /** Layer names and the settings each one overrides, for the debug route */
    val layerSettings: Map<String, Set<String>>
        @Synchronized get() = layers.mapValues { it.value.keys.toSet() }

    /** Layers change on the game thread and from settings changes (other threads) */
    @Synchronized
    fun setLayer(name: String, overrides: Map<String, (String) -> String>) {
        layers[name] = overrides
    }

    /** Evaluates active override layers for [settingName] starting from [baseValue], even without Baritone loaded. */
    @Synchronized
    fun resolveDesired(settingName: String, baseValue: String): String {
        val desired = Overrides.merge(layers, ORDER)
        return desired[settingName]?.invoke(baseValue) ?: baseValue
    }

    fun restore(saved: Overrides.State) {
        state = saved
    }

    @Synchronized
    fun reconcile() {
        if (!BaritoneService.available) return
        val desired = Overrides.merge(layers, ORDER)
        val next = applier.reconcile(desired, state)
        if (next != state) {
            state = next
            onChange(state)
        }
    }
}
