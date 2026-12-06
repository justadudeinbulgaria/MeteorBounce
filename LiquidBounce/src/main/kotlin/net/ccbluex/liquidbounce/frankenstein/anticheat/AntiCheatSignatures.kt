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

package net.ccbluex.liquidbounce.frankenstein.anticheat

import java.util.Locale

/**
 * Static anti-cheat brand, payload channel, command, plugin, chat, and server host signatures.
 */
internal object AntiCheatSignatures {

    private val bukkitBrandTokens = listOf(
        "paper", "spigot", "purpur", "folia", "leaf", "pufferfish", "bukkit", "tuinity", "airplane"
    )
    private val proxyBrandTokens = listOf("velocity", "bungeecord", "waterfall")
    private val vanillaBrandTokens = listOf("vanilla", "fabric", "quilt", "neoforge", "forge")

    val brandAcMatchers = listOf(
        "grim" to AntiCheatProfile.GRIM_AC,
        "vulcan" to AntiCheatProfile.VULCAN,
        "polar" to AntiCheatProfile.POLAR,
        "intave" to AntiCheatProfile.INTAVE,
        "matrix" to AntiCheatProfile.MATRIX,
        "spartan" to AntiCheatProfile.SPARTAN,
        "hypixel" to AntiCheatProfile.HYPIXEL
    )

    private val channelMatchers = listOf(
        "grimac" to AntiCheatProfile.GRIM_AC,
        "grim" to AntiCheatProfile.GRIM_AC,
        "vulcan" to AntiCheatProfile.VULCAN,
        "matrix" to AntiCheatProfile.MATRIX,
        "intave" to AntiCheatProfile.INTAVE,
        "polar" to AntiCheatProfile.POLAR,
        "nocheatplus" to AntiCheatProfile.NCP,
        "ncp" to AntiCheatProfile.NCP,
        "spartan" to AntiCheatProfile.SPARTAN,
        "karhu" to AntiCheatProfile.KARHU,
        "verus" to AntiCheatProfile.VERUS,
        "themis" to AntiCheatProfile.NCP,
        "hypixel" to AntiCheatProfile.HYPIXEL
    )

    val commandMatchers = mapOf(
        "grim" to AntiCheatProfile.GRIM_AC,
        "grimac" to AntiCheatProfile.GRIM_AC,
        "grimalerts" to AntiCheatProfile.GRIM_AC,
        "ncp" to AntiCheatProfile.NCP,
        "nocheatplus" to AntiCheatProfile.NCP,
        "updatedncp" to AntiCheatProfile.NCP,
        "anticheatreloaded" to AntiCheatProfile.NCP,
        "themis" to AntiCheatProfile.NCP,
        "vulcan" to AntiCheatProfile.VULCAN,
        "vulcanalerts" to AntiCheatProfile.VULCAN,
        "matrix" to AntiCheatProfile.MATRIX,
        "matrixac" to AntiCheatProfile.MATRIX,
        "intave" to AntiCheatProfile.INTAVE,
        "intaveac" to AntiCheatProfile.INTAVE,
        "polar" to AntiCheatProfile.POLAR,
        "polarac" to AntiCheatProfile.POLAR,
        "spartan" to AntiCheatProfile.SPARTAN,
        "spartanac" to AntiCheatProfile.SPARTAN,
        "karhu" to AntiCheatProfile.KARHU,
        "karhuac" to AntiCheatProfile.KARHU,
        "verus" to AntiCheatProfile.VERUS,
        "verusac" to AntiCheatProfile.VERUS,
        "watchdog" to AntiCheatProfile.HYPIXEL,
        "watchdogreport" to AntiCheatProfile.HYPIXEL,
        "wdr" to AntiCheatProfile.HYPIXEL
    )

