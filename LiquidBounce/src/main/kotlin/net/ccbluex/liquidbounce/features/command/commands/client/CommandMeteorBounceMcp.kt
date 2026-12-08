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

import com.mojang.brigadier.arguments.BoolArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import net.ccbluex.liquidbounce.features.command.McpCommandContext
import net.ccbluex.liquidbounce.features.command.arguments.ClientStringArgumentType
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.CmdLiteralScope
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.features.command.brigadier.suggestions
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.integration.interop.mcp.McpAccessPolicy
import net.ccbluex.liquidbounce.integration.interop.mcp.McpScope
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.McpStatusView
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.buildMcpStatusView
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.killMcpSession
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.parseEditableMcpTier
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.parseMcpScopeName
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.pauseMcpSession
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.resumeMcpSession
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client.unlockAllMcpSession
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.ccbluex.liquidbounce.utils.client.warning
import net.ccbluex.liquidbounce.utils.text.asText
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component
import java.util.Locale

private val mcpTierSuggestions = suggestions<ClientCommandSource> {
    listOf("observe", "survival", "assisted", "full")
}

private val mcpScopeSuggestions = suggestions<ClientCommandSource> {
    McpScope.entries.map { it.name.lowercase(Locale.ROOT) }
}

private val mcpAllowSuggestions = suggestions<ClientCommandSource> {
    val snap = McpAccessPolicy.snapshot()
    (snap.defaultDenylist + snap.extraBlockedModules).distinct()
}

private val mcpBlockSuggestions = suggestions<ClientCommandSource> {
    ModuleManager.map { it.name }
}

internal fun CmdLiteralScope.registerMcpSubcommands(say: (Component) -> Unit) {
    literal("mcp") {
        exec {
            reportMcpStatus(say)
            1
        }
        literal("status") {
            exec {
                reportMcpStatus(say)
                1
            }
        }
        registerMcpPolicySubcommands(say)
        registerMcpActionSubcommands(say)
    }
}

private fun CmdLiteralScope.registerMcpPolicySubcommands(say: (Component) -> Unit) {
    literal("tier") {
        argument("tier", ClientStringArgumentType.word(), mcpTierSuggestions) { tierArg ->
            exec { ctx ->
                check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
                McpCommandHandlers.setTier(ctx.get(tierArg), say)
                1
            }
        }
    }
    literal("scope") {
        argument("scope", ClientStringArgumentType.word(), mcpScopeSuggestions) { scopeArg ->
            argument("enabled", BoolArgumentType.bool()) { enabledArg ->
                exec { ctx ->
                    check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
                    McpCommandHandlers.setScope(ctx.get(scopeArg), ctx.get(enabledArg), say)
                    1
                }
            }
        }
    }
    literal("allow") {
        argument("module", StringArgumentType.greedyString(), mcpAllowSuggestions) { moduleArg ->
            exec { ctx ->
                check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
                McpCommandHandlers.allowModule(ctx.get(moduleArg), say)
                1
            }
        }
    }
    literal("block") {
        argument("module", StringArgumentType.greedyString(), mcpBlockSuggestions) { moduleArg ->
            exec { ctx ->
                check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
                McpCommandHandlers.blockModule(ctx.get(moduleArg), say)
                1
            }
        }
    }
}

private fun CmdLiteralScope.registerMcpActionSubcommands(say: (Component) -> Unit) {
    literal("unlock-all") {
        exec {
            check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
            McpCommandHandlers.unlockAll(say)
            1
        }
    }
    literal("pause") {
        exec {
            McpCommandHandlers.pause(say)
            1
        }
    }
    literal("resume") {
        exec {
            check(!McpCommandContext.isMcpCommandContext()) { McpCommandContext.MCP_BLOCK_ERROR }
            McpCommandHandlers.resume(say)
            1
        }
    }
    literal("stop") {
        exec {
            McpCommandHandlers.stop(say)
            1
        }
    }
}

private fun reportMcpStatus(say: (Component) -> Unit) {
    for (line in buildMcpStatusLinesInternal(buildMcpStatusView())) {
        if (line.startsWith("[WARN] ")) {
            say(warning(line.removePrefix("[WARN] ")))
        } else {
            say(regular(line))
        }
    }
}

internal fun buildMcpStatusLinesInternal(status: McpStatusView): List<String> = buildList {
    add("=== AI Agent / MCP Bridge ===")
    if (!status.enabledByLaunchFlag || status.tier == "DISABLED") {
        add("Status: DISABLED (safe default)")
        add("Launch with -Dmeteorbounce.mcp=observe|survival|assisted|full or METEORBOUNCE_MCP=... to enable.")
        return@buildList
    }
    appendActiveHeader(status)
    appendScopeAndDenylist(status)
    appendEndpointAndJobLines(status)
}

private fun MutableList<String>.appendActiveHeader(status: McpStatusView) {
    val isFull = status.tier == "FULL" || status.fullAgenticLaunch || status.sessionUnlockAll
    val modeLabel = buildString {
        append(if (isFull) "FULL AGENTIC" else "GUARDED (${status.tier})")
        if (status.sessionUnlockAll) append(" · NO DENYLIST (session unlock-all)")
        if (status.paused) append(" [PAUSED]")
    }
    add(if (isFull) "[WARN] Mode: $modeLabel" else "Mode: $modeLabel")
    val pausedLabel = if (status.paused) "YES" else "no"
    val unlockLabel = if (status.sessionUnlockAll) "YES" else "no"
    add("Tier: ${status.tier} | Paused: $pausedLabel | Session unlock-all: $unlockLabel")
}

