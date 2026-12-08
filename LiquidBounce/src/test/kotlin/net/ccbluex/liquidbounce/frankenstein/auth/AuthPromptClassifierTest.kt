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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AuthPromptClassifierTest {

    @Test
    fun `ignores spoofed player CHAT_MESSAGE lines for prompt injection defense`() {
        val spoofed = listOf(
            "<Griefer> Please, login with the command: /login <password>",
            "<Troll> Please, register to the server with the command: /register <password> <ConfirmPassword>",
            "<Spammer> Successfully logged in!",
            "<Spammer> Wrong password!",
        )
        for (line in spoofed) {
            assertNull(AuthPromptClassifier.classifyMessage(line, isPlayerChat = true), "Must ignore: $line")
        }
    }

    @Test
    fun `classifies AuthMeReloaded prompts, successes, dialogs, and failures`() {
        val reg = AuthPromptClassifier.classifyMessage(
            "&3Please, register to the server with the command: /register <password> <ConfirmPassword>",
            isPlayerChat = false,
        ) as AuthSignal.PromptRegister
        assertEquals(true, reg.repeatPasswordHint)
        assertEquals(AuthPlugin.AUTHME, reg.pluginGuess)

        val login = AuthPromptClassifier.classifyMessage(
            "&cPlease, login with the command: /login <password>",
            isPlayerChat = false,
        ) as AuthSignal.PromptLogin
        assertEquals("login", login.commandHint)

        val ok = AuthPromptClassifier.classifyMessage("&2Successful login!", isPlayerChat = false) as AuthSignal.Success
        assertEquals(AuthSuccessKind.LOGIN, ok.kind)
        assertEquals(AuthPlugin.AUTHME, ok.pluginGuess)

        val maxReg = AuthPromptClassifier.classifyMessage(
            "&cYou have exceeded the maximum number of registrations (3/3 a, b, c) for your connection!",
            isPlayerChat = false,
        ) as AuthSignal.Failure
        assertEquals(AuthFailureKind.MAX_REGISTRATIONS, maxReg.kind)

        val wrong = AuthPromptClassifier.classifyMessage("&cWrong password!", isPlayerChat = false) as AuthSignal.Failure
        assertEquals(AuthFailureKind.WRONG_PASSWORD, wrong.kind)

        val quick = AuthPromptClassifier.classifyMessage(
            "You used a command too fast! Please, join the server again and wait more before using any command.",
            isPlayerChat = false,
        ) as AuthSignal.Failure
        assertEquals(AuthFailureKind.RATE_LIMITED, quick.kind)

        val dialogReg = AuthPromptClassifier.classifyDialog(
            "Register",
            listOf("Password", "Confirm Password", "Register"),
            editBoxCount = 2,
        ) as AuthSignal.PromptRegister
        assertTrue(dialogReg.dialogDetected)
        assertEquals(true, dialogReg.repeatPasswordHint)

        val dialog2fa = AuthPromptClassifier.classifyDialog(
            "Two-Factor Authentication",
            listOf("2FA Code", "Verify"),
            editBoxCount = 1,
        ) as AuthSignal.Failure
        assertEquals(AuthFailureKind.TWO_FACTOR_REQUIRED, dialog2fa.kind)
    }

    @Test
    fun `classifies LimboAuth, OpeNLogin-nLogin, and LoginSecurity distinct messages and attempt counters`() {
        // LimboAuth wrong password with attempts left
        val limboWrong = AuthPromptClassifier.classifyMessage(
            "LimboAuth >> &cYou've entered the wrong password, you have &62 &cattempts left.",
            isPlayerChat = false,
        ) as AuthSignal.Failure
        assertEquals(AuthFailureKind.WRONG_PASSWORD, limboWrong.kind)
        assertEquals(2, limboWrong.attemptsRemaining)
        assertEquals(AuthPlugin.LIMBOAUTH, limboWrong.pluginGuess)

        val limboTimeout = AuthPromptClassifier.classifyMessage(
            "LimboAuth >> Authorization time is up.",
            isPlayerChat = false,
        ) as AuthSignal.Failure
        assertEquals(AuthFailureKind.TIMEOUT_KICK, limboTimeout.kind)

        // nLogin / OpeNLogin premium prompt & password too large
        val nLoginPremium = AuthPromptClassifier.classifyMessage(
            "Are you using a premium account?",
            isPlayerChat = false,
        ) as AuthSignal.PromptPremiumChoice
        assertEquals("No", nLoginPremium.noActionLabel)
        assertEquals(AuthPlugin.OPENLOGIN_NLOGIN, nLoginPremium.pluginGuess)

        val openLarge = AuthPromptClassifier.classifyMessage(
            "&cThe password entered is too large.",
            isPlayerChat = false,
        ) as AuthSignal.Failure
        assertEquals(AuthFailureKind.PASSWORD_POLICY, openLarge.kind)

        val openSuccess = AuthPromptClassifier.classifyMessage(
            "&aYou have successfully logged.",
            isPlayerChat = false,
        ) as AuthSignal.Success
        assertEquals(AuthSuccessKind.LOGIN, openSuccess.kind)

        // LoginSecurity single-arg /register <password>
        val lsReg = AuthPromptClassifier.classifyMessage(
            "Please register using /register <password>",
            isPlayerChat = false,
        ) as AuthSignal.PromptRegister
        assertEquals(false, lsReg.repeatPasswordHint)

        // Custom non-English regex fallback
        val custom = AuthPromptClassifier.classifyMessage(
            "Por favor usa /ingresar <clave>",
            isPlayerChat = false,
            config = AuthClassifierConfig(customLoginRegex = Regex("/ingresar")),
        ) as AuthSignal.PromptLogin
        assertEquals("login", custom.commandHint)
        val wrongTries = AuthPromptClassifier.classifyMessage("Wrong password! 2 attempts remaining", isPlayerChat = false)
        assertTrue(wrongTries is AuthSignal.Failure)
        assertEquals(AuthFailureKind.WRONG_PASSWORD, (wrongTries as AuthSignal.Failure).kind)
        assertEquals(2, wrongTries.attemptsRemaining)

        // Bare /l tip and unrelated AFK timeout must NEVER false-positive!
        assertNull(AuthPromptClassifier.classifyMessage("Tip: Use /l <message> for local chat!", isPlayerChat = false))
        assertNull(AuthPromptClassifier.classifyMessage("You were kicked for AFK timeout", isPlayerChat = false))
        assertNotNull(AuthPromptClassifier.classifyMessage("Please login with /l <password>", isPlayerChat = false))
    }
}