    val pluginMatchers = mapOf(
        "grimac" to AntiCheatProfile.GRIM_AC,
        "grim" to AntiCheatProfile.GRIM_AC,
        "nocheatplus" to AntiCheatProfile.NCP,
        "ncp" to AntiCheatProfile.NCP,
        "updatednocheatplus" to AntiCheatProfile.NCP,
        "anticheatreloaded" to AntiCheatProfile.NCP,
        "themis" to AntiCheatProfile.NCP,
        "vulcan" to AntiCheatProfile.VULCAN,
        "matrix" to AntiCheatProfile.MATRIX,
        "intave" to AntiCheatProfile.INTAVE,
        "polar" to AntiCheatProfile.POLAR,
        "polarloader" to AntiCheatProfile.POLAR,
        "spartan" to AntiCheatProfile.SPARTAN,
        "karhu" to AntiCheatProfile.KARHU,
        "karhuloader" to AntiCheatProfile.KARHU,
        "verus" to AntiCheatProfile.VERUS
    )

    val chatHintMatchers = listOf(
        "[grim]" to AntiCheatProfile.GRIM_AC,
        "[grimac]" to AntiCheatProfile.GRIM_AC,
        "[ncp]" to AntiCheatProfile.NCP,
        "[nocheatplus]" to AntiCheatProfile.NCP,
        "[vulcan]" to AntiCheatProfile.VULCAN,
        "[matrix]" to AntiCheatProfile.MATRIX,
        "[spartan]" to AntiCheatProfile.SPARTAN,
        "[polar]" to AntiCheatProfile.POLAR,
        "[intave]" to AntiCheatProfile.INTAVE,
        "[verus]" to AntiCheatProfile.VERUS,
        "[karhu]" to AntiCheatProfile.KARHU,
        "[watchdog]" to AntiCheatProfile.HYPIXEL,
        "flying is not enabled on this server" to AntiCheatProfile.VANILLA
    )

    private val knownAnarchyHosts = setOf(
        "2b2t.org",
        "2b2t.org.ru",
        "6b6t.org",
        "8b8t.me",
        "9b9t.com",
        "constantiam.net",
        "5b5t.org",
        "0b0t.org"
    )

    fun matchChannel(channel: String): AntiCheatProfile? {
        val lower = channel.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return null
        val namespace = lower.substringBefore(':')
        val path = lower.substringAfter(':', "")
        return channelMatchers.firstOrNull { (token, _) ->
            namespace == token ||
                namespace.startsWith("${token}_") ||
                namespace.startsWith("${token}-") ||
                path == token
        }?.second
    }

    fun collectTokenMatches(
        rawTokens: Set<String>,
        lookup: Map<String, AntiCheatProfile>
    ): Map<AntiCheatProfile, MutableList<String>> {
        val result = LinkedHashMap<AntiCheatProfile, MutableList<String>>()
        for (raw in rawTokens) {
            val cleaned = normalizeToken(raw)
            val candidates = if (':' in cleaned) {
                listOf(cleaned.substringBefore(':'), cleaned.substringAfter(':'))
            } else {
                listOf(cleaned)
            }
            val profile = candidates.firstNotNullOfOrNull { lookup[it] } ?: continue
            result.getOrPut(profile) { mutableListOf() }.add(raw.trim().removePrefix("/"))
        }
        return result
    }

    fun normalizeToken(raw: String): String =
        raw.trim().removePrefix("/").lowercase(Locale.ROOT)

    fun normalizeHost(address: String?): String? {
        val cleaned = address?.trim()?.lowercase(Locale.ROOT)?.substringBefore(':')?.trimEnd('.')
        return cleaned?.takeIf { it.isNotEmpty() }
    }

    fun isKnownAnarchyHost(normalizedHost: String?): Boolean {
        if (normalizedHost == null) return false
        return knownAnarchyHosts.any { host ->
            normalizedHost == host || normalizedHost.endsWith(".$host")
        }
    }

    fun isBukkitBrand(lowerBrand: String): Boolean =
        bukkitBrandTokens.any { lowerBrand.contains(it) }

    fun isProxyBrand(lowerBrand: String): Boolean =
        proxyBrandTokens.any { lowerBrand.contains(it) }

    fun isVanillaBrand(lowerBrand: String): Boolean =
        vanillaBrandTokens.any { lowerBrand.contains(it) }
}
