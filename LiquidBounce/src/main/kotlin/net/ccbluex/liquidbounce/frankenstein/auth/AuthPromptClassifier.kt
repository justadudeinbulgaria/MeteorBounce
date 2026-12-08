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

enum class AuthPlugin {
    AUTHME,
    LIMBOAUTH,
    OPENLOGIN_NLOGIN,
    LOGINSECURITY,
    UNKNOWN,
}

enum class AuthSuccessKind {
    LOGIN,
    REGISTER,
    PASSWORD_CHANGE,
}

enum class AuthFailureKind {
    WRONG_PASSWORD,
    MAX_REGISTRATIONS,
    ALREADY_REGISTERED,
    NOT_REGISTERED,
    PASSWORD_POLICY,
    PASSWORD_MISMATCH,
    REGISTRATION_DISABLED,
    CAPTCHA_REQUIRED,
    TWO_FACTOR_REQUIRED,
    RATE_LIMITED,
    TIMEOUT_KICK,
    SERVER_ERROR,
}

sealed interface AuthSignal {
    val pluginGuess: AuthPlugin

    data class PromptRegister(
        val repeatPasswordHint: Boolean?,
        val commandHint: String,
        val dialogDetected: Boolean,
        override val pluginGuess: AuthPlugin,
    ) : AuthSignal

    data class PromptLogin(
        val commandHint: String,
        val dialogDetected: Boolean,
        val attemptsRemaining: Int?,
        override val pluginGuess: AuthPlugin,
    ) : AuthSignal

    data class PromptPremiumChoice(
        val noActionLabel: String,
        override val pluginGuess: AuthPlugin,
    ) : AuthSignal

    data class Success(
        val kind: AuthSuccessKind,
        val rawMessage: String,
        override val pluginGuess: AuthPlugin,
    ) : AuthSignal

    data class Failure(
        val kind: AuthFailureKind,
        val rawMessage: String,
        val attemptsRemaining: Int?,
        override val pluginGuess: AuthPlugin,
    ) : AuthSignal
}

data class AuthClassifierConfig(
    val customRegisterRegex: Regex? = null,
    val customLoginRegex: Regex? = null,
    val defaultRepeatOnRegister: Boolean = true,
)

/**
 * Pure classifier grounded in the default English message catalogs of four distinct auth plugins:
 * AuthMeReloaded, Elytrium LimboAuth, OpeNLogin / nLogin, and LoginSecurity (plus custom regexes).
 *
 * Security invariant: strictly ignores player `CHAT_MESSAGE` lines to prevent chat-spoofing prompt
 * injection from triggering credential submission.
 */
internal object AuthPromptClassifier {

    private val FORMAT_CODE_REGEX = Regex("[§&][0-9a-fk-or]", RegexOption.IGNORE_CASE)
    private val ATTEMPTS_LEFT_REGEX = Regex(
        """(?:(?:you\s+have|have|remaining|left:?)\s+(\d+)\s+(?:attempts?|tries)|(\d+)\s+(?:attempts?|tries)\s+(?:remaining|left))""",
        RegexOption.IGNORE_CASE,
    )

