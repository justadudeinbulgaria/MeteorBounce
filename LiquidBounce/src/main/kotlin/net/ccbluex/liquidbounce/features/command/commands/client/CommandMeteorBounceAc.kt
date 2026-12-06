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

package net.ccbluex.liquidbounce.features.command.commands.client

import com.mojang.brigadier.arguments.StringArgumentType
import kotlinx.coroutines.launch
import net.ccbluex.liquidbounce.api.core.ioScope
import net.ccbluex.liquidbounce.features.command.arguments.ClientStringArgumentType
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.CmdLiteralScope
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.features.command.brigadier.suggestions
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.anticheat.AdaptStrictness
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatProfile
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatService
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatStatusDto
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.ccbluex.liquidbounce.utils.client.warning
import net.ccbluex.liquidbounce.utils.text.asText
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import java.util.Locale

private val acAdaptSuggestions = suggestions<ClientCommandSource> {
    listOf("on", "off")
}

private val acProfileSuggestions = suggestions<ClientCommandSource> {
    listOf(
        "auto", "grim", "ncp", "anarchy", "vulcan", "polar",
        "intave", "matrix", "spartan", "karhu", "verus", "hypixel", "vanilla",
    )
}

private val acStrictnessSuggestions = suggestions<ClientCommandSource> {
    listOf("conservative", "balanced", "loose")
}

private val acExemptAddSuggestions = suggestions<ClientCommandSource> {
    if (NullableBypass.mc() == null) emptyList() else ModuleManager.map { it.name }
}

private val acExemptRemoveSuggestions = suggestions<ClientCommandSource> {
    AntiCheatService.statusPayload().exemptModules
}

internal fun CmdLiteralScope.registerAcSubcommands(say: (Component) -> Unit) {
    literal("ac", aliases = listOf("anticheat")) {
        exec {
            AcCommandHandlers.reportStatus(say)
            1
        }
        literal("status") {
            exec {
                AcCommandHandlers.reportStatus(say)
                1
            }
        }
        registerAcConfigSubcommands(say)
        registerAcActionSubcommands(say)
    }
}

private fun CmdLiteralScope.registerAcConfigSubcommands(say: (Component) -> Unit) {
    literal("adapt") {
        argument("state", ClientStringArgumentType.word(), acAdaptSuggestions) { stateArg ->
            exec { ctx ->
                AcCommandHandlers.setAdapt(ctx.get(stateArg), say)
                1
            }
        }
    }
    literal("profile") {
        argument("profile", ClientStringArgumentType.word(), acProfileSuggestions) { profileArg ->
            exec { ctx ->
                AcCommandHandlers.setProfile(ctx.get(profileArg), say)
                1
            }
        }
    }
    literal("strictness") {
        argument("level", ClientStringArgumentType.word(), acStrictnessSuggestions) { levelArg ->
            exec { ctx ->
                AcCommandHandlers.setStrictness(ctx.get(levelArg), say)
                1
            }
        }
    }
}

private fun CmdLiteralScope.registerAcActionSubcommands(say: (Component) -> Unit) {
    literal("hygiene") {
        exec {
            AcCommandHandlers.reportHygiene(say)
            1
        }
    }
    literal("restore") {
        exec {
            AcCommandHandlers.restore(say)
            1
        }
    }
    literal("exempt") {
        exec {
            AcCommandHandlers.listExempt(say)
            1
        }
        literal("list") {
            exec {
                AcCommandHandlers.listExempt(say)
                1
            }
        }
        literal("add") {
            argument("module", StringArgumentType.greedyString(), acExemptAddSuggestions) { moduleArg ->
                exec { ctx ->
                    AcCommandHandlers.setExempt(ctx.get(moduleArg), exempt = true, say = say)
                    1
                }
            }
        }
        literal("remove") {
            argument("module", StringArgumentType.greedyString(), acExemptRemoveSuggestions) { moduleArg ->
                exec { ctx ->
                    AcCommandHandlers.setExempt(ctx.get(moduleArg), exempt = false, say = say)
                    1
                }
            }
        }
    }
    literal("probe") {
        exec {
            AcCommandHandlers.probe(say)
            1
        }
    }
}

