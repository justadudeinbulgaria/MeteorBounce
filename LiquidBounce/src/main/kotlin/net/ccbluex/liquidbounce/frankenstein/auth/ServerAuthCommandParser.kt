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
package net.ccbluex.liquidbounce.frankenstein.auth

import java.util.Locale

internal object ServerAuthCommandParser {

    private val WHITESPACE = Regex("\\s+")
    private val SAFE_CMD_REGEX = Regex("^[A-Za-z0-9_-]{1,24}$")

    fun sanitizeAuthCommandName(raw: String, fallback: String): String {
        val trimmed = raw.trim().removePrefix("/")
        return if (SAFE_CMD_REGEX.matches(trimmed)) trimmed else fallback
    }

    /** Parses a raw outgoing command (without leading `/`) if it is a known auth command. */
    fun parseOutgoingAuthCommand(
        rawCommand: String,
        allowShortRegisterAlias: Boolean = false,
        onlyPasswordChange: Boolean = false,
    ): OutgoingAuthParse? {
        val parts = rawCommand.trim().split(WHITESPACE).filter { it.isNotEmpty() }
        if (parts.size < 2) return null
        val cmd = parts[0].lowercase(Locale.ENGLISH)
        if (onlyPasswordChange) {
            return if (cmd in setOf("changepassword", "changepass", "cp") && parts.size >= 3) {
                OutgoingAuthParse(AuthActionKind.LOGIN, parts[2], null, null)
            } else {
                null
            }
        }
        return when (cmd) {
            "login", "log", "l" -> OutgoingAuthParse(
                action = AuthActionKind.LOGIN,
                password = parts[1],
                repeatPassword = null,
                commandName = cmd,
            )
            "register", "reg" -> parseOutgoingRegister(parts)
            "r" -> if (allowShortRegisterAlias) parseOutgoingRegister(parts) else null
            "changepassword", "changepass", "cp" -> {
                if (parts.size >= 3) {
                    OutgoingAuthParse(AuthActionKind.LOGIN, parts[2], null, null)
                } else {
                    null
                }
            }
            else -> null
        }
    }

    private fun parseOutgoingRegister(parts: List<String>): OutgoingAuthParse? {
        val cmd = parts[0].lowercase(Locale.ENGLISH)
        return when {
            parts.size == 2 -> OutgoingAuthParse(AuthActionKind.REGISTER, parts[1], false, cmd)
            parts.size >= 3 && parts[1] == parts[2] ->
                OutgoingAuthParse(AuthActionKind.REGISTER, parts[1], true, cmd)
            else -> null
        }
    }

    fun suggestedActionFor(kind: AuthFailureKind, hasBackup: Boolean): String = when (kind) {
        AuthFailureKind.WRONG_PASSWORD -> if (hasBackup) {
            "Stored password was rejected; a previous password backup exists. " +
                "Human can run .mb auth rollback or .mb auth set to update it."
        } else {
            "Stored password was rejected. Do not brute-force; ask the human to update it via .mb auth set."
        }
        AuthFailureKind.MAX_REGISTRATIONS ->
            "Server IP registration cap reached. Log in with an existing account for this server instead."
        AuthFailureKind.ALREADY_REGISTERED ->
            "Username is already registered on this server. Use login mode with the saved password."
        AuthFailureKind.NOT_REGISTERED ->
            "Username is not registered yet on this server. Use register mode."
        AuthFailureKind.PASSWORD_POLICY ->
            "Server rejected the password policy (length/characters). Human can set a custom password via .mb auth set."
        AuthFailureKind.PASSWORD_MISMATCH ->
            "Server expected a different /register argument count or matching confirmation password."
        AuthFailureKind.REGISTRATION_DISABLED ->
            "In-game registration is disabled on this server; registration requires external site/admin."
        AuthFailureKind.CAPTCHA_REQUIRED ->
            "Server requires a human CAPTCHA/anti-bot check. Stop automation and ask the human to complete it."
        AuthFailureKind.TWO_FACTOR_REQUIRED ->
            "Server requires a 2FA/TOTP code. Stop automation and ask the human to enter their 2FA code."
        AuthFailureKind.RATE_LIMITED ->
            "Server rate-limited the auth command; wait a few seconds before retrying."
        AuthFailureKind.TIMEOUT_KICK ->
            "Server kicked the player for authentication timeout; reconnect and retry."
        AuthFailureKind.SERVER_ERROR ->
            "Server auth plugin reported an internal/database error; retry later."
    }