    // --- Failure patterns (ordered highest priority / most specific first) ---
    private val CAPTCHA_REGEX = Regex(
        """(?:/captcha\b|enter\s+(?:the\s+)?captcha|antibot\s+protection\s+mode|verify\s+you\s+are\s+human)""",
        RegexOption.IGNORE_CASE,
    )
    private val TWO_FACTOR_REGEX = Regex(
        """(?:/2fa\b|/totp\b|two-factor\s+authentication|enter\s+your\s+2fa\s+key|wrong\s+2fa\s+key|authenticator\s+app)""",
        RegexOption.IGNORE_CASE,
    )
    private val MAX_REG_REGEX = Regex(
        """(?:exceeded\s+the\s+maximum\s+number\s+of\s+registrations|ip\s+has\s+reached\s+max\s+registered\s+accounts|max(?:imum)?\s+registrations?)""",
        RegexOption.IGNORE_CASE,
    )
    private val WRONG_PASSWORD_REGEX = Regex(
        """(?:wrong\s+password|password\s+is\s+wrong|incorrect\s+password|temporarily\s+banned\s+for\s+failing\s+to\s+log\s+in|entered\s+an\s+incorrect\s+password)""",
        RegexOption.IGNORE_CASE,
    )
    private val ALREADY_REGISTERED_REGEX = Regex(
        """(?:already\s+(?:have\s+)?registered|nickname\s+has\s+already\s+been\s+registered|this\s+nickname\s+is\s+already\s+taken)""",
        RegexOption.IGNORE_CASE,
    )
    private val NOT_REGISTERED_REGEX = Regex(
        """(?:user\s+isn'?t\s+registered|not\s+registered|not\s+yet\s+been\s+registered)""",
        RegexOption.IGNORE_CASE,
    )
    private val PASSWORD_MISMATCH_REGEX = Regex(
        """(?:passwords?\s+didn'?t\s+match|passwords?\s+differ|passwords?\s+are\s+not\s+the\s+same|usage:\s*/(?:register|reg)\s+<)""",
        RegexOption.IGNORE_CASE,
    )
    private val PASSWORD_POLICY_REGEX = Regex(
        """(?:password\s+is\s+too\s+(?:short|long|small|large)|too\s+(?:short|long)\s+password|password\s+entered\s+is\s+too\s+(?:small|large)|chosen\s+password\s+isn'?t\s+safe|password\s+is\s+unsafe|contains\s+illegal\s+characters|can'?t\s+use\s+your\s+name\s+as\s+password|password\s+length)""",
        RegexOption.IGNORE_CASE,
    )
    private val REG_DISABLED_REGEX = Regex(
        """(?:in-game\s+registration\s+is\s+disabled|registrations?\s+are\s+currently\s+disabled|only\s+registered\s+users\s+can\s+join)""",
        RegexOption.IGNORE_CASE,
    )
    private val RATE_LIMITED_REGEX = Regex(
        """(?:please\s+wait\s+before\s+next\s+usage|used\s+a\s+command\s+too\s+fast)""",
        RegexOption.IGNORE_CASE,
    )
    private val TIMEOUT_KICK_REGEX = Regex(
        """(?:login\s+timeout\s+exceeded|authorization\s+time\s+is\s+up|took\s+too\s+long\s+to\s+(?:login|register)|(?:login|register|auth(?:entication)?|verification)\s+time\s*out)""",
        RegexOption.IGNORE_CASE,
    )
    private val SERVER_ERROR_REGEX = Regex(
        """(?:\[sql\s+fail\]|database\s+error\s+has\s+occurred|internal\s+error\s+has\s+occurred|unexpected\s+error\s+occurred)""",
        RegexOption.IGNORE_CASE,
    )

    // --- Success patterns ---
    private val SUCCESS_PASSWORD_CHANGE_REGEX = Regex(
        """(?:password\s+(?:changed\s+successfully|has\s+been\s+successfully\s+changed)|successfully\s+changed\s+password)""",
        RegexOption.IGNORE_CASE,
    )
    private val SUCCESS_REGISTER_REGEX = Regex(
        """(?:successfully\s+registered|have\s+successfully\s+registered)""",
        RegexOption.IGNORE_CASE,
    )
    private val SUCCESS_LOGIN_REGEX = Regex(
        """(?:successful\s+login|successfully\s+logged(?:\s+in)?|have\s+successfully\s+logged|logged-in\s+due\s+to\s+session|already\s+logged\s+in|you'?re\s+already\s+logged\s+in|logged\s+in\s+automatically|logged\s+in\s+as\s+(?:premium|bedrock))""",
        RegexOption.IGNORE_CASE,
    )

