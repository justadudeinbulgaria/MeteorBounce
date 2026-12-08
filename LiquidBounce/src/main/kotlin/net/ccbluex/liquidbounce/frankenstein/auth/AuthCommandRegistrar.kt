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
@file:Suppress("TooManyFunctions")

package net.ccbluex.liquidbounce.frankenstein.auth

import net.ccbluex.liquidbounce.features.command.McpCommandContext
import net.ccbluex.liquidbounce.features.command.arguments.ClientStringArgumentType
import net.ccbluex.liquidbounce.features.command.brigadier.CmdLiteralScope
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.ccbluex.liquidbounce.utils.client.warning
import net.minecraft.network.chat.Component
import java.util.Locale

/**
 * Registers `.mb auth ...` human-only CLI subcommands for the two-tier encrypted credential vault.
 * Hard-blocked whenever [CommandManager.isMcpCommandContext] is true (even under `McpTier.FULL`),
 * and never echoes plaintext passwords to chat or logs.
 */
internal object AuthCommandRegistrar {

    const val MCP_BLOCK_ERROR =
        "Security block: .mb auth commands are human-only and cannot be invoked from MCP (use blind serverAuth instead)"

    fun register(scope: CmdLiteralScope, say: (Component) -> Unit) {
        scope.literal("auth") {
            exec {
                requireHumanCaller()
                reportStatus(say)
                1
            }
            literal("status") {
                exec {
                    requireHumanCaller()
                    reportStatus(say)
                    1
                }
            }
            literal("ui") {
                exec {
                    requireHumanCaller()
                    mc.schedule { mc.gui.setScreen(AuthVaultScreen(mc.gui.screen())) }
                    1
                }
            }
            registerInitAndUnlockSubcommands(say)
            registerLockAndPasswdSubcommands(say)
            registerSetAndMarkSubcommands(say)
            registerManageSubcommands(say)
            registerTriggerSubcommands(say)
        }
    }

    private fun CmdLiteralScope.registerInitAndUnlockSubcommands(say: (Component) -> Unit) {
        literal("init") {
            argument("masterPassword", ClientStringArgumentType.word()) { masterPwArg ->
                exec { ctx ->
                    requireHumanCaller()
                    val pw = ctx.get(masterPwArg).toCharArray()
                    try {
                        ServerAuthVaults.active.initializeUserVault(pw)
                        say(regular("[AuthVault] User Vault initialized & unlocked (AES-256-GCM, 600k PBKDF2)."))
                        ServerAuthController.onUserVaultUnlocked()
                    } catch (@Suppress("TooGenericExceptionCaught") err: Exception) {
                        say(warning("[AuthVault] ${err.message}"))
                    } finally {
                        AuthVaultCrypto.zeroize(pw)
                    }
                    1
                }
            }
        }
        literal("unlock") {
            argument("masterPassword", ClientStringArgumentType.word()) { masterPwArg ->
                exec { ctx ->
                    requireHumanCaller()
                    val pw = ctx.get(masterPwArg).toCharArray()
                    try {
                        val ok = ServerAuthVaults.active.unlockUserVault(pw)
                        if (ok) {
                            say(regular("[AuthVault] User Vault unlocked."))
                            ServerAuthController.onUserVaultUnlocked()
                        } else {
                            say(warning("[AuthVault] Wrong master password (or vault not initialized)."))
                        }
                    } catch (@Suppress("TooGenericExceptionCaught") err: Exception) {
                        say(warning("[AuthVault] ${err.message ?: "Failed to unlock vault"}"))
                    } finally {
                        AuthVaultCrypto.zeroize(pw)
                    }
                    1
                }
            }
        }
    }

    private fun CmdLiteralScope.registerLockAndPasswdSubcommands(say: (Component) -> Unit) {
        literal("lock") {
            exec {
                requireHumanCaller()
                ServerAuthVaults.active.lockUserVault()
                say(regular("[AuthVault] User Vault locked and decrypted keys wiped from memory."))
                1
            }
        }
        literal("passwd") {
            argument("oldPassword", ClientStringArgumentType.word()) { oldPwArg ->
                argument("newPassword", ClientStringArgumentType.word()) { newPwArg ->
                    exec { ctx ->
                        requireHumanCaller()
                        val oldPw = ctx.get(oldPwArg).toCharArray()
                        val newPw = ctx.get(newPwArg).toCharArray()
                        try {
                            val ok = ServerAuthVaults.active.changeMasterPassword(oldPw, newPw)
                            if (ok) {
                                say(regular("[AuthVault] Master password rotated & User Vault re-encrypted."))
                            } else {
                                say(warning("[AuthVault] Wrong current master password."))
                            }
                        } finally {
                            AuthVaultCrypto.zeroize(oldPw)
                            AuthVaultCrypto.zeroize(newPw)
                        }
                        1
                    }
                }
            }
        }
    }