    internal data class CredentialResolution(
        val password: String? = null,
        val source: AuthSource? = null,
        val targetTier: VaultTier? = null,
        val earlyStatus: String? = null,
        val earlyMessage: String? = null,
    )

    internal fun resolveDesiredAction(
        mode: String,
        detectedPrompt: AuthPromptKind,
        hasStoredCredential: Boolean,
    ): AuthActionKind = when (mode.trim().lowercase(Locale.ENGLISH)) {
        "login" -> AuthActionKind.LOGIN
        "register" -> AuthActionKind.REGISTER
        else -> when (detectedPrompt) {
            AuthPromptKind.REGISTER -> AuthActionKind.REGISTER
            AuthPromptKind.LOGIN -> AuthActionKind.LOGIN
            else -> if (hasStoredCredential) AuthActionKind.LOGIN else AuthActionKind.REGISTER
        }
    }

    @Suppress("LongParameterList")
    internal fun resolveCredentialForAction(
        vault: ServerAuthVault,
        found: VaultLookupResult?,
        action: AuthActionKind,
        allowAutoRegister: Boolean,
        isMcpCaller: Boolean,
        username: String,
    ): CredentialResolution {
        // Re-registering after a server wipe reuses the existing stored password (never overwrites!)
        if (found != null) {
            val src = if (found.source == VaultTier.USER) AuthSource.USER_VAULT else AuthSource.MCP_VAULT
            return CredentialResolution(password = found.entry.password, source = src, targetTier = found.source)
        }
        return if (action == AuthActionKind.REGISTER) {
            resolveRegisterCredential(vault, allowAutoRegister, isMcpCaller, username)
        } else {
            resolveMissingLoginCredential(vault, isMcpCaller)
        }
    }

    private fun resolveRegisterCredential(
        vault: ServerAuthVault,
        allowAutoRegister: Boolean,
        isMcpCaller: Boolean,
        username: String,
    ): CredentialResolution {
        if (!allowAutoRegister) {
            return CredentialResolution(
                earlyStatus = "NO_CREDENTIAL",
                earlyMessage = "Auto-register is disabled and no credential is stored for this account",
            )
        }
        if (!isMcpCaller && !vault.isUserVaultUnlocked()) {
            val msg = if (vault.isUserVaultInitialized()) {
                "User Vault is locked; unlock it (.mb auth unlock or Vault UI) before human AutoRegister"
            } else {
                "User Vault is not initialized; run .mb auth init <masterPassword> first"
            }
            return CredentialResolution(earlyStatus = "LOCKED_VAULT", earlyMessage = msg)
        }
        val generated = AuthVaultCrypto.generateCompliantPassword(username)
        val tier = if (isMcpCaller) VaultTier.MCP else VaultTier.USER
        return CredentialResolution(password = generated, source = AuthSource.GENERATED, targetTier = tier)
    }

    private fun resolveMissingLoginCredential(
        vault: ServerAuthVault,
        isMcpCaller: Boolean,
    ): CredentialResolution {
        val lockedHint = vault.isUserVaultInitialized() && !vault.isUserVaultUnlocked()
        val status = if (lockedHint && !isMcpCaller) "LOCKED_VAULT" else "NO_CREDENTIAL"
        val msg = if (lockedHint) {
            "No MCP credential found and User Vault is locked; unlock User Vault or add via .mb auth set"
        } else {
            "No credential stored for this server and username"
        }
        return CredentialResolution(earlyStatus = status, earlyMessage = msg)
    }
}
