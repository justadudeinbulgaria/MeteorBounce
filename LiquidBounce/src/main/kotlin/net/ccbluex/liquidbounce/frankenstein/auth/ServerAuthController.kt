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

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.ChatReceiveEvent
import net.ccbluex.liquidbounce.event.events.DisconnectEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.ScreenEvent
import net.ccbluex.liquidbounce.event.events.TitleEvent
import net.ccbluex.liquidbounce.event.events.TransferOrigin
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.module.modules.misc.ModuleAutoAccount
import net.ccbluex.liquidbounce.integration.interop.mcp.McpChatHistory
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.client.gui.components.AbstractButton
import net.minecraft.client.gui.components.AbstractWidget
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.components.events.ContainerEventHandler
import net.minecraft.client.gui.components.events.GuiEventListener
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.dialog.DialogScreen
import net.minecraft.client.gui.screens.multiplayer.ServerReconfigScreen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.client.input.MouseButtonInfo
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket
import java.util.Locale

enum class AuthPhase {
    IDLE,
    PROMPT_DETECTED,
    SUBMITTING,
    AWAITING_RESULT,
    AUTHENTICATED,
    FAILED,
    REQUIRES_HUMAN,
}

enum class AuthPromptKind {
    NONE,
    LOGIN,
    REGISTER,
    PREMIUM_CHOICE,
}

enum class AuthSource {
    USER_VAULT,
    MCP_VAULT,
    GENERATED,
    MANUAL,
}

enum class AuthActionKind {
    NONE,
    LOGIN,
    REGISTER,
}

/** Secret-free outcome report safe for MCP JSON, CLI output, and logs. */
data class AuthExecutionReport(
    val status: String,
    val actionTaken: AuthActionKind,
    val credentialSaved: Boolean,
    val credentialSource: AuthSource?,
    val pluginGuess: AuthPlugin,
    val failureKind: AuthFailureKind?,
    val attemptsRemaining: Int?,
    val hasPreviousPasswordBackup: Boolean,
    val serverMessage: String?,
    val suggestedAction: String?,
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "status" to status,
        "actionTaken" to actionTaken.name,
        "credentialSaved" to credentialSaved,
        "credentialSource" to credentialSource?.name,
        "pluginGuess" to pluginGuess.name,
        "failureKind" to failureKind?.name,
        "attemptsRemaining" to attemptsRemaining,
        "hasPreviousPasswordBackup" to hasPreviousPasswordBackup,
        "serverMessage" to serverMessage,
        "suggestedAction" to suggestedAction,
    )
}

/** Secret-free snapshot of the current connection's auth state. */
data class AuthSessionSnapshot(
    val serverKey: String?,
    val username: String?,
    val phase: AuthPhase,
    val detectedPrompt: AuthPromptKind,
    val detectedPlugin: AuthPlugin,
    val dialogOpen: Boolean,
    val userVaultInitialized: Boolean,
    val userVaultUnlocked: Boolean,
    val hasUserCredential: Boolean?,
    val hasMcpCredential: Boolean,
    val hasPreviousPasswordBackup: Boolean,
    val lastFailureKind: AuthFailureKind?,
    val lastServerMessage: String?,
    val attemptsRemaining: Int?,
    val pendingUserSaves: Int,
    val mcpAccountsCount: Int,
)

internal data class AuthSubmissionCommand(
    val action: AuthActionKind,
    val commandName: String,
    val password: String,
    val repeatPassword: Boolean,
    val preferDialog: Boolean,
)

internal data class PendingAuthAttempt(
    val serverKey: String,
    val username: String,
    val action: AuthActionKind,
    val password: String,
    val repeatPassword: Boolean,
    val commandName: String,
    val source: AuthSource,
    val targetTier: VaultTier,
    val startedAtMs: Long,
    val transientNoPersist: Boolean = false,
    var usageRetries: Int = 0,
    var rateRetries: Int = 0,
    var retryAtMs: Long? = null,
)

internal data class OutgoingAuthParse(
    val action: AuthActionKind,
    val password: String,
    val repeatPassword: Boolean?,
    val commandName: String?,
)

/**
 * Pure, headless-testable authentication state machine shared by `ModuleAutoAccount` and MCP `serverAuth`.
 * Enforces commit-on-success, zero brute-force retries, single usage/rate-limit retry, and passive
 * capture of manual `/login`, `/register`, and `/changepassword` commands.
 */
