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

package net.ccbluex.liquidbounce.frankenstein.baritone

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * The "High load" profile for busy servers (anarchy): shorter path calculations, fewer cached
 * block-scan results and rarer mine rescans. Switching back restores what it replaced.
 */
object BaritoneLoadProfile {

    val HIGH_LOAD: Map<String, String> = linkedMapOf(
        // Path calculation time per segment (defaults 500 / 2000 ms)
        "primaryTimeoutMS" to "250",
        "failureTimeoutMS" to "1000",
        // Planning the next segment while walking (defaults 4000 / 5000 ms)
        "planAheadPrimaryTimeoutMS" to "2000",
        "planAheadFailureTimeoutMS" to "2500",
        // Fewer known block positions taken from the cache per mine scan (default 10)
        "maxCachedWorldScanCount" to "5",
        // Mine rescans every 10 ticks instead of 5
        "mineGoalUpdateInterval" to "10",
        // Give up sooner when the path runs into unloaded chunks (default 50)
        "pathingMaxChunkBorderFetch" to "25"
    )

    /**
     * Applies or reverts [overrides] (the profile by default). [saved] holds the values they
     * replaced; it is filled on the first apply only, so applying twice still restores the user's
     * own values.
     */
    fun apply(
        highLoad: Boolean,
        read: (String) -> String?,
        write: (String, String) -> Unit,
        saved: MutableMap<String, String>,
        overrides: Map<String, String> = HIGH_LOAD
    ) {
        if (highLoad) {
            for ((name, value) in overrides) {
                if (name !in saved) read(name)?.let { saved[name] = it }
                write(name, value)
            }
        } else {
            for ((name, value) in saved) write(name, value)
            saved.clear()
        }
    }

    private val gson = Gson()
    private val mapType = object : TypeToken<Map<String, String>>() {}.type

    fun encode(values: Map<String, String>): String = gson.toJson(values)

    fun decode(text: String): Map<String, String> {
        if (text.isBlank()) return emptyMap()
        return runCatching { gson.fromJson<Map<String, String>>(text, mapType) }.getOrNull().orEmpty()
    }
}
