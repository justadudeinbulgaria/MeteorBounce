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
package net.ccbluex.liquidbounce.features.command

import java.util.Locale

/**
 * Lightweight, Minecraft-bootstrap-free caller-origin and command-history security guard.
 *
 * Enforces two invariants without triggering Minecraft or `ConfigSystem` static initialization:
 * 1. Prevents MCP agents (even under `McpTier.FULL`) from invoking human-only encrypted vault,
 *    `AutoAccount`, `PacketLogger`, `DebugRecorder`, or privilege-escalating `.mb mcp`/`.mb opsec`
 *    commands via `runCommand`, `clickChatAction`, or `typeScreenText`.
 * 2. Detects sensitive auth/vault chat inputs so they are never persisted to `command_history.txt`,
 *    Minecraft's `recentChat`, or exposed in `getOpenScreen`.
 */
internal object McpCommandContext {

    const val MCP_BLOCK_ERROR =
        "Security block: auth vault, AutoAccount, PacketLogger, and MCP/OpSec policy commands are " +
            "human-only and cannot be invoked from MCP (use blind serverAuth instead)"

    val PERMANENT_ISOLATED_MODULES: Set<String> = setOf(
        "autoaccount",
        "autologin",
        "autoregister",
        "packetlogger",
        "debugrecorder",
    )

    private val AUTH_ROOTS = setOf("autoaccount", "autologin", "autoregister")
    private val MB_ROOTS = setOf("mb", "meteorbounce", "frankenstein")
    private val MODULE_MUTATOR_ROOTS = setOf("toggle", "t", "value", "v", "bind", "localconfig", "preset")
    private val MCP_MUTATING_SUBS = setOf("tier", "scope", "allow", "block", "unlock-all", "resume")
    private val OPSEC_MUTATING_SUBS = setOf("override", "trust", "mode")
    private val SENSITIVE_SLASH_COMMANDS = setOf(
        "login",
        "log",
        "l",
        "register",
        "reg",
        "changepassword",
        "changepass",
        "cp",
    )
    private val PATH_SPLIT_REGEX = Regex("[.\\s/\\\\]+")

    private val active = ThreadLocal.withInitial { false }

    fun isMcpCommandContext(): Boolean = active.get() == true

    fun <T> runInMcpContext(block: () -> T): T {
        val prev = active.get() == true
        active.set(true)
        return try {
            block()
        } finally {
            if (prev) active.set(true) else active.remove()
        }
    }

    fun isProtectedModule(name: String, aliases: Collection<String> = emptyList()): Boolean {
        if (name.trim().lowercase(Locale.ENGLISH) in PERMANENT_ISOLATED_MODULES) return true
        return aliases.any { it.trim().lowercase(Locale.ENGLISH) in PERMANENT_ISOLATED_MODULES }
    }

    fun isProtectedValuePath(path: String): Boolean {
        val norm = path.trim().lowercase(Locale.ENGLISH)
        if (norm.contains("commands.prefix")) return true
        val segments = norm.split(PATH_SPLIT_REGEX).filter { it.isNotEmpty() }
        return segments.any { it in PERMANENT_ISOLATED_MODULES }
    }

    /**
     * Returns true if [rawText] contains a sensitive client vault command (`.mb auth ...`)
     * or server auth slash command (`/login`, `/register`, `/changepassword`, etc.) that must
     * never be saved to `command_history.txt`, `recentChat`, or exposed in `ChatScreen` drafts.
     */
    @JvmStatic
    @JvmOverloads
    fun isSensitiveChatOrCommand(rawText: String, prefix: String = "."): Boolean {
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("/")) {
            val cmdName = trimmed.substring(1).trimStart()
                .takeWhile { !it.isWhitespace() }
                .lowercase(Locale.ENGLISH)
            return cmdName in SENSITIVE_SLASH_COMMANDS
        }
        val body = if (prefix.isNotEmpty() && trimmed.startsWith(prefix)) {
            trimmed.substring(prefix.length)
        } else {
            trimmed
        }
        val tokens = tokenizeQuoteAware(body)
        if (tokens.size < 2) return false
        val root = tokens[0].lowercase(Locale.ENGLISH)
        val sub = tokens[1].lowercase(Locale.ENGLISH)
        return root in MB_ROOTS && sub == "auth"
    }

    fun assertAllowedFromMcp(rawCmd: String, prefix: String = ".") {
        val trimmed = rawCmd.trim()
        val clean = if (prefix.isNotEmpty() && trimmed.startsWith(prefix)) {
            trimmed.substring(prefix.length)
        } else {
            trimmed.removePrefix(".")
        }
        val tokens = tokenizeQuoteAware(clean)
        if (tokens.isEmpty()) return

        val root = tokens[0].lowercase(Locale.ENGLISH)
        val sub = tokens.getOrNull(1)?.lowercase(Locale.ENGLISH)
        val sub2 = tokens.getOrNull(2)?.lowercase(Locale.ENGLISH)

        val blocked = root in AUTH_ROOTS ||
            isBlockedMeteorBounceSubcommand(root, sub, sub2) ||
            isBlockedModuleMutator(root, tokens)
        check(!blocked) { MCP_BLOCK_ERROR }
    }

    private fun isBlockedMeteorBounceSubcommand(root: String, sub: String?, sub2: String?): Boolean {
        if (root !in MB_ROOTS) return false
        if (sub == "auth") return true
        if (sub == "mcp" && sub2 in MCP_MUTATING_SUBS) return true
        if (sub == "opsec" && sub2 in OPSEC_MUTATING_SUBS) return true
        return false
    }

    private fun isBlockedModuleMutator(root: String, tokens: List<String>): Boolean {
        if (root !in MODULE_MUTATOR_ROOTS) return false
        return tokens.drop(1).any { tok -> isProtectedValuePath(tok) }
    }

    internal fun tokenizeQuoteAware(input: String): List<String> {
        val out = ArrayList<String>()
        val buf = StringBuilder()
        var quoteChar: Char? = null
        var escaped = false
        for (c in input) {
            when {
                escaped -> {
                    buf.append(c)
                    escaped = false
                }
                c == '\\' -> escaped = true
                quoteChar != null && c == quoteChar -> quoteChar = null
                quoteChar != null -> buf.append(c)
                c == '"' || c == '\'' -> quoteChar = c
                c.isWhitespace() -> flushToken(buf, out)
                else -> buf.append(c)
            }
        }
        flushToken(buf, out)
        return out
    }

    private fun flushToken(buf: StringBuilder, out: MutableList<String>) {
        if (buf.isNotEmpty()) {
            out.add(buf.toString())
            buf.setLength(0)
        }
    }
}
