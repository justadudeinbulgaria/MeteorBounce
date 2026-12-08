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
package net.ccbluex.liquidbounce.integration.interop.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthController
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import java.util.Locale

/**
 * Blind MCP authentication tools (`getAuthStatus`, `serverAuth`).
 *
 * Allows authenticated MCP sessions to inspect current server auth status and blindly log in or
 * register using either the local MCP Vault (passwordless) or an unlocked User Vault — without
 * ever reading, logging, or exposing any plaintext password or master passphrase.
 */
internal object McpAuthTools {

    private val VALID_MODES = setOf("auto", "login", "register")

    fun tools(): List<McpTool> = listOf(
        getAuthStatusTool(),
        serverAuthTool(),
    )

    private fun getAuthStatusTool() = McpTool(
        name = "getAuthStatus",
        description = "Inspect current multiplayer authentication state, detected auth plugin/prompt, " +
            "User/MCP vault availability, previous-password backup flag, and last failure reason. " +
            "Never returns passwords or secrets.",
        inputSchema = McpToolSupport.schema(),
        requiredScopes = setOf(McpScope.OBSERVE),
        handler = {
            if (net.minecraft.client.Minecraft.getInstance() != null) {
                withContext(Dispatchers.Minecraft) { readAuthStatus() }
            } else {
                readAuthStatus()
            }
        },
    )

    private fun serverAuthTool() = McpTool(
        name = "serverAuth",
        description = "Blindly authenticate with the current server's login/register plugin (chat command " +
            "or MC 26.2 DialogScreen) using MCP Vault or unlocked User Vault credentials without exposing " +
            "passwords. Auto-generates and persists an MCP-marked password on confirmed registration if " +
            "`autoRegister=true`. Exempt from Hardened-AC lock only while pre-auth; halts on CAPTCHA/2FA " +
            "or wrong password with structured diagnostics.",
        inputSchema = McpToolSupport.schema(
            "mode:string?",
            "autoRegister:bool?",
            "handlePremiumPrompt:bool?",
            "timeoutSeconds:int?",
        ),
        requiredScopes = setOf(McpScope.COMBAT_ENTITY),
        handler = { args ->
            val mode = (McpToolSupport.argStrOpt(args, "mode") ?: "auto").trim().lowercase(Locale.ENGLISH)
            require(mode in VALID_MODES) {
                "Invalid mode '$mode' (expected 'auto', 'login', or 'register')"
            }
            val autoRegister = McpToolSupport.argBoolOpt(args, "autoRegister") ?: true
            val handlePremiumPrompt = McpToolSupport.argBoolOpt(args, "handlePremiumPrompt") ?: false
            val timeoutSeconds = McpToolSupport.argIntOpt(args, "timeoutSeconds") ?: 12
            ServerAuthController.executeMcpAuth(
                mode = mode,
                autoRegister = autoRegister,
                handlePremiumPrompt = handlePremiumPrompt,
                timeoutSeconds = timeoutSeconds,
            ).toMap()
        },
    )

    internal fun readAuthStatus(): Map<String, Any?> {
        val snap = ServerAuthController.snapshot()
        return mapOf(
            "serverKey" to snap.serverKey,
            "username" to snap.username,
            "phase" to snap.phase.name,
            "detectedPrompt" to snap.detectedPrompt.name,
            "detectedPlugin" to snap.detectedPlugin.name,
            "dialogOpen" to snap.dialogOpen,
            "userVaultInitialized" to snap.userVaultInitialized,
            "userVaultUnlocked" to snap.userVaultUnlocked,
            "hasUserCredential" to snap.hasUserCredential,
            "hasMcpCredential" to snap.hasMcpCredential,
            "hasPreviousPasswordBackup" to snap.hasPreviousPasswordBackup,
            "lastFailureKind" to snap.lastFailureKind?.name,
            "lastServerMessage" to snap.lastServerMessage,
            "attemptsRemaining" to snap.attemptsRemaining,
            "pendingUserSaves" to snap.pendingUserSaves,
            "mcpAccountsCount" to snap.mcpAccountsCount,
            "preAuthLockExempt" to ServerAuthController.isPreAuthLockExempt(),
        )
    }
}
