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
import net.wurstclient.addons.WurstAddonFolderLoader
import java.util.Locale
import meteordevelopment.meteorclient.addons.AddonManager as MeteorAddonManager
import net.wurstclient.addons.AddonManager as WurstAddonManager

/**
 * The add-ons loaded into this session, for `.mb addons`, the bridge status API,
 * and `GET /api/v1/client/addons`.
 *
 * - LiquidBounce add-ons are Fabric mods in `mods/` with a `liquidbounce` entrypoint.
 * - Meteor add-ons are jars in `mods/` with a `meteor` entrypoint, or jars in `meteor-addons/`.
 * - Wurst add-ons are jars in `mods/` with a `wurst` entrypoint, or jars in `wurst-addons/`.
 */
object AddonInventory {

    /**
     * [detail] is the version for LiquidBounce add-ons, the authors for Meteor add-ons,
     * and the version/authors summary for Wurst add-ons.
     */
    data class Entry(
        val id: String,
        val name: String,
        val detail: String,
        val state: String,
    )

    data class FailureEntry(
        val ecosystem: String,
        val id: String,
        val name: String,
        val source: String,
        val stage: String,
        val error: String,
    )

    data class AddonInventorySnapshot(
        val liquidbounce: List<Entry>,
        val meteor: List<Entry>,
        val wurst: List<Entry>,
        val baritone: Entry?,
        val failed: List<FailureEntry>,
    )

    fun liquidBounceAddons(): List<Entry> = runCatching {
        AddonManager.addons.map { addon ->
            Entry(addon.id, addon.displayName, addon.version, addon.state.name)
        }
    }.getOrDefault(emptyList())

    /** The Baritone in use: the bundled copy or the user's own; null when there is none. */
    fun baritone(): Entry? = runCatching {
        val status = BaritoneService.status
        if (status.source == BaritoneStatus.Source.NONE) {
            null
        } else {
            Entry(
                BaritoneService.modId ?: "baritone",
                "Baritone",
                BaritoneService.version ?: "",
                if (status.available) status.source.name else "FAILED"
            )
        }
    }.getOrNull()

    fun meteorAddons(): List<Entry> = runCatching {
        MeteorAddonManager.ADDONS
            .filter { it !== MeteorClient.ADDON }
            .map { addon ->
                val id = runCatching { addon.getPackage() }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: MeteorAddonManager.getAddonId(addon)
                    ?: addon.name
                    ?: "unknown"
                val name = addon.name?.takeIf { it.isNotBlank() } ?: id
                Entry(id, name, addon.authors?.joinToString().orEmpty(), "LOADED")
            }
    }.getOrDefault(emptyList())

    fun wurstAddons(): List<Entry> = runCatching {
        val combined = buildList {
            runCatching { addAll(WurstAddonManager.getAddons()) }
            runCatching { addAll(WurstAddonFolderLoader.getLoadedAddons()) }
        }
        val seen = HashSet<String>()
        val entries = ArrayList<Entry>(combined.size)
        for (addon in combined) {
            val id = addon.id?.takeIf { it.isNotBlank() } ?: addon.javaClass.name
            val dedupKey = "${id.lowercase(Locale.ROOT)}:${addon.javaClass.name}"
            if (!seen.add(dedupKey)) continue
            val name = addon.name?.takeIf { it.isNotBlank() } ?: id
            entries.add(Entry(id, name, formatWurstDetail(addon.version, addon.authors), "LOADED"))
        }
        entries
    }.getOrDefault(emptyList())

    fun failedMeteorAddons(): List<FailureEntry> = runCatching {
        MeteorAddonManager.FAILED_ADDONS.map { failure ->
            FailureEntry(
                ecosystem = "meteor",
                id = failure.id(),
                name = failure.name(),
                source = failure.source(),
                stage = failure.stage(),
                error = failure.error(),
            )
        }
    }.getOrDefault(emptyList())

    fun failedWurstAddons(): List<FailureEntry> = runCatching {
        WurstAddonFolderLoader.getFailedAddons().map { failure ->
            FailureEntry(
                ecosystem = "wurst",
                id = failure.id(),
                name = failure.name(),
                source = failure.source(),
                stage = failure.stage(),
                error = failure.error(),
            )
        }
    }.getOrDefault(emptyList())

    fun failedAddons(): List<FailureEntry> = failedMeteorAddons() + failedWurstAddons()

    fun snapshot(): AddonInventorySnapshot = AddonInventorySnapshot(
        liquidbounce = liquidBounceAddons(),
        meteor = meteorAddons(),
        wurst = wurstAddons(),
        baritone = baritone(),
        failed = failedAddons(),
    )

    private fun formatWurstDetail(version: String?, authors: Array<out String?>?): String {
        val cleanVersion = version?.trim()?.takeIf { it.isNotEmpty() && !it.equals("unknown", ignoreCase = true) }
        val authorList = ArrayList<String>()
        if (authors != null) {
            for (author in authors) {
                val trimmed = author?.trim()
                if (!trimmed.isNullOrEmpty()) authorList.add(trimmed)
            }
        }
        val cleanAuthors = if (authorList.isEmpty()) null else authorList.joinToString(", ")
        return when {
            cleanVersion != null && cleanAuthors != null -> "$cleanVersion ($cleanAuthors)"
            cleanVersion != null -> cleanVersion
            cleanAuthors != null -> cleanAuthors
            else -> ""
        }
    }
}