    private fun CmdLiteralScope.registerSetAndMarkSubcommands(say: (Component) -> Unit) {
        literal("set") {
            argument("server", ClientStringArgumentType.word()) { serverArg ->
                argument("username", ClientStringArgumentType.word()) { userArg ->
                    argument("password", ClientStringArgumentType.word()) { pwArg ->
                        optional("tier", ClientStringArgumentType.word(), default = "user") { tierArg ->
                            exec { ctx ->
                                requireHumanCaller()
                                val tier = parseTier(ctx.get(tierArg))
                                saveEntry(ctx.get(serverArg), ctx.get(userArg), ctx.get(pwArg), tier, say)
                                1
                            }
                        }
                    }
                }
            }
        }
        literal("mark") {
            argument("server", ClientStringArgumentType.word()) { serverArg ->
                argument("username", ClientStringArgumentType.word()) { userArg ->
                    argument("tier", ClientStringArgumentType.word()) { tierArg ->
                        exec { ctx ->
                            requireHumanCaller()
                            handleMark(ctx.get(serverArg), ctx.get(userArg), ctx.get(tierArg), say)
                            1
                        }
                    }
                }
            }
        }
    }

    private fun CmdLiteralScope.registerManageSubcommands(say: (Component) -> Unit) {
        literal("rollback") {
            argument("server", ClientStringArgumentType.word()) { serverArg ->
                argument("username", ClientStringArgumentType.word()) { userArg ->
                    exec { ctx ->
                        requireHumanCaller()
                        handleRollback(ctx.get(serverArg), ctx.get(userArg), say)
                        1
                    }
                }
            }
        }
        literal("remove") {
            argument("server", ClientStringArgumentType.word()) { serverArg ->
                argument("username", ClientStringArgumentType.word()) { userArg ->
                    exec { ctx ->
                        requireHumanCaller()
                        handleRemove(ctx.get(serverArg), ctx.get(userArg), say)
                        1
                    }
                }
            }
        }
        literal("list") {
            exec {
                requireHumanCaller()
                listEntries(say)
                1
            }
        }
    }

    private fun handleMark(rawServer: String, rawUser: String, rawTier: String, say: (Component) -> Unit) {
        runCatching {
            val srv = resolveServerArg(rawServer)
            val usr = resolveUserArg(rawUser)
            val tier = parseTier(rawTier)
            val ok = ServerAuthVaults.active.markEntryTier(srv, usr, tier)
            if (ok) {
                say(regular("[AuthVault] Marked $usr@$srv as ${tier.name}."))
            } else {
                say(warning("[AuthVault] No entry found for $usr@$srv."))
            }
        }.onFailure { say(warning("[AuthVault] ${it.message}")) }
    }

    private fun handleRollback(rawServer: String, rawUser: String, say: (Component) -> Unit) {
        val srv = resolveServerArg(rawServer)
        val usr = resolveUserArg(rawUser)
        val ok = ServerAuthVaults.active.rollbackEntry(srv, usr)
        if (ok) {
            say(regular("[AuthVault] Rolled back $usr@$srv to its previous password backup."))
        } else {
            say(warning("[AuthVault] No previous password backup available for $usr@$srv."))
        }
    }

    private fun handleRemove(rawServer: String, rawUser: String, say: (Component) -> Unit) {
        val srv = resolveServerArg(rawServer)
        val usr = resolveUserArg(rawUser)
        val ok = ServerAuthVaults.active.removeEntry(srv, usr)
        if (ok) {
            say(regular("[AuthVault] Removed credential for $usr@$srv."))
        } else {
            say(warning("[AuthVault] No credential found for $usr@$srv."))
        }
    }