internal fun buildAcStatusLines(status: AntiCheatStatusDto = AntiCheatService.statusPayload()): List<String> =
    buildList {
        add("=== Anti-Cheat Identification & Adaptation ===")
        val profileNote = if (status.manualProfileId != AntiCheatProfile.AUTO.cliName) {
            "${status.activeProfile} (manual override; detected: ${status.detectedProfile} ${status.confidence}%)"
        } else {
            "${status.activeProfile} (${status.confidence}% confidence)"
        }
        add("Profile: $profileNote")
        add(
            "Active Adapt: ${if (status.adaptEnabled) "ON" else "OFF"} | " +
                "Strictness: ${status.strictnessLabel} | " +
                "Overrides: ${status.activeAdaptations.size}",
        )
        val pingRateStr = String.format(Locale.ROOT, "%.1f", status.pingRateHz)
        add("Server: ${status.serverBrand ?: "Unknown / Local"} | Pings: ${status.pingCount} ($pingRateStr Hz)")
        val flagRateStr = String.format(Locale.ROOT, "%.1f", status.flagRatePerMinute)
        add(
            "Watchdog: ${if (status.watchdogEnabled) "Smart" else "Off"} | " +
                "Real flags: ${status.flagsTotal} ($flagRateStr/min) | " +
                "Ignored teleports: ${status.ignoredTeleports}",
        )
        add("Hygiene sanitized: ${status.hygieneStats.totalSanitized} packets")
        if (status.evidence.isNotEmpty()) {
            val top = status.evidence.take(3).joinToString("; ") { "[${it.source}] ${it.summary} (+${it.weight})" }
            add("Evidence: $top")
        }
    }

internal fun buildAcHygieneLines(status: AntiCheatStatusDto = AntiCheatService.statusPayload()): List<String> =
    buildList {
        val stats = status.hygieneStats
        val activeTag = if (status.adaptEnabled) "ACTIVE" else "STANDBY (Active Adapt is OFF)"
        add("=== Approach C Packet Hygiene [$activeTag] ===")
        add("  1. Slot Dedup: ${onOff(status.hygiene.dedupSlot)} (${stats.dedupedSlots} sanitized)")
        add("  2. Rotation GCD: ${onOff(status.hygiene.rotationSanitizer)} (${stats.sanitizedRotations} sanitized)")
        val actionCount = stats.dedupedStatePackets + stats.fixedSwingOrders
        add(
            "  3. Action & Sprint Order: ${onOff(status.hygiene.actionOrderGuard)} " +
                "($actionCount sanitized: ${stats.dedupedStatePackets} state, ${stats.fixedSwingOrders} swing)",
        )
        add("  4. Post-Setback Settle: ${onOff(status.hygiene.setbackSettle)} (${stats.settleTriggers} triggers)")
        add("  5. Timer Budget Ceiling: ${onOff(status.hygiene.timerBudgetGuard)} (${stats.timerClamps} clamps)")
        add("Total sanitized this session: ${stats.totalSanitized}")
    }

private fun onOff(enabled: Boolean): String = if (enabled) "ON" else "OFF"

private object AcCommandHandlers {

    fun reportStatus(say: (Component) -> Unit) {
        for (line in buildAcStatusLines()) {
            say(regular(line))
        }
    }

    fun reportHygiene(say: (Component) -> Unit) {
        for (line in buildAcHygieneLines()) {
            say(regular(line))
        }
    }

    fun setAdapt(rawState: String, say: (Component) -> Unit) {
        val enabled = when (rawState.trim().lowercase(Locale.ROOT)) {
            "on", "true", "enable", "enabled", "1" -> true
            "off", "false", "disable", "disabled", "0" -> false
            else -> {
                say(markAsError("Invalid state '$rawState'. Expected: on or off."))
                return
            }
        }
        val updated = AntiCheatService.updateConfig(adaptEnabled = enabled)
        val badge = if (enabled) {
            "ON".asText().withStyle(ChatFormatting.GREEN)
        } else {
            "OFF".asText().withStyle(ChatFormatting.RED)
        }
        say(
            regular("Anti-Cheat Active Adapt set to ")
                .append(badge)
                .append(regular(" (${updated.activeProfile} · ${updated.strictnessLabel}, ${updated.activeAdaptations.size} overrides)")),
        )
    }