@Suppress("LargeClass")
internal class ServerAuthEngine(
    private val vaultProvider: () -> ServerAuthVault,
) {

    companion object {
        const val RATE_LIMIT_RETRY_DELAY_MS = 2_500L
        const val RECONFIG_FRESHNESS_MS = 15_000L

        private val NON_RETRYABLE_FAILURES = setOf(
            AuthFailureKind.WRONG_PASSWORD,
            AuthFailureKind.MAX_REGISTRATIONS,
            AuthFailureKind.REGISTRATION_DISABLED,
            AuthFailureKind.PASSWORD_POLICY,
        )

        fun parseOutgoingAuthCommand(rawCommand: String): OutgoingAuthParse? =
            ServerAuthCommandParser.parseOutgoingAuthCommand(rawCommand)

        fun suggestedActionFor(kind: AuthFailureKind, hasBackup: Boolean): String =
            ServerAuthCommandParser.suggestedActionFor(kind, hasBackup)
    }

    private val lock = Any()

    @Volatile
    var serverKey: String? = null
        private set

    @Volatile
    var username: String? = null
        private set

    @Volatile
    var phase: AuthPhase = AuthPhase.IDLE
        private set

    @Volatile
    var detectedPrompt: AuthPromptKind = AuthPromptKind.NONE
        private set

    @Volatile
    var detectedPlugin: AuthPlugin = AuthPlugin.UNKNOWN
        private set

    @Volatile
    var detectedCommandHint: String? = null
        private set

    @Volatile
    var detectedRepeatHint: Boolean? = null
        private set

    @Volatile
    var dialogOpen: Boolean = false
        private set

    @Volatile
    var lastFailureKind: AuthFailureKind? = null
        private set

    @Volatile
    var lastServerMessage: String? = null
        private set

    @Volatile
    var attemptsRemaining: Int? = null
        private set

    @Volatile
    var lastReport: AuthExecutionReport? = null
        private set

    private var pendingAttempt: PendingAuthAttempt? = null
    private var reconfigTransferPending: Boolean = false
    private var waiter: CompletableDeferred<AuthExecutionReport>? = null
    private val rejectedCredentials = HashSet<String>()

    fun onConnectionContext(server: String?, user: String?) {
        synchronized(lock) {
            val normServer = server?.takeIf { it.isNotBlank() }?.let(ServerAuthVault::normalizeServerKey)
            val normUser = user?.takeIf { it.isNotBlank() }?.let(ServerAuthVault::normalizeUsername)
            val changed = normServer != serverKey || !normUser.equals(username, ignoreCase = true)
            if (changed) {
                resetSessionLocked(preserveAuthenticated = false)
                serverKey = normServer
                username = normUser
            }
        }
    }

    fun onWorldChange(server: String?, user: String?) {
        synchronized(lock) {
            val normServer = server?.takeIf { it.isNotBlank() }?.let(ServerAuthVault::normalizeServerKey)
            val normUser = user?.takeIf { it.isNotBlank() }?.let(ServerAuthVault::normalizeUsername)
            val sameEndpoint = normServer != null && normServer == serverKey &&
                normUser.equals(username, ignoreCase = true)
            val preserveAuth = (reconfigTransferPending && phase == AuthPhase.AUTHENTICATED) ||
                (sameEndpoint && phase == AuthPhase.AUTHENTICATED)
            reconfigTransferPending = false
            if (preserveAuth) {
                // Keep AUTHENTICATED across Velocity auth-limbo -> gameplay backend swap
                dialogOpen = false
                detectedPrompt = AuthPromptKind.NONE
                phase = AuthPhase.AUTHENTICATED
            } else {
                resetSessionLocked(preserveAuthenticated = false)
                serverKey = normServer
                username = normUser
            }
        }
    }

    fun onServerReconfigTransfer(nowMs: Long = System.currentTimeMillis()): AuthExecutionReport? = synchronized(lock) {
        val attempt = pendingAttempt
        val isFresh = attempt != null && (nowMs - attempt.startedAtMs) <= RECONFIG_FRESHNESS_MS
        if (attempt != null && isFresh && lastFailureKind == null) {
            reconfigTransferPending = true
            completeSuccessLocked(attempt, "Server reconfiguration transfer", nowMs)
        } else {
            reconfigTransferPending = (phase == AuthPhase.AUTHENTICATED)
            null
        }
    }

    fun onDisconnect(reasonText: String?): AuthExecutionReport? = synchronized(lock) {
        val clean = reasonText?.let(AuthPromptClassifier::stripFormatting)?.takeIf { it.isNotEmpty() }
        val signal = clean?.let { AuthPromptClassifier.classifyMessage(it, isPlayerChat = false) }
        val failKind = (signal as? AuthSignal.Failure)?.kind
        val attempt = pendingAttempt
        pendingAttempt = null
        reconfigTransferPending = false
        dialogOpen = false

        val report = if (attempt != null || waiter != null || failKind != null) {
            val status = if (failKind != null) "FAILED" else "DISCONNECTED"
            val r = buildReportLocked(
                status = status,
                action = attempt?.action ?: AuthActionKind.NONE,
                saved = false,
                source = attempt?.source,
                failureKind = failKind,
                message = clean ?: "Disconnected from server",
            )
            lastReport = r
            waiter?.complete(r)
            waiter = null
            r
        } else {
            null
        }
        val preservedFailure = failKind ?: lastFailureKind
        val preservedMessage = clean ?: lastServerMessage
        resetSessionLocked(preserveAuthenticated = false)
        lastFailureKind = preservedFailure
        lastServerMessage = preservedMessage
        serverKey = null
        username = null
        report
    }

    fun clearSessionSecrets() {
        synchronized(lock) {
            resetSessionLocked(preserveAuthenticated = false)
            serverKey = null
            username = null
            lastReport = null
        }
    }

    fun onDialogClosed() {
        synchronized(lock) { dialogOpen = false }
    }

    /** Records a passive manual auth attempt (chat `/login`, `/register`, `/changepassword`). */
    fun onOutgoingCommand(rawCommand: String, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val parsed = ServerAuthCommandParser.parseOutgoingAuthCommand(
                rawCommand = rawCommand,
                allowShortRegisterAlias = detectedPrompt == AuthPromptKind.REGISTER && phase != AuthPhase.AUTHENTICATED,
                onlyPasswordChange = phase == AuthPhase.AUTHENTICATED,
            ) ?: return
            val cur = pendingAttempt
            // Do not clobber our own programmatic submission
            if (cur != null && cur.source != AuthSource.MANUAL && cur.password == parsed.password) {
                return
            }
            val srv = serverKey ?: return
            val usr = username ?: return
            pendingAttempt = PendingAuthAttempt(
                serverKey = srv,
                username = usr,
                action = parsed.action,
                password = parsed.password,
                repeatPassword = parsed.repeatPassword ?: true,
                commandName = parsed.commandName ?: if (parsed.action == AuthActionKind.REGISTER) "register" else "login",
                source = AuthSource.MANUAL,
                targetTier = VaultTier.USER,
                startedAtMs = nowMs,
            )
            if (phase == AuthPhase.IDLE || phase == AuthPhase.PROMPT_DETECTED) {
                phase = AuthPhase.AWAITING_RESULT
            }
        }
    }

    /**
     * Ingests a classified [AuthSignal]. Returns an optional retry command if a single safe retry
     * (1-arg/2-arg `PASSWORD_MISMATCH`) should be sent immediately.
     */
    fun onSignal(
        signal: AuthSignal,
        nowMs: Long = System.currentTimeMillis(),
    ): AuthSubmissionCommand? = synchronized(lock) {
        if (signal.pluginGuess != AuthPlugin.UNKNOWN) {
            detectedPlugin = signal.pluginGuess
        }
        when (signal) {
            is AuthSignal.PromptRegister -> handleRegisterPromptLocked(signal)
            is AuthSignal.PromptLogin -> handleLoginPromptLocked(signal)
            is AuthSignal.PromptPremiumChoice -> {
                if (phase == AuthPhase.IDLE) {
                    detectedPrompt = AuthPromptKind.PREMIUM_CHOICE
                    phase = AuthPhase.PROMPT_DETECTED
                }
                null
            }
            is AuthSignal.Success -> {
                handleSuccessSignalLocked(signal, nowMs)
                null
            }
            is AuthSignal.Failure -> handleFailureSignalLocked(signal, nowMs)
        }
    }

    /** Returns a due delayed rate-limit retry command, if scheduled and now >= retryAtMs. */
    fun pollScheduledRetry(nowMs: Long = System.currentTimeMillis()): AuthSubmissionCommand? = synchronized(lock) {
        val attempt = pendingAttempt ?: return@synchronized null
        val due = attempt.retryAtMs ?: return@synchronized null
        if (nowMs < due) return@synchronized null
        attempt.retryAtMs = null
        phase = AuthPhase.AWAITING_RESULT
        AuthSubmissionCommand(
            action = attempt.action,
            commandName = attempt.commandName,
            password = attempt.password,
            repeatPassword = attempt.repeatPassword,
            preferDialog = dialogOpen,
        )
    }

    /**
     * Prepares a blind auth submission (for either MCP or human `AutoAccount`).
     * Returns either an immediate [AuthExecutionReport] (e.g. `NO_CREDENTIAL`, `LOCKED_VAULT`,
     * `AUTHENTICATED`, `REQUIRES_HUMAN`) OR a ready [AuthSubmissionCommand] + waiter deferred.
     */
    @Suppress("LongParameterList")
    fun prepareSubmission(
        mode: String,
        allowAutoRegister: Boolean,
        isMcpCaller: Boolean,
        includeUserVault: Boolean,
        includeMcpVault: Boolean,
        defaultLoginCmd: String = "login",
        defaultRegisterCmd: String = "register",
        defaultRepeatOnRegister: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<AuthSubmissionCommand?, AuthExecutionReport?> = synchronized(lock) {
        val preconditionError = checkSubmissionPreconditionsLocked(mode)
        if (preconditionError != null) return@synchronized null to preconditionError

        val srv = serverKey!!
        val usr = username!!
        val vault = vaultProvider()
        val found = vault.lookup(srv, usr, includeUserVault = includeUserVault, includeMcpVault = includeMcpVault)
        val action = ServerAuthCommandParser.resolveDesiredAction(mode, detectedPrompt, found != null)
        val resolved = ServerAuthCommandParser.resolveCredentialForAction(
            vault = vault,
            found = found,
            action = action,
            allowAutoRegister = allowAutoRegister,
            isMcpCaller = isMcpCaller,
            username = usr,
        )
        if (resolved.earlyStatus != null) {
            return@synchronized null to earlyReportLocked(resolved.earlyStatus, resolved.earlyMessage)
        }
        val rejectKey = "$srv|${usr.lowercase(Locale.ENGLISH)}|${resolved.password}"
        if (rejectKey in rejectedCredentials) {
            return@synchronized null to earlyReportLocked(
                "FAILED",
                "This credential was already rejected during this connection; update it via .mb auth set or reconnect.",
                lastFailureKind ?: AuthFailureKind.WRONG_PASSWORD,
            )
        }

        val cmd = startPendingAttemptLocked(
            srv = srv,
            usr = usr,
            action = action,
            found = found,
            resolved = resolved,
            defaultLoginCmd = defaultLoginCmd,
            defaultRegisterCmd = defaultRegisterCmd,
            defaultRepeatOnRegister = defaultRepeatOnRegister,
            nowMs = nowMs,
        )
        cmd to null
    }

    /**
     * Prepares an in-memory, non-persisting Split Client Secondary auth submission so `P2` never
     * creates local vault files inside `split/<slot>/`.
     */
    @Suppress("LongParameterList")
    fun prepareTransientSplitSubmission(
        providedPassword: String?,
        allowAutoRegister: Boolean,
        defaultLoginCmd: String = "login",
        defaultRegisterCmd: String = "register",
        defaultRepeatOnRegister: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<AuthSubmissionCommand?, AuthExecutionReport?> = synchronized(lock) {
        val preconditionError = checkSubmissionPreconditionsLocked("auto")
        if (preconditionError != null) return@synchronized null to preconditionError

        val srv = serverKey!!
        val usr = username!!
        val resolved = resolveTransientSplitCredential(usr, providedPassword, allowAutoRegister)
            ?: return@synchronized null to earlyReportLocked(
                "NO_CREDENTIAL",
                "No credential stored on Primary and server prompt is not registration",
            )
        val (resolvedAction, resolvedPassword, resolvedSource) = resolved

        val rejectKey = "$srv|${usr.lowercase(Locale.ENGLISH)}|$resolvedPassword"
        if (rejectKey in rejectedCredentials) {
            return@synchronized null to earlyReportLocked(
                "FAILED",
                "This credential was already rejected during this connection; update it on Primary.",
                lastFailureKind ?: AuthFailureKind.WRONG_PASSWORD,
            )
        }

        val cmdName = resolveSplitCommandName(resolvedAction, defaultLoginCmd, defaultRegisterCmd)
        val repeat = detectedRepeatHint ?: defaultRepeatOnRegister
        pendingAttempt = PendingAuthAttempt(
            serverKey = srv,
            username = usr,
            action = resolvedAction,
            password = resolvedPassword,
            repeatPassword = repeat,
            commandName = cmdName,
            source = resolvedSource,
            targetTier = VaultTier.MCP,
            startedAtMs = nowMs,
            transientNoPersist = true,
        )
        lastFailureKind = null
        phase = AuthPhase.AWAITING_RESULT
        AuthSubmissionCommand(resolvedAction, cmdName, resolvedPassword, repeat, dialogOpen) to null
    }

    private fun resolveTransientSplitCredential(
        usr: String,
        providedPassword: String?,
        allowAutoRegister: Boolean,
    ): Triple<AuthActionKind, String, AuthSource>? {
        if (!providedPassword.isNullOrEmpty()) {
            val action = if (detectedPrompt == AuthPromptKind.REGISTER) {
                AuthActionKind.REGISTER
            } else {
                AuthActionKind.LOGIN
            }
            return Triple(action, providedPassword, AuthSource.USER_VAULT)
        }
        if (!allowAutoRegister || detectedPrompt == AuthPromptKind.LOGIN) {
            return null
        }
        return Triple(
            AuthActionKind.REGISTER,
            AuthVaultCrypto.generateCompliantPassword(usr),
            AuthSource.GENERATED,
        )
    }

    private fun resolveSplitCommandName(
        action: AuthActionKind,
        defaultLoginCmd: String,
        defaultRegisterCmd: String,
    ): String {
        val hintPrefix = if (action == AuthActionKind.REGISTER) "r" else "l"
        val fallback = if (action == AuthActionKind.REGISTER) defaultRegisterCmd else defaultLoginCmd
        return detectedCommandHint?.takeIf { it.startsWith(hintPrefix) } ?: fallback
    }

    private fun checkSubmissionPreconditionsLocked(mode: String): AuthExecutionReport? = when {
        phase == AuthPhase.AWAITING_RESULT ->
            earlyReportLocked("IN_PROGRESS", "An authentication attempt is already in flight")
        phase == AuthPhase.AUTHENTICATED && mode.equals("auto", ignoreCase = true) ->
            earlyReportLocked("AUTHENTICATED", lastServerMessage ?: "Already authenticated")
        phase == AuthPhase.REQUIRES_HUMAN ->
            earlyReportLocked("REQUIRES_HUMAN", lastServerMessage, lastFailureKind)
        serverKey == null ->
            earlyReportLocked("FAILED", "Not connected to a multiplayer server")
        username == null ->
            earlyReportLocked("FAILED", "Active player username unavailable")
        else -> null
    }

    @Suppress("LongParameterList")
    private fun startPendingAttemptLocked(
        srv: String,
        usr: String,
        action: AuthActionKind,
        found: VaultLookupResult?,
        resolved: ServerAuthCommandParser.CredentialResolution,
        defaultLoginCmd: String,
        defaultRegisterCmd: String,
        defaultRepeatOnRegister: Boolean,
        nowMs: Long,
    ): AuthSubmissionCommand {
        val cmdName = if (action == AuthActionKind.REGISTER) {
            detectedCommandHint?.takeIf { it.startsWith("r") } ?: defaultRegisterCmd
        } else {
            found?.entry?.preferredCommand ?: detectedCommandHint?.takeIf { it.startsWith("l") } ?: defaultLoginCmd
        }
        val repeat = found?.entry?.repeatOnRegister ?: detectedRepeatHint ?: defaultRepeatOnRegister
        val attempt = PendingAuthAttempt(
            serverKey = srv,
            username = usr,
            action = action,
            password = resolved.password!!,
            repeatPassword = repeat,
            commandName = cmdName,
            source = resolved.source!!,
            targetTier = resolved.targetTier!!,
            startedAtMs = nowMs,
        )
        pendingAttempt = attempt
        lastFailureKind = null
        phase = AuthPhase.AWAITING_RESULT
        return AuthSubmissionCommand(action, cmdName, attempt.password, repeat, dialogOpen)
    }

    private fun earlyReportLocked(
        status: String,
        message: String?,
        failureKind: AuthFailureKind? = null,
    ): AuthExecutionReport = buildReportLocked(status, AuthActionKind.NONE, false, null, failureKind, message)

    fun attachWaiter(): CompletableDeferred<AuthExecutionReport> = synchronized(lock) {
        waiter?.cancel()
        val next = CompletableDeferred<AuthExecutionReport>()
        waiter = next
        next
    }

    fun onWaitTimeout(): AuthExecutionReport = synchronized(lock) {
        val attempt = pendingAttempt
        pendingAttempt = null
        waiter = null
        if (phase == AuthPhase.AWAITING_RESULT) {
            phase = AuthPhase.FAILED
        }
        val report = buildReportLocked(
            status = "TIMED_OUT",
            action = attempt?.action ?: AuthActionKind.NONE,
            saved = false,
            source = attempt?.source,
            failureKind = lastFailureKind,
            message = lastServerMessage ?: "Timed out waiting for server auth confirmation",
        )
        lastReport = report
        report
    }

    fun isPreAuthLockExempt(): Boolean = synchronized(lock) {
        serverKey != null && phase != AuthPhase.AUTHENTICATED
    }

    fun snapshot(): AuthSessionSnapshot = synchronized(lock) {
        val vault = vaultProvider()
        val srv = serverKey
        val usr = username
        val hasUser = if (srv != null && usr != null) vault.hasCredential(srv, usr, VaultTier.USER) else null
        val hasMcp = if (srv != null && usr != null) vault.hasCredential(srv, usr, VaultTier.MCP) == true else false
        val lookup = if (srv != null && usr != null) vault.lookup(srv, usr) else null
        val hasBackup = lookup?.entry?.let { !it.previousPassword.isNullOrEmpty() && it.previousPasswordRemainingLogins > 0 } == true
        AuthSessionSnapshot(
            serverKey = srv,
            username = usr,
            phase = phase,
            detectedPrompt = detectedPrompt,
            detectedPlugin = detectedPlugin,
            dialogOpen = dialogOpen,
            userVaultInitialized = vault.isUserVaultInitialized(),
            userVaultUnlocked = vault.isUserVaultUnlocked(),
            hasUserCredential = hasUser,
            hasMcpCredential = hasMcp,
            hasPreviousPasswordBackup = hasBackup,
            lastFailureKind = lastFailureKind,
            lastServerMessage = lastServerMessage,
            attemptsRemaining = attemptsRemaining,
            pendingUserSaves = vault.pendingUserSaveCount(),
            mcpAccountsCount = vault.mcpEntryCount(),
        )
    }

    private fun handleRegisterPromptLocked(signal: AuthSignal.PromptRegister): AuthSubmissionCommand? {
        if (signal.dialogDetected) dialogOpen = true
        detectedCommandHint = signal.commandHint
        if (signal.repeatPasswordHint != null) detectedRepeatHint = signal.repeatPasswordHint
        if (phase != AuthPhase.AUTHENTICATED && phase != AuthPhase.FAILED && phase != AuthPhase.REQUIRES_HUMAN) {
            detectedPrompt = AuthPromptKind.REGISTER
            if (phase == AuthPhase.IDLE) phase = AuthPhase.PROMPT_DETECTED
        }
        return null
    }

    private fun handleLoginPromptLocked(signal: AuthSignal.PromptLogin): AuthSubmissionCommand? {
        if (signal.dialogDetected) dialogOpen = true
        detectedCommandHint = signal.commandHint
        if (signal.attemptsRemaining != null) attemptsRemaining = signal.attemptsRemaining
        if (phase != AuthPhase.AUTHENTICATED && phase != AuthPhase.FAILED && phase != AuthPhase.REQUIRES_HUMAN) {
            detectedPrompt = AuthPromptKind.LOGIN
            if (phase == AuthPhase.IDLE) phase = AuthPhase.PROMPT_DETECTED
        }
        return null
    }

    private fun handleSuccessSignalLocked(signal: AuthSignal.Success, nowMs: Long) {
        lastServerMessage = signal.rawMessage
        val attempt = pendingAttempt
        if (attempt != null) {
            completeSuccessLocked(attempt, signal.rawMessage, nowMs)
        } else {
            phase = AuthPhase.AUTHENTICATED
            lastFailureKind = null
            detectedPrompt = AuthPromptKind.NONE
            dialogOpen = false
            val report = buildReportLocked(
                status = "AUTHENTICATED",
                action = AuthActionKind.NONE,
                saved = false,
                source = null,
                failureKind = null,
                message = signal.rawMessage,
            )
            lastReport = report
            waiter?.complete(report)
            waiter = null
        }
    }

    private fun completeSuccessLocked(
        attempt: PendingAuthAttempt,
        message: String,
        nowMs: Long,
    ): AuthExecutionReport {
        val saved = if (attempt.transientNoPersist) {
            false
        } else {
            val vault = vaultProvider()
            val commit = vault.recordSuccessfulLogin(
                server = attempt.serverKey,
                username = attempt.username,
                usedPassword = attempt.password,
                preferredTier = attempt.targetTier,
                preferredCommand = attempt.commandName.takeIf { attempt.action == AuthActionKind.LOGIN },
                repeatOnRegister = attempt.repeatPassword.takeIf { attempt.action == AuthActionKind.REGISTER },
                lastResult = "AUTHENTICATED",
                nowMs = nowMs,
            )
            commit.status != VaultCommitStatus.STAGED_PENDING_UNLOCK
        }
        pendingAttempt = null
        phase = AuthPhase.AUTHENTICATED
        lastFailureKind = null
        lastServerMessage = message
        detectedPrompt = AuthPromptKind.NONE
        dialogOpen = false
        val report = buildReportLocked(
            status = "AUTHENTICATED",
            action = attempt.action,
            saved = saved,
            source = attempt.source,
            failureKind = null,
            message = message,
        )
        lastReport = report
        waiter?.complete(report)
        waiter = null
        return report
    }

    private fun handleFailureSignalLocked(signal: AuthSignal.Failure, nowMs: Long): AuthSubmissionCommand? {
        lastServerMessage = signal.rawMessage
        lastFailureKind = signal.kind
        if (signal.attemptsRemaining != null) attemptsRemaining = signal.attemptsRemaining

        val attempt = pendingAttempt
        if (signal.kind == AuthFailureKind.CAPTCHA_REQUIRED || signal.kind == AuthFailureKind.TWO_FACTOR_REQUIRED) {
            finalizeFailureLocked(attempt, signal, AuthPhase.REQUIRES_HUMAN, "REQUIRES_HUMAN", recordInVault = false)
            return null
        }

        val retry = tryScheduleSafeRetryLocked(attempt, signal.kind, nowMs)
        if (retry.handled) return retry.immediateCommand

        finalizeFailureLocked(attempt, signal, AuthPhase.FAILED, "FAILED", recordInVault = true)
        return null
    }

    private data class RetryOutcome(val handled: Boolean, val immediateCommand: AuthSubmissionCommand? = null)

    private fun tryScheduleSafeRetryLocked(
        attempt: PendingAuthAttempt?,
        kind: AuthFailureKind,
        nowMs: Long,
    ): RetryOutcome {
        if (attempt == null || attempt.source == AuthSource.MANUAL) return RetryOutcome(false)
        if (kind == AuthFailureKind.PASSWORD_MISMATCH &&
            attempt.action == AuthActionKind.REGISTER &&
            attempt.usageRetries == 0
        ) {
            attempt.usageRetries += 1
            val flipped = !attempt.repeatPassword
            pendingAttempt = attempt.copy(repeatPassword = flipped)
            return RetryOutcome(
                handled = true,
                immediateCommand = AuthSubmissionCommand(
                    AuthActionKind.REGISTER,
                    attempt.commandName,
                    attempt.password,
                    flipped,
                    dialogOpen,
                ),
            )
        }
        if (kind == AuthFailureKind.RATE_LIMITED && attempt.rateRetries == 0) {
            attempt.rateRetries += 1
            attempt.retryAtMs = nowMs + RATE_LIMIT_RETRY_DELAY_MS
            return RetryOutcome(handled = true)
        }
        return RetryOutcome(false)
    }

    private fun finalizeFailureLocked(
        attempt: PendingAuthAttempt?,
        signal: AuthSignal.Failure,
        nextPhase: AuthPhase,
        status: String,
        recordInVault: Boolean,
    ) {
        pendingAttempt = null
        phase = nextPhase
        if (attempt != null && signal.kind in NON_RETRYABLE_FAILURES) {
            rejectedCredentials.add("${attempt.serverKey}|${attempt.username.lowercase(Locale.ENGLISH)}|${attempt.password}")
        }
        if (recordInVault &&
            attempt != null &&
            !attempt.transientNoPersist &&
            attempt.source != AuthSource.GENERATED &&
            attempt.source != AuthSource.MANUAL
        ) {
            vaultProvider().recordLastResult(attempt.serverKey, attempt.username, signal.kind.name)
        }
        val report = buildReportLocked(
            status = status,
            action = attempt?.action ?: AuthActionKind.NONE,
            saved = false,
            source = attempt?.source,
            failureKind = signal.kind,
            message = signal.rawMessage,
        )
        lastReport = report
        waiter?.complete(report)
        waiter = null
    }

    private fun buildReportLocked(
        status: String,
        action: AuthActionKind,
        saved: Boolean,
        source: AuthSource?,
        failureKind: AuthFailureKind?,
        message: String?,
    ): AuthExecutionReport {
        val srv = serverKey
        val usr = username
        val hasBackup = if (srv != null && usr != null) {
            vaultProvider().lookup(srv, usr)?.entry?.let {
                !it.previousPassword.isNullOrEmpty() && it.previousPasswordRemainingLogins > 0
            } == true
        } else {
            false
        }
        val suggestion = failureKind?.let { suggestedActionFor(it, hasBackup) }
        return AuthExecutionReport(
            status = status,
            actionTaken = action,
            credentialSaved = saved,
            credentialSource = source,
            pluginGuess = detectedPlugin,
            failureKind = failureKind,
            attemptsRemaining = attemptsRemaining,
            hasPreviousPasswordBackup = hasBackup,
            serverMessage = message,
            suggestedAction = suggestion,
        )
    }

    private fun resetSessionLocked(preserveAuthenticated: Boolean) {
        if (!preserveAuthenticated) {
            phase = AuthPhase.IDLE
        }
        detectedPrompt = AuthPromptKind.NONE
        detectedPlugin = AuthPlugin.UNKNOWN
        detectedCommandHint = null
        detectedRepeatHint = null
        dialogOpen = false
        lastFailureKind = null
        lastServerMessage = null
        attemptsRemaining = null
        pendingAttempt = null
        reconfigTransferPending = false
        rejectedCredentials.clear()
        waiter?.cancel()
        waiter = null
    }
}

/**
 * Live Minecraft event listener bridging [ServerAuthEngine] with Minecraft chat, titles,
 * MC 26.2 `DialogScreen`, `ServerReconfigScreen`, outgoing auth commands, `ModuleAutoAccount`, and MCP.
 */
internal object ServerAuthController : EventListener {

    private const val MIN_TIMEOUT_SECONDS = 5
    private const val MAX_TIMEOUT_SECONDS = 25
    private const val PREMIUM_WAIT_MS = 3_000L
    private const val MAX_WIDGET_DEPTH = 8

    internal val engine = ServerAuthEngine { ServerAuthVaults.active }

    @Volatile
    private var joinTick: Long = 0L

    @Volatile
    private var joinSettleTicks: Int = 20

    @Volatile
    private var tickCounter: Long = 0L

    @Volatile
    private var autoSubmittedForConnection: Boolean = false

    @Volatile
    private var notifiedLockedThisConnection: Boolean = false

    @Volatile
    private var pendingPremiumNoCommand: String? = null

    fun register() {
        running
    }

    fun clearSessionSecrets() {
        autoSubmittedForConnection = false
        notifiedLockedThisConnection = false
        pendingPremiumNoCommand = null
        engine.clearSessionSecrets()
    }

    fun isPreAuthLockExempt(): Boolean = engine.isPreAuthLockExempt()

    fun snapshot(): AuthSessionSnapshot {
        refreshConnectionContext()
        return engine.snapshot()
    }

    /** Called by `AuthVaultScreen` or `.mb auth unlock` when the human unlocks User Vault in-world. */
    fun onUserVaultUnlocked() {
        notifiedLockedThisConnection = false
        autoSubmittedForConnection = false
        if (ModuleAutoAccount.running) {
            maybeRunAutoAccountTick()
        }
    }

    fun triggerHumanAction(action: AuthActionKind): AuthExecutionReport {
        refreshConnectionContext()
        val mode = if (action == AuthActionKind.REGISTER) "register" else "login"
        val (cmd, early) = engine.prepareSubmission(
            mode = mode,
            allowAutoRegister = true,
            isMcpCaller = false,
            includeUserVault = true,
            includeMcpVault = ModuleAutoAccount.useMcpVaultFallback,
            defaultLoginCmd = ModuleAutoAccount.loginCommandSetting,
            defaultRegisterCmd = ModuleAutoAccount.registerCommandSetting,
            defaultRepeatOnRegister = ModuleAutoAccount.repeatPasswordOnRegisterSetting,
        )
        if (early != null) return early
        submitCommandOnGameThread(cmd!!)
        return AuthExecutionReport(
            status = "SUBMITTED",
            actionTaken = cmd.action,
            credentialSaved = false,
            credentialSource = null,
            pluginGuess = engine.detectedPlugin,
            failureKind = null,
            attemptsRemaining = engine.attemptsRemaining,
            hasPreviousPasswordBackup = engine.snapshot().hasPreviousPasswordBackup,
            serverMessage = "Submitted ${cmd.action.name.lowercase()} via vault",
            suggestedAction = null,
        )
    }

    suspend fun executeMcpAuth(
        mode: String = "auto",
        autoRegister: Boolean = true,
        handlePremiumPrompt: Boolean = false,
        timeoutSeconds: Int = 12,
    ): AuthExecutionReport {
        val boundedTimeoutSec = timeoutSeconds.coerceIn(MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS)

        withContext(Dispatchers.Minecraft) {
            refreshConnectionContext()
            inspectCurrentScreen()
        }

        if (handlePremiumPrompt && engine.detectedPrompt == AuthPromptKind.PREMIUM_CHOICE) {
            clickPremiumNoAction()
            waitForPromptAfterPremium()
        }

        val (cmd, early, deferred) = withContext(Dispatchers.Minecraft) {
            refreshConnectionContext()
            inspectCurrentScreen()
            val (submission, earlyReport) = engine.prepareSubmission(
                mode = mode,
                allowAutoRegister = autoRegister,
                isMcpCaller = true,
                includeUserVault = true,
                includeMcpVault = true,
            )
            if (earlyReport != null) {
                Triple(null, earlyReport, null)
            } else {
                val waiter = engine.attachWaiter()
                submitCommandOnGameThread(submission!!)
                Triple(submission, null, waiter)
            }
        }

        if (early != null) return early
        if (cmd == null || deferred == null) return engine.onWaitTimeout()

        return withTimeoutOrNull(boundedTimeoutSec * 1_000L) {
            deferred.await()
        } ?: engine.onWaitTimeout()
    }

    /**
     * Executes a vault-granted or auto-generated Split Secondary authentication attempt in memory
     * without persisting any vault files into Secondary's `split/<slot>/` directory.
     */
    suspend fun executeTransientSplitAuth(
        providedPassword: String?,
        allowAutoRegister: Boolean = true,
        timeoutSeconds: Int = 12,
    ): Pair<AuthExecutionReport, String?> {
        val boundedTimeoutSec = timeoutSeconds.coerceIn(MIN_TIMEOUT_SECONDS, MAX_TIMEOUT_SECONDS)

        withContext(Dispatchers.Minecraft) {
            refreshConnectionContext()
            inspectCurrentScreen()
        }

        if (engine.detectedPrompt == AuthPromptKind.PREMIUM_CHOICE) {
            clickPremiumNoAction()
            waitForPromptAfterPremium()
        }

        val (cmd, early, deferred) = withContext(Dispatchers.Minecraft) {
            refreshConnectionContext()
            inspectCurrentScreen()
            val (submission, earlyReport) = engine.prepareTransientSplitSubmission(
                providedPassword = providedPassword,
                allowAutoRegister = allowAutoRegister,
                defaultLoginCmd = ModuleAutoAccount.loginCommandSetting,
                defaultRegisterCmd = ModuleAutoAccount.registerCommandSetting,
                defaultRepeatOnRegister = ModuleAutoAccount.repeatPasswordOnRegisterSetting,
            )
            if (earlyReport != null) {
                Triple(null, earlyReport, null)
            } else {
                val waiter = engine.attachWaiter()
                submitCommandOnGameThread(submission!!)
                Triple(submission, null, waiter)
            }
        }

        if (early != null) return early to null
        if (cmd == null || deferred == null) return engine.onWaitTimeout() to null

        val report = withTimeoutOrNull(boundedTimeoutSec * 1_000L) {
            deferred.await()
        } ?: engine.onWaitTimeout()

        val newlyRegistered = if (
            report.status == "AUTHENTICATED" &&
            cmd.action == AuthActionKind.REGISTER &&
            providedPassword.isNullOrEmpty()
        ) {
            cmd.password
        } else {
            null
        }
        return report to newlyRegistered
    }

    @Suppress("unused")
    private val chatHandler = handler<ChatReceiveEvent> { event ->
        if (SelfDestruct.isDestructed) return@handler
        refreshConnectionContext()
        val isPlayerChat = event.type == ChatReceiveEvent.ChatType.CHAT_MESSAGE ||
            (event.type == ChatReceiveEvent.ChatType.DISGUISED_CHAT_MESSAGE && !event.overlay)
        val signal = AuthPromptClassifier.classifyMessage(
            rawText = event.message,
            isPlayerChat = isPlayerChat,
            config = classifierConfig(),
        ) ?: return@handler
        if (signal is AuthSignal.PromptPremiumChoice) {
            val noAction = McpChatHistory.extractClickActions(event.textData).firstOrNull { act ->
                act.action == "RUN_COMMAND" && act.label.contains("no", ignoreCase = true)
            }
            pendingPremiumNoCommand = noAction?.value?.trim()?.removePrefix("/")?.takeIf { it.isNotEmpty() }
        }
        processSignal(signal)
    }

    @Suppress("unused")
    private val titleHandler = handler<TitleEvent.Title> { event ->
        if (SelfDestruct.isDestructed) return@handler
        val txt = event.text?.string ?: return@handler
        val signal = AuthPromptClassifier.classifyMessage(txt, isPlayerChat = false, config = classifierConfig())
            ?: return@handler
        processSignal(signal)
    }

    @Suppress("unused")
    private val subtitleHandler = handler<TitleEvent.Subtitle> { event ->
        if (SelfDestruct.isDestructed) return@handler
        val txt = event.text?.string ?: return@handler
        val signal = AuthPromptClassifier.classifyMessage(txt, isPlayerChat = false, config = classifierConfig())
            ?: return@handler
        processSignal(signal)
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (SelfDestruct.isDestructed) return@handler
        if (event.origin == TransferOrigin.INCOMING) {
            val disc = event.packet as? ClientboundDisconnectPacket ?: return@handler
            autoSubmittedForConnection = false
            notifiedLockedThisConnection = false
            pendingPremiumNoCommand = null
            engine.onDisconnect(disc.reason().string)
            return@handler
        }
        if (event.origin != TransferOrigin.OUTGOING || !ModuleAutoAccount.captureManualLoginsSetting) return@handler
        val pkt = event.packet as? ServerboundChatCommandPacket ?: return@handler
        refreshConnectionContext()
        engine.onOutgoingCommand(pkt.command())
    }

    @Suppress("unused")
    private val screenHandler = handler<ScreenEvent> { event ->
        if (SelfDestruct.isDestructed) return@handler
        val screen = event.screen
        when (screen) {
            is ServerReconfigScreen -> engine.onServerReconfigTransfer()
            is DisconnectedScreen -> engine.onDisconnect(screen.title.string)
            is DialogScreen<*> -> {
                refreshConnectionContext()
                classifyDialogScreen(screen)?.let(::processSignal)
            }
            null -> engine.onDialogClosed()
        }
    }

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> { event ->
        if (event.world != null) {
            joinTick = tickCounter
            joinSettleTicks = ModuleAutoAccount.joinSettleDelayRange.random()
            autoSubmittedForConnection = false
            notifiedLockedThisConnection = false
            pendingPremiumNoCommand = null
            engine.onWorldChange(currentServerKey(), currentUsername())
        }
    }

    @Suppress("unused")
    private val disconnectHandler = handler<DisconnectEvent> {
        autoSubmittedForConnection = false
        notifiedLockedThisConnection = false
        pendingPremiumNoCommand = null
        if (engine.serverKey != null) {
            val reason = (mc.gui.screen() as? DisconnectedScreen)?.title?.string
            engine.onDisconnect(reason)
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        if (SelfDestruct.isDestructed) return@handler
        tickCounter++
        engine.pollScheduledRetry()?.let(::submitCommandOnGameThread)
        if (mc.gui.screen() is DialogScreen<*> && !engine.dialogOpen) {
            refreshConnectionContext()
            (mc.gui.screen() as? DialogScreen<*>)?.let(::classifyDialogScreen)?.let(::processSignal)
        }
        maybeRunAutoAccountTick()
    }

    private fun processSignal(signal: AuthSignal) {
        val retryCmd = engine.onSignal(signal)
        if (retryCmd != null) {
            submitCommandOnGameThread(retryCmd)
            return
        }
        if (signal is AuthSignal.Failure && ModuleAutoAccount.running) {
            val backup = engine.snapshot().hasPreviousPasswordBackup
            val hint = ServerAuthEngine.suggestedActionFor(signal.kind, backup)
            chat("§c[AutoAccount] ${signal.kind.name}: ${signal.rawMessage} §7— $hint")
        }
    }

    private fun maybeRunAutoAccountTick() {
        if (!isAutoAccountReadyToTrigger()) return
        val prompt = engine.detectedPrompt
        if (prompt == AuthPromptKind.PREMIUM_CHOICE) {
            if (ModuleAutoAccount.handlePremiumPromptSetting) {
                autoSubmittedForConnection = true
                clickPremiumNoActionOnGameThread()
            }
            return
        }
        if (!isPromptActionEnabled(prompt)) return
        dispatchAutoAccountSubmission()
    }

    private fun isAutoAccountReadyToTrigger(): Boolean {
        if (!ModuleAutoAccount.running || autoSubmittedForConnection) return false
        if (mc.player == null || mc.connection == null) return false
        if (tickCounter - joinTick < joinSettleTicks) return false
        return engine.phase == AuthPhase.PROMPT_DETECTED
    }

    private fun isPromptActionEnabled(prompt: AuthPromptKind): Boolean = when (prompt) {
        AuthPromptKind.LOGIN -> ModuleAutoAccount.autoLoginSetting
        AuthPromptKind.REGISTER -> ModuleAutoAccount.autoRegisterSetting
        else -> false
    }

    private fun dispatchAutoAccountSubmission() {
        val (cmd, early) = engine.prepareSubmission(
            mode = "auto",
            allowAutoRegister = ModuleAutoAccount.autoRegisterSetting,
            isMcpCaller = false,
            includeUserVault = true,
            includeMcpVault = ModuleAutoAccount.useMcpVaultFallback,
            defaultLoginCmd = ModuleAutoAccount.loginCommandSetting,
            defaultRegisterCmd = ModuleAutoAccount.registerCommandSetting,
            defaultRepeatOnRegister = ModuleAutoAccount.repeatPasswordOnRegisterSetting,
        )
        if (early != null) {
            if (early.status == "LOCKED_VAULT" && !notifiedLockedThisConnection) {
                notifiedLockedThisConnection = true
                chat("§e[AutoAccount] ${early.serverMessage}")
            }
            return
        }
        if (cmd != null) {
            autoSubmittedForConnection = true
            submitCommandOnGameThread(cmd)
        }
    }

    private fun submitCommandOnGameThread(cmd: AuthSubmissionCommand) {
        if (cmd.preferDialog && ModuleAutoAccount.handleServerDialogsSetting) {
            val screen = mc.gui.screen()
            if (screen is DialogScreen<*> && trySubmitDialogBlind(screen, cmd)) {
                return
            }
        }
        val conn = mc.player?.connection ?: return
        val fallback = if (cmd.action == AuthActionKind.REGISTER) "register" else "login"
        val safeCmd = ServerAuthCommandParser.sanitizeAuthCommandName(cmd.commandName, fallback)
        val wireCmd = if (cmd.action == AuthActionKind.REGISTER && cmd.repeatPassword) {
            "$safeCmd ${cmd.password} ${cmd.password}"
        } else {
            "$safeCmd ${cmd.password}"
        }
        conn.sendCommand(wireCmd)
    }

    private fun trySubmitDialogBlind(screen: Screen, cmd: AuthSubmissionCommand): Boolean {
        val widgets = collectScreenWidgets(screen)
        val editBoxes = widgets.filterIsInstance<EditBox>().filter { it.visible && it.active }
        val expectedBtnLabel = if (cmd.action == AuthActionKind.REGISTER) "register" else "login"
        val submitBtn = widgets.filterIsInstance<AbstractButton>().firstOrNull { btn ->
            btn.visible && btn.active && btn.message.string.trim().equals(expectedBtnLabel, ignoreCase = true)
        } ?: return false
        if (editBoxes.isEmpty()) return false
        // Fill only password / confirm-password EditBoxes (never email fields)
        val passwordBoxes = editBoxes.filter { box ->
            val lbl = box.message.string.lowercase(Locale.ENGLISH)
            "email" !in lbl && "code" !in lbl
        }.ifEmpty { editBoxes.take(if (cmd.action == AuthActionKind.REGISTER) 2 else 1) }
        for (box in passwordBoxes) {
            box.value = cmd.password
        }
        val cx = submitBtn.x + submitBtn.width / 2.0
        val cy = submitBtn.y + submitBtn.height / 2.0
        submitBtn.onPress(MouseButtonEvent(cx, cy, MouseButtonInfo(0, 0)))
        return true
    }

    private suspend fun clickPremiumNoAction() {
        withContext(Dispatchers.Minecraft) { clickPremiumNoActionOnGameThread() }
    }

    private fun clickPremiumNoActionOnGameThread() {
        val raw = pendingPremiumNoCommand ?: return
        pendingPremiumNoCommand = null
        if (raw.isNotEmpty()) {
            mc.player?.connection?.sendCommand(raw)
        }
    }

    private suspend fun waitForPromptAfterPremium() {
        val deadline = System.currentTimeMillis() + PREMIUM_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            delay(200L)
            val prompt = engine.detectedPrompt
            if (prompt == AuthPromptKind.LOGIN || prompt == AuthPromptKind.REGISTER) break
        }
    }

    private fun inspectCurrentScreen() {
        val screen = mc.gui.screen() as? DialogScreen<*> ?: return
        classifyDialogScreen(screen)?.let(::processSignal)
    }

    private fun classifyDialogScreen(screen: DialogScreen<*>): AuthSignal? {
        val widgets = collectScreenWidgets(screen)
        val editBoxes = widgets.filterIsInstance<EditBox>().filter { it.visible }
        val labels = widgets.map { it.message.string }
        return AuthPromptClassifier.classifyDialog(screen.title.string, labels, editBoxes.size)
    }

    private fun collectScreenWidgets(screen: Screen): List<AbstractWidget> {
        val out = ArrayList<AbstractWidget>()
        val seen = HashSet<AbstractWidget>()
        fun walk(listener: GuiEventListener, depth: Int) {
            if (depth > MAX_WIDGET_DEPTH) return
            if (listener is AbstractWidget && seen.add(listener)) out.add(listener)
            if (listener is ContainerEventHandler) {
                for (child in listener.children()) walk(child, depth + 1)
            }
        }
        for (child in screen.children()) walk(child, 0)
        return out
    }

    private fun refreshConnectionContext() {
        val srv = currentServerKey() ?: engine.serverKey
        val usr = currentUsername() ?: engine.username
        if (srv != null || usr != null) {
            engine.onConnectionContext(srv, usr)
        }
    }

    private fun currentServerKey(): String? {
        val fromCtx = ServerObserver.serverContext.endpointKey.takeIf { it.isNotBlank() }
        if (fromCtx != null) return fromCtx
        val client = net.minecraft.client.Minecraft.getInstance() ?: return null
        return client.currentServer?.ip?.takeIf { it.isNotBlank() }
    }

    private fun currentUsername(): String? {
        val client = net.minecraft.client.Minecraft.getInstance() ?: return null
        return client.player?.gameProfile?.name?.takeIf { it.isNotBlank() }
            ?: client.user?.name?.takeIf { it.isNotBlank() }
    }

    private fun classifierConfig(): AuthClassifierConfig = AuthClassifierConfig(
        customRegisterRegex = ModuleAutoAccount.customRegisterRegexSetting,
        customLoginRegex = ModuleAutoAccount.customLoginRegexSetting,
        defaultRepeatOnRegister = ModuleAutoAccount.repeatPasswordOnRegisterSetting,
    )
}