    // --- Prompt patterns ---
    private val PREMIUM_PROMPT_REGEX = Regex(
        """are\s+you\s+using\s+a\s+premium\s+account""",
        RegexOption.IGNORE_CASE,
    )
    private val REGISTER_PROMPT_REGEX = Regex(
        """/(register|reg)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val LOGIN_PROMPT_REGEX = Regex(
        """/(login)\b|(?:log\s*in|login|password|authenticate|sign\s+in)[^/\n]{0,40}/(log|l)\b|/(log|l)\s+<[^>]*pass""",
        RegexOption.IGNORE_CASE,
    )
    private val TWO_ARG_REGISTER_HINT = Regex(
        """/(?:register|reg)\s+<[^>]+>\s+<[^>]+>|confirm\s*password|repeat\s*password""",
        RegexOption.IGNORE_CASE,
    )
    private val ONE_ARG_REGISTER_HINT = Regex(
        """/(?:register|reg)\s+<[^>]+>(?!\s+<)""",
        RegexOption.IGNORE_CASE,
    )

    fun stripFormatting(raw: String): String =
        FORMAT_CODE_REGEX.replace(raw, "").trim()

    fun guessPlugin(cleanText: String): AuthPlugin {
        val low = cleanText.lowercase(Locale.ENGLISH)
        return when {
            "limboauth" in low || "authorization time is up" in low || "passwords differ" in low ->
                AuthPlugin.LIMBOAUTH
            "nlogin" in low || "openlogin" in low || "are you using a premium account" in low ||
                "passwords are not the same" in low || "sql fail" in low ->
                AuthPlugin.OPENLOGIN_NLOGIN
            "loginsecurity" in low || "login failed:" in low ->
                AuthPlugin.LOGINSECURITY
            "authme" in low || "confirmpassword" in low || "successful login!" in low ||
                "passwords didn't match" in low || "exceeded the maximum number of registrations" in low ->
                AuthPlugin.AUTHME
            else -> AuthPlugin.UNKNOWN
        }
    }

    fun classifyMessage(
        rawText: String,
        isPlayerChat: Boolean,
        config: AuthClassifierConfig = AuthClassifierConfig(),
    ): AuthSignal? {
        if (isPlayerChat) return null
        val clean = stripFormatting(rawText)
        if (clean.isEmpty()) return null

        val plugin = guessPlugin(clean)
        val attempts = extractAttemptsRemaining(clean)

        classifyFailure(clean, plugin, attempts)?.let { return it }
        classifySuccess(clean, plugin)?.let { return it }
        return classifyPrompt(clean, plugin, attempts, config)
    }

    fun classifyDialog(title: String, widgetLabels: List<String>, editBoxCount: Int): AuthSignal? {
        val cleanTitle = stripFormatting(title).lowercase(Locale.ENGLISH)
        val allLabels = widgetLabels.joinToString(" ") { stripFormatting(it).lowercase(Locale.ENGLISH) }
        return when {
            "two-factor" in cleanTitle || "2fa" in cleanTitle || "2fa code" in allLabels ->
                AuthSignal.Failure(
                    kind = AuthFailureKind.TWO_FACTOR_REQUIRED,
                    rawMessage = "Dialog: ${stripFormatting(title)}",
                    attemptsRemaining = null,
                    pluginGuess = AuthPlugin.AUTHME,
                )
            "captcha" in cleanTitle || "captcha" in allLabels ->
                AuthSignal.Failure(
                    kind = AuthFailureKind.CAPTCHA_REQUIRED,
                    rawMessage = "Dialog: ${stripFormatting(title)}",
                    attemptsRemaining = null,
                    pluginGuess = AuthPlugin.UNKNOWN,
                )
            cleanTitle.contains("register") && editBoxCount >= 1 ->
                AuthSignal.PromptRegister(
                    repeatPasswordHint = editBoxCount >= 2 || "confirm" in allLabels,
                    commandHint = "register",
                    dialogDetected = true,
                    pluginGuess = AuthPlugin.AUTHME,
                )
            cleanTitle.contains("login") && editBoxCount >= 1 ->
                AuthSignal.PromptLogin(
                    commandHint = "login",
                    dialogDetected = true,
                    attemptsRemaining = null,
                    pluginGuess = AuthPlugin.AUTHME,
                )
            else -> null
        }
    }

    private fun classifyFailure(clean: String, plugin: AuthPlugin, attempts: Int?): AuthSignal.Failure? {
        val kind = when {
            CAPTCHA_REGEX.containsMatchIn(clean) -> AuthFailureKind.CAPTCHA_REQUIRED
            TWO_FACTOR_REGEX.containsMatchIn(clean) -> AuthFailureKind.TWO_FACTOR_REQUIRED
            MAX_REG_REGEX.containsMatchIn(clean) -> AuthFailureKind.MAX_REGISTRATIONS
            WRONG_PASSWORD_REGEX.containsMatchIn(clean) -> AuthFailureKind.WRONG_PASSWORD
            ALREADY_REGISTERED_REGEX.containsMatchIn(clean) -> AuthFailureKind.ALREADY_REGISTERED
            NOT_REGISTERED_REGEX.containsMatchIn(clean) -> AuthFailureKind.NOT_REGISTERED
            PASSWORD_MISMATCH_REGEX.containsMatchIn(clean) -> AuthFailureKind.PASSWORD_MISMATCH
            PASSWORD_POLICY_REGEX.containsMatchIn(clean) -> AuthFailureKind.PASSWORD_POLICY
            REG_DISABLED_REGEX.containsMatchIn(clean) -> AuthFailureKind.REGISTRATION_DISABLED
            RATE_LIMITED_REGEX.containsMatchIn(clean) -> AuthFailureKind.RATE_LIMITED
            TIMEOUT_KICK_REGEX.containsMatchIn(clean) -> AuthFailureKind.TIMEOUT_KICK
            SERVER_ERROR_REGEX.containsMatchIn(clean) -> AuthFailureKind.SERVER_ERROR
            else -> null
        } ?: return null
        return AuthSignal.Failure(
            kind = kind,
            rawMessage = clean,
            attemptsRemaining = attempts,
            pluginGuess = plugin,
        )
    }

    private fun classifySuccess(clean: String, plugin: AuthPlugin): AuthSignal.Success? {
        val kind = when {
            SUCCESS_PASSWORD_CHANGE_REGEX.containsMatchIn(clean) -> AuthSuccessKind.PASSWORD_CHANGE
            SUCCESS_REGISTER_REGEX.containsMatchIn(clean) -> AuthSuccessKind.REGISTER
            SUCCESS_LOGIN_REGEX.containsMatchIn(clean) -> AuthSuccessKind.LOGIN
            else -> null
        } ?: return null
        return AuthSignal.Success(kind = kind, rawMessage = clean, pluginGuess = plugin)
    }

    private fun classifyPrompt(
        clean: String,
        plugin: AuthPlugin,
        attempts: Int?,
        config: AuthClassifierConfig,
    ): AuthSignal? {
        if (PREMIUM_PROMPT_REGEX.containsMatchIn(clean)) {
            return AuthSignal.PromptPremiumChoice(noActionLabel = "No", pluginGuess = AuthPlugin.OPENLOGIN_NLOGIN)
        }
        val regMatch = REGISTER_PROMPT_REGEX.find(clean)
        if (regMatch != null || config.customRegisterRegex?.containsMatchIn(clean) == true) {
            val repeatHint = when {
                TWO_ARG_REGISTER_HINT.containsMatchIn(clean) -> true
                ONE_ARG_REGISTER_HINT.containsMatchIn(clean) -> false
                else -> config.defaultRepeatOnRegister
            }
            val cmdHint = regMatch?.groupValues?.getOrNull(1)?.lowercase(Locale.ENGLISH) ?: "register"
            return AuthSignal.PromptRegister(
                repeatPasswordHint = repeatHint,
                commandHint = cmdHint,
                dialogDetected = false,
                pluginGuess = plugin,
            )
        }
        val loginMatch = LOGIN_PROMPT_REGEX.find(clean)
        if (loginMatch != null || config.customLoginRegex?.containsMatchIn(clean) == true) {
            val rawHint = loginMatch?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }
            val cmdHint = rawHint?.lowercase(Locale.ENGLISH) ?: "login"
            return AuthSignal.PromptLogin(
                commandHint = cmdHint,
                dialogDetected = false,
                attemptsRemaining = attempts,
                pluginGuess = plugin,
            )
        }
        return null
    }

    private fun extractAttemptsRemaining(clean: String): Int? {
        val m = ATTEMPTS_LEFT_REGEX.find(clean) ?: return null
        val digits = m.groupValues[1].ifEmpty { m.groupValues[2] }
        return digits.toIntOrNull()
    }
}