    fun setProfile(rawProfile: String, say: (Component) -> Unit) {
        val parsed = AntiCheatProfile.fromCliName(rawProfile)
        if (parsed == null || parsed == AntiCheatProfile.UNKNOWN) {
            say(
                markAsError(
                    "Unknown profile '$rawProfile'. Expected: auto, grim, ncp, anarchy, vulcan, " +
                        "polar, intave, matrix, spartan, karhu, verus, hypixel, vanilla.",
                ),
            )
            return
        }
        val updated = AntiCheatService.updateConfig(manualProfile = parsed)
        val label = if (parsed == AntiCheatProfile.AUTO) {
            "Auto (${updated.activeProfile})"
        } else {
            "Manual · ${updated.activeProfile}"
        }
        say(regular("Anti-Cheat profile set to ").append(variable(label)))
    }

    fun setStrictness(rawLevel: String, say: (Component) -> Unit) {
        val parsed = AdaptStrictness.fromCliName(rawLevel)
        if (parsed == null) {
            say(markAsError("Unknown strictness '$rawLevel'. Expected: conservative, balanced, loose."))
            return
        }
        val updated = AntiCheatService.updateConfig(strictness = parsed)
        say(regular("Anti-Cheat strictness set to ").append(variable(updated.strictnessLabel)))
    }

    fun restore(say: (Component) -> Unit) {
        AntiCheatService.restoreAll()
        say("Restored all snapshotted module settings and turned Active Adapt OFF.".asText().withStyle(ChatFormatting.GREEN))
    }

    fun listExempt(say: (Component) -> Unit) {
        val exempt = AntiCheatService.statusPayload().exemptModules
        if (exempt.isEmpty()) {
            say(regular("Anti-Cheat exempt modules: ").append(warning("none")))
        } else {
            say(regular("Anti-Cheat exempt modules (${exempt.size}): ").append(variable(exempt.joinToString(", "))))
        }
    }

    fun setExempt(rawModule: String, exempt: Boolean, say: (Component) -> Unit) {
        val moduleName = stripQuotes(rawModule)
        if (moduleName.isEmpty()) {
            say(markAsError("Specify a module name."))
            return
        }
        AntiCheatService.setExempt(moduleName, exempt)
        val actionText = if (exempt) "Added" else "Removed"
        val prep = if (exempt) "to" else "from"
        say(regular("$actionText ").append(variable(moduleName)).append(regular(" $prep Anti-Cheat exempt list.")))
    }

    fun probe(say: (Component) -> Unit) {
        val client = NullableBypass.mc()
        if (client?.connection == null) {
            say(warning("Not connected to a multiplayer server — cannot probe plugins."))
            return
        }
        say(regular("Probing server command suggestions for anti-cheat plugins (opt-in)..."))
        ioScope.launch {
            val found = AntiCheatService.probePlugins()
            client.execute {
                val status = AntiCheatService.statusPayload()
                if (found) {
                    say(
                        regular("Plugin probe complete — active profile: ")
                            .append(variable("${status.activeProfile} (${status.confidence}%)")),
                    )
                } else {
                    say(warning("Plugin probe timed out or returned no prefixed plugin commands."))
                }
            }
        }
    }

    private fun stripQuotes(raw: String): String {
        val trimmed = raw.trim()
        val quoted = trimmed.length >= 2 && (
            (trimmed.startsWith('"') && trimmed.endsWith('"')) ||
                (trimmed.startsWith('\'') && trimmed.endsWith('\''))
            )
        return if (quoted) trimmed.substring(1, trimmed.length - 1).trim() else trimmed
    }
}
