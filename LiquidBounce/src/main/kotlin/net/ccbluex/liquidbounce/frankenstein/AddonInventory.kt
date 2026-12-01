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

package net.ccbluex.liquidbounce.frankenstein

import meteordevelopment.meteorclient.MeteorClient
import net.ccbluex.liquidbounce.features.addon.AddonManager
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneStatus
import meteordevelopment.meteorclient.addons.AddonManager as MeteorAddonManager

/**
 * The add-ons loaded into this session, for `.mb addons` and the bridge status API.
 *
 * - LiquidBounce add-ons are Fabric mods in `mods/` with a `liquidbounce` entrypoint.
 * - Meteor add-ons are jars in `mods/` with a `meteor` entrypoint, or jars in `meteor-addons/`.
 */
object AddonInventory {

    /** [detail] is the version for LiquidBounce add-ons and the authors for Meteor add-ons. */
    data class Entry(val id: String, val name: String, val detail: String, val state: String)

    fun liquidBounceAddons(): List<Entry> = AddonManager.addons.map { addon ->
        Entry(addon.id, addon.displayName, addon.version, addon.state.name)
    }

    /** The Baritone in use: the bundled copy or the user's own; null when there is none. */
    fun baritone(): Entry? {
        val status = BaritoneService.status
        if (status.source == BaritoneStatus.Source.NONE) return null
        return Entry(
            BaritoneService.modId ?: "baritone",
            "Baritone",
            BaritoneService.version ?: "",
            if (status.available) status.source.name else "FAILED"
        )
    }

    fun meteorAddons(): List<Entry> = runCatching {
        MeteorAddonManager.ADDONS
            .filter { it !== MeteorClient.ADDON }
            .map { addon -> Entry(addon.getPackage(), addon.name, addon.authors?.joinToString() ?: "", "LOADED") }
    }.getOrDefault(emptyList())
}