    private fun CmdLiteralScope.registerTriggerSubcommands(say: (Component) -> Unit) {
        literal("login") {
            exec {
                requireHumanCaller()
                val report = ServerAuthController.triggerHumanAction(AuthActionKind.LOGIN)
                say(regular("[AuthVault] Login: ${report.status} (${report.serverMessage ?: "sent"})"))
                1
            }
        }
        literal("register") {
            exec {
                requireHumanCaller()
                val report = ServerAuthController.triggerHumanAction(AuthActionKind.REGISTER)
                say(regular("[AuthVault] Register: ${report.status} (${report.serverMessage ?: "sent"})"))
                1
            }
        }
    }

    private fun saveEntry(
        rawServer: String,
        rawUser: String,
        password: String,
        tier: VaultTier,
        say: (Component) -> Unit,
    ) {
        runCatching {
            val srv = resolveServerArg(rawServer)
            val usr = resolveUserArg(rawUser)
            val saved = ServerAuthVaults.active.putEntry(srv, usr, password, tier)
            val backupNote = if (saved.previousPasswordRemainingLogins > 0) {
                " (previous password retained for ${saved.previousPasswordRemainingLogins} logins)"
            } else {
                ""
            }
            say(regular("[AuthVault] Saved encrypted ${tier.name} credential for ${saved.username}@${saved.serverKey}$backupNote."))
        }.onFailure { say(warning("[AuthVault] ${it.message}")) }
    }

    private fun reportStatus(say: (Component) -> Unit) {
        val snap = ServerAuthController.snapshot()
        val vault = ServerAuthVaults.active
        val userState = when {
            snap.userVaultUnlocked -> "UNLOCKED (${vault.userEntryCount() ?: 0} entries)"
            snap.userVaultInitialized -> "LOCKED"
            else -> "UNINITIALIZED"
        }
        say(regular("--- MeteorBounce Encrypted Auth Vault ---"))
        say(regular("User Vault: ").append(variable(userState)))
        say(regular("MCP Vault: ").append(variable("${snap.mcpAccountsCount} account(s)")))
        if (snap.pendingUserSaves > 0) {
            say(warning("Pending captured logins awaiting unlock: ${snap.pendingUserSaves}"))
        }
        if (snap.serverKey != null) {
            say(
                regular("Current server: ")
                    .append(variable("${snap.username}@${snap.serverKey}"))
                    .append(regular(" · phase=${snap.phase.name} · plugin=${snap.detectedPlugin.name}")),
            )
            if (snap.lastFailureKind != null) {
                say(warning("Last failure: ${snap.lastFailureKind.name} (${snap.lastServerMessage ?: ""})"))
            }
        }
    }

    private fun listEntries(say: (Component) -> Unit) {
        val vault = ServerAuthVaults.active
        val entries = vault.listSummaries(includeUserVault = vault.isUserVaultUnlocked())
        if (entries.isEmpty()) {
            val hint = if (vault.isUserVaultInitialized() && !vault.isUserVaultUnlocked()) {
                " (User Vault is locked)"
            } else {
                ""
            }
            say(regular("[AuthVault] No visible credentials stored$hint."))
            return
        }
        say(regular("--- Stored Auth Credentials (${entries.size}) ---"))
        for (e in entries) {
            val backup = if (e.hasPreviousPasswordBackup) " [backup:${e.previousPasswordRemainingLogins}]" else ""
            say(regular(" • ${e.username}@${e.serverKey} [${e.tier.name}] logins=${e.successfulLogins}$backup"))
        }
    }

    private fun parseTier(raw: String): VaultTier = when (raw.trim().lowercase(Locale.ENGLISH)) {
        "mcp" -> VaultTier.MCP
        "user" -> VaultTier.USER
        else -> throw IllegalArgumentException("Expected tier 'user' or 'mcp' (got '$raw')")
    }

    private fun resolveServerArg(raw: String): String {
        if (raw.equals("current", ignoreCase = true)) {
            return ServerAuthController.snapshot().serverKey
                ?: error("Not connected to a multiplayer server")
        }
        return ServerAuthVault.normalizeServerKey(raw)
    }

    private fun resolveUserArg(raw: String): String {
        if (raw.equals("current", ignoreCase = true)) {
            return ServerAuthController.snapshot().username
                ?: error("Current player username unavailable")
        }
        return ServerAuthVault.normalizeUsername(raw)
    }

    internal fun requireHumanCaller() {
        check(!McpCommandContext.isMcpCommandContext()) { MCP_BLOCK_ERROR }
    }
}