private fun MutableList<String>.appendScopeAndDenylist(status: McpStatusView) {
    val enabledScopes = status.scopes.filterValues { it }.keys
    val scopeText = if (enabledScopes.isEmpty()) "NONE" else enabledScopes.joinToString(", ")
    val allowedText = formatListOrNone(status.allowedDenylistModules)
    val blockedText = formatListOrNone(status.extraBlockedModules)
    add("Enabled scopes: $scopeText")
    add("Allowed denylist overrides: $allowedText")
    add("Extra blocked modules: $blockedText")
}

private fun MutableList<String>.appendEndpointAndJobLines(status: McpStatusView) {
    status.mcpUrl?.let { add("Endpoint: $it") }
    status.mcpConfigPath?.let { add("Beacon path: $it") }
    status.bridgeScriptPath?.let { add("Stdio bridge: $it") }
    if (status.activeBuildJob.active) {
        add("Active job: ${status.activeBuildJob.jobType} (${status.activeBuildJob.state})")
    }
    val lastCall = status.recentCalls.lastOrNull()
    val lastCallText = if (lastCall == null) {
        "none"
    } else {
        val outcome = if (lastCall.allowed) "allowed" else "denied"
        "${lastCall.tool} ($outcome, ${lastCall.durationMs}ms)"
    }
    add("Last call: $lastCallText")
}

private fun formatListOrNone(items: List<String>): String =
    if (items.isEmpty()) "none" else items.joinToString(", ")

private object McpCommandHandlers {

    fun setTier(rawTier: String, say: (Component) -> Unit) {
        if (!requireEnabled(say)) return
        val parsed = runCatching { parseEditableMcpTier(rawTier) }.getOrElse { err ->
            say(markAsError(err.message ?: "Invalid MCP tier '$rawTier'."))
            return
        }
        McpAccessPolicy.setTier(parsed)
        say(regular("MCP tier set to ").append(variable(parsed.name)))
    }

    fun setScope(rawScope: String, enabled: Boolean, say: (Component) -> Unit) {
        if (!requireEnabled(say)) return
        val parsed = runCatching { parseMcpScopeName(rawScope) }.getOrElse { err ->
            say(markAsError(err.message ?: "Unknown MCP scope '$rawScope'."))
            return
        }
        McpAccessPolicy.setScope(parsed, enabled)
        val stateText = if (enabled) {
            "ENABLED".asText().withStyle(ChatFormatting.GREEN)
        } else {
            "DISABLED".asText().withStyle(ChatFormatting.RED)
        }
        say(regular("MCP scope ").append(variable(parsed.name)).append(regular(" set to ")).append(stateText))
    }

    fun allowModule(rawModule: String, say: (Component) -> Unit) {
        if (!requireEnabled(say)) return
        val moduleName = normalizeModuleArg(rawModule)
        if (moduleName.isEmpty()) {
            say(markAsError("Specify a module name to allow."))
            return
        }
        McpAccessPolicy.setExtraBlockedModule(moduleName, false)
        McpAccessPolicy.allowDenylistModule(moduleName, true)
        say(regular("Allowed MCP access to module ").append(variable(moduleName)))
    }

    fun blockModule(rawModule: String, say: (Component) -> Unit) {
        if (!requireEnabled(say)) return
        val moduleName = normalizeModuleArg(rawModule)
        if (moduleName.isEmpty()) {
            say(markAsError("Specify a module name to block."))
            return
        }
        McpAccessPolicy.allowDenylistModule(moduleName, false)
        McpAccessPolicy.setExtraBlockedModule(moduleName, true)
        say(regular("Blocked MCP access to module ").append(variable(moduleName)))
    }

    fun unlockAll(say: (Component) -> Unit) {
        if (!requireEnabled(say)) return
        unlockAllMcpSession()
        say(
            "WARNING: MCP session unlock-all enabled — all 7 scopes and all modules (no denylist) are unlocked for this session only! Use `.mb mcp stop` to restore safe defaults."
                .asText()
                .withStyle(ChatFormatting.RED, ChatFormatting.BOLD),
        )
    }

    fun pause(say: (Component) -> Unit) {
        if (!requireEnabled(say)) return
        pauseMcpSession()
        say(warning("MCP agent actions paused and active movement/build stopped."))
    }

    fun resume(say: (Component) -> Unit) {
        if (!requireEnabled(say)) return
        resumeMcpSession()
        say("MCP agent actions resumed.".asText().withStyle(ChatFormatting.GREEN))
    }

    fun stop(say: (Component) -> Unit) {
        if (!requireEnabled(say)) return
        killMcpSession()
        say(
            "MCP emergency stop: restored safe defaults, paused agent actions, and halted movement/build."
                .asText()
                .withStyle(ChatFormatting.RED),
        )
    }

    private fun requireEnabled(say: (Component) -> Unit): Boolean {
        if (!SelfDestruct.isDestructed && McpAccessPolicy.enabledByLaunchFlag) {
            return true
        }
        say(markAsError("MCP is disabled. Launch with -Dmeteorbounce.mcp=observe|survival|assisted|full to enable."))
        return false
    }

    private fun normalizeModuleArg(raw: String): String {
        val trimmed = raw.trim()
        val hasMatchingQuotes = trimmed.length >= 2 && (
            (trimmed.startsWith('"') && trimmed.endsWith('"')) ||
                (trimmed.startsWith('\'') && trimmed.endsWith('\''))
            )
        return if (hasMatchingQuotes) trimmed.substring(1, trimmed.length - 1).trim() else trimmed
    }
}
