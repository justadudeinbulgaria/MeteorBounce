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

/**
 * Baritone setting overrides from rules (Planning, module links, situation), kept reversible.
 * Each desired setting is a function of its base value (e.g. "twice the timeout"). A value someone
 * else changed while overridden becomes the new base (the override applies to it again); on removal
 * a setting is restored only if it still holds the value we wrote, so a change made by hand is kept.
 */
object Overrides {

    data class State(val applied: Map<String, String>, val original: Map<String, String>) {
        companion object {
            val EMPTY = State(emptyMap(), emptyMap())
        }
    }

    data class Result(val writes: Map<String, String>, val state: State)

    /** One desired map from named layers: [order] first (a later layer wins a setting), then any others */
    fun merge(layers: Map<String, Map<String, (String) -> String>>, order: List<String>): Map<String, (String) -> String> {
        val merged = LinkedHashMap<String, (String) -> String>()
        (order.filter { it in layers } + layers.keys.filter { it !in order }).forEach { merged.putAll(layers.getValue(it)) }
        return merged
    }

    fun reconcile(desired: Map<String, (String) -> String>, current: (String) -> String?, state: State): Result {
        val writes = LinkedHashMap<String, String>()
        val applied = HashMap<String, String>()
        val original = HashMap<String, String>()

        for ((name, valueFor) in desired) {
            val now = current(name) ?: continue
            val ours = state.applied[name]
            val base = if (ours != null && now == ours) state.original.getValue(name) else now
            val value = valueFor(base)
            if (value != now) writes[name] = value
            applied[name] = value
            original[name] = base
        }

        for ((name, ours) in state.applied) {
            if (name in desired) continue
            if (current(name) == ours) writes[name] = state.original.getValue(name)
        }

        return Result(writes, State(applied, original))
    }

    /**
     * Reconciles and writes. Baritone may store a value in its own form (block lists lose the
     * `minecraft:` namespace): the form it reads back is remembered and used from then on, so the
     * setting is neither rewritten every time nor mistaken for a change made by hand.
     */
    class Applier(private val current: (String) -> String?, private val write: (String, String) -> Unit) {

        private val storedAs = HashMap<Pair<String, String>, String>()

        fun reconcile(desired: Map<String, (String) -> String>, state: State): State {
            val asStored = desired.mapValues { (name, valueFor) ->
                { base: String -> valueFor(base).let { storedAs[name to it] ?: it } }
            }
            val result = reconcile(asStored, current, state)
            val applied = HashMap(result.state.applied)
            for ((name, value) in result.writes) {
                write(name, value)
                val back = current(name) ?: continue
                if (back == value) continue
                storedAs[name to value] = back
                if (name in applied) applied[name] = back
            }
            return result.state.copy(applied = applied)
        }
    }
}
