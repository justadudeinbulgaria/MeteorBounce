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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class ServerAuthControllerTest {

    private val fastIterations = 5_000

    @Test
    fun `failed registration never pollutes MCP vault while successful registration commits and re-logins`(
        @TempDir tempDir: Path,
    ) {
        val vault = ServerAuthVault(tempDir, pbkdf2Iterations = fastIterations)
        val engine = ServerAuthEngine { vault }
        engine.onConnectionContext("play.2p1j.org", "BotOne")

        // Server asks to register
        engine.onSignal(AuthSignal.PromptRegister(true, "register", false, AuthPlugin.AUTHME))
        val (cmd, early) = engine.prepareSubmission(
            mode = "auto",
            allowAutoRegister = true,
            isMcpCaller = true,
            includeUserVault = true,
            includeMcpVault = true,
        )
        assertNull(early)
        assertNotNull(cmd)
        assertEquals(AuthActionKind.REGISTER, cmd!!.action)
        assertEquals(12, cmd.password.length)

        // Review Focus #2: MAX_REGISTRATIONS failure -> must NOT save generated password!
        val waiter = engine.attachWaiter()
        val retry = engine.onSignal(
            AuthSignal.Failure(
                AuthFailureKind.MAX_REGISTRATIONS,
                "You have exceeded the maximum number of registrations (3/3)",
                null,
                AuthPlugin.AUTHME,
            ),
        )
        assertNull(retry)
        val failReport = waiter.getCompleted()
        assertEquals("FAILED", failReport.status)
        assertEquals(AuthFailureKind.MAX_REGISTRATIONS, failReport.failureKind)
        assertFalse(failReport.credentialSaved)
        assertEquals(0, vault.mcpEntryCount())

        // Now connect to a new server where registration succeeds -> saved cleanly to MCP Vault
        engine.onWorldChange("8b8t.me", "BotOne")
        engine.onSignal(AuthSignal.PromptRegister(true, "register", false, AuthPlugin.OPENLOGIN_NLOGIN))
        val (regCmd, _) = engine.prepareSubmission("auto", true, true, true, true)
        assertNotNull(regCmd)
        val regWaiter = engine.attachWaiter()
        engine.onSignal(AuthSignal.Success(AuthSuccessKind.REGISTER, "You have successfully registered.", AuthPlugin.OPENLOGIN_NLOGIN))
        val okReport = regWaiter.getCompleted()
        assertEquals("AUTHENTICATED", okReport.status)
        assertTrue(okReport.credentialSaved)
        assertEquals(AuthSource.GENERATED, okReport.credentialSource)
        assertEquals(1, vault.mcpEntryCount())

        // Reconnect: LOGIN prompt automatically reuses stored MCP credential!
        engine.onDisconnect("quit")
        engine.onConnectionContext("8b8t.me", "BotOne")
        engine.onSignal(AuthSignal.PromptLogin("login", false, 3, AuthPlugin.OPENLOGIN_NLOGIN))
        val (loginCmd, _) = engine.prepareSubmission("auto", true, true, true, true)
        assertNotNull(loginCmd)
        assertEquals(AuthActionKind.LOGIN, loginCmd!!.action)
        assertEquals(regCmd!!.password, loginCmd.password)
    }

    @Test
    fun `zero brute-force on wrong password, single retry on usage mismatch, and immediate halt on captcha or 2fa`(
        @TempDir tempDir: Path,
    ) {
        val vault = ServerAuthVault(tempDir, pbkdf2Iterations = fastIterations)
        vault.putEntry("mc.test.org", "Alice", "OldPass12345", VaultTier.MCP)
        val engine = ServerAuthEngine { vault }
        engine.onConnectionContext("mc.test.org", "Alice")

        // Wrong password: zero retries, attemptsRemaining reported
        engine.onSignal(AuthSignal.PromptLogin("login", false, 3, AuthPlugin.LIMBOAUTH))
        engine.prepareSubmission("auto", true, true, true, true)
        val wrongWaiter = engine.attachWaiter()
        val retryOnWrong = engine.onSignal(
            AuthSignal.Failure(AuthFailureKind.WRONG_PASSWORD, "Wrong password, 2 attempts left", 2, AuthPlugin.LIMBOAUTH),
        )
        assertNull(retryOnWrong)
        val wrongReport = wrongWaiter.getCompleted()
        assertEquals("FAILED", wrongReport.status)
        assertEquals(AuthFailureKind.WRONG_PASSWORD, wrongReport.failureKind)
        assertEquals(2, wrongReport.attemptsRemaining)

        // Single retry on PASSWORD_MISMATCH (flips 2-arg -> 1-arg /register), halts on 2nd failure
        engine.onWorldChange("singlearg.org", "Alice")
        engine.onSignal(AuthSignal.PromptRegister(true, "register", false, AuthPlugin.LOGINSECURITY))
        val (firstReg, _) = engine.prepareSubmission("register", true, true, true, true)
        assertTrue(firstReg!!.repeatPassword)
        val altRetry = engine.onSignal(
            AuthSignal.Failure(AuthFailureKind.PASSWORD_MISMATCH, "Usage: /register <password>", null, AuthPlugin.LOGINSECURITY),
        )
        assertNotNull(altRetry)
        assertFalse(altRetry!!.repeatPassword)
        val secondRetry = engine.onSignal(
            AuthSignal.Failure(AuthFailureKind.PASSWORD_MISMATCH, "Passwords didn't match", null, AuthPlugin.LOGINSECURITY),
        )
        assertNull(secondRetry)
        assertEquals(AuthPhase.FAILED, engine.phase)

        // CAPTCHA / 2FA halts immediately as REQUIRES_HUMAN
        engine.onWorldChange("captcha.org", "Alice")
        val capWaiter = engine.attachWaiter()
        engine.onSignal(AuthSignal.Failure(AuthFailureKind.CAPTCHA_REQUIRED, "Enter /captcha 1234", null, AuthPlugin.AUTHME))
        assertEquals(AuthPhase.REQUIRES_HUMAN, engine.phase)
        assertEquals("REQUIRES_HUMAN", capWaiter.getCompleted().status)
    }

    @Test
    fun `passive manual login capture updates password with 10-login retention and ignores failed manual attempts`(
        @TempDir tempDir: Path,
    ) {
        val vault = ServerAuthVault(tempDir, pbkdf2Iterations = fastIterations)
        vault.initializeUserVault("MasterKey#1".toCharArray())
        vault.putEntry("play.2p1j.org", "Hero", "InitialPw11", VaultTier.USER)

        val engine = ServerAuthEngine { vault }
        engine.onConnectionContext("play.2p1j.org", "Hero")

        // Failed manual /login must be discarded
        engine.onOutgoingCommand("login BadGuess99")
        engine.onSignal(AuthSignal.Failure(AuthFailureKind.WRONG_PASSWORD, "Wrong password!", null, AuthPlugin.AUTHME))
        assertEquals("InitialPw11", vault.lookup("play.2p1j.org", "Hero")!!.entry.password)
        assertNull(vault.lookup("play.2p1j.org", "Hero")!!.entry.previousPassword)

        // Successful manual /login with rotated password saves new password & retains InitialPw11 for 10 logins
        engine.onOutgoingCommand("login RotatedPw22")
        engine.onSignal(AuthSignal.Success(AuthSuccessKind.LOGIN, "Successful login!", AuthPlugin.AUTHME))
        val updated = vault.lookup("play.2p1j.org", "Hero")!!.entry
        assertEquals("RotatedPw22", updated.password)
        assertEquals("InitialPw11", updated.previousPassword)
        assertEquals(10, updated.previousPasswordRemainingLogins)
    }

    @Test
    fun `blind MCP auth uses unlocked User Vault without exposing secret and re-registers with stored pw on wipe`(
        @TempDir tempDir: Path,
    ) {
        val vault = ServerAuthVault(tempDir, pbkdf2Iterations = fastIterations)
        vault.initializeUserVault("HumanSecret!9".toCharArray())
        vault.putEntry("8b8t.me", "MainUser", "SuperSecretPw99", VaultTier.USER)

        val engine = ServerAuthEngine { vault }
        engine.onConnectionContext("8b8t.me", "MainUser")
        // Server wiped DB and prompts REGISTER even though User Vault already has credential
        engine.onSignal(AuthSignal.PromptRegister(true, "register", false, AuthPlugin.OPENLOGIN_NLOGIN))

        val (cmd, early) = engine.prepareSubmission(
            mode = "auto",
            allowAutoRegister = true,
            isMcpCaller = true,
            includeUserVault = true,
            includeMcpVault = true,
        )
        assertNull(early)
        assertEquals(AuthActionKind.REGISTER, cmd!!.action)
        assertEquals("SuperSecretPw99", cmd.password)

        val waiter = engine.attachWaiter()
        engine.onServerReconfigTransfer()
        val report = waiter.getCompleted()
        assertEquals("AUTHENTICATED", report.status)
        assertEquals(AuthSource.USER_VAULT, report.credentialSource)
        // Secret must never appear anywhere in the serialized report map
        assertFalse(report.toMap().toString().contains("SuperSecretPw99"))
    }

    @Test
    fun `pre-auth Velocity ServerReconfigScreen without pendingAttempt does not falsely mark AUTHENTICATED`(
        @TempDir dir: Path,
    ) {
        val vault = ServerAuthVault(dir, pbkdf2Iterations = fastIterations)
        val engine = ServerAuthEngine { vault }
        engine.onConnectionContext("play.velocity.net", "LimboUser")
        assertEquals(AuthPhase.IDLE, engine.phase)

        // Proxy -> LimboAuth lobby reconfiguration before any login attempt
        assertNull(engine.onServerReconfigTransfer())
        engine.onWorldChange("play.velocity.net", "LimboUser")
        assertEquals(AuthPhase.IDLE, engine.phase)
        assertTrue(engine.isPreAuthLockExempt())

        // Subsequent LimboAuth prompt must still be detected normally
        engine.onSignal(AuthSignal.PromptLogin("login", false, null, AuthPlugin.LIMBOAUTH))
        assertEquals(AuthPhase.PROMPT_DETECTED, engine.phase)
        assertEquals(AuthPromptKind.LOGIN, engine.detectedPrompt)
    }

    @Test
    fun `rejects repeat brute-force after WRONG_PASSWORD, blocks concurrent in-flight, ignores PM slash-r, and preserves kick failure`(
        @TempDir dir: Path,
    ) {
        val vault = ServerAuthVault(dir, pbkdf2Iterations = fastIterations)
        vault.putEntry("play.guard.net", "Player1", "BadStored11", VaultTier.MCP)
        val engine = ServerAuthEngine { vault }
        engine.onConnectionContext("play.guard.net", "Player1")
        engine.onSignal(AuthSignal.PromptLogin("login", false, null, AuthPlugin.AUTHME))

        // First submission enters AWAITING_RESULT; concurrent call is rejected with IN_PROGRESS
        val (cmd1, early1) = engine.prepareSubmission("login", false, true, true, true)
        assertNotNull(cmd1)
        assertNull(early1)
        val (cmdConcurrent, earlyConcurrent) = engine.prepareSubmission("login", false, true, true, true)
        assertNull(cmdConcurrent)
        assertEquals("IN_PROGRESS", earlyConcurrent?.status)

        // Server rejects password -> subsequent submission with same rejected credential is blocked!
        engine.onSignal(AuthSignal.Failure(AuthFailureKind.WRONG_PASSWORD, "Wrong password! 2 attempts remaining", 2, AuthPlugin.AUTHME))
        val (cmdRetry, earlyRetry) = engine.prepareSubmission("login", false, true, true, true)
        assertNull(cmdRetry)
        assertEquals("FAILED", earlyRetry?.status)
        assertEquals(AuthFailureKind.WRONG_PASSWORD, earlyRetry?.failureKind)

        // Disconnect with kick reason preserves TIMEOUT_KICK diagnostic
        val discReport = engine.onDisconnect("Login timeout exceeded")
        assertEquals(AuthFailureKind.TIMEOUT_KICK, discReport?.failureKind)
        assertEquals(AuthFailureKind.TIMEOUT_KICK, engine.lastFailureKind)

        // PM reply `/r ok` while authenticated must NOT hijack vault on next Velocity transfer
        engine.onConnectionContext("play.guard.net", "Player1")
        engine.onSignal(AuthSignal.Success(AuthSuccessKind.LOGIN, "Successful login!", AuthPlugin.AUTHME))
        engine.onOutgoingCommand("r ok")
        engine.onServerReconfigTransfer()
        assertEquals("BadStored11", vault.lookup("play.guard.net", "Player1")?.entry?.password)
    }
}
