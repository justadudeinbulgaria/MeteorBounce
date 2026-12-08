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
package net.ccbluex.liquidbounce.features.module.modules.misc

import net.ccbluex.liquidbounce.features.command.commands.module.CommandAutoAccount
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.auth.AuthActionKind
import net.ccbluex.liquidbounce.frankenstein.auth.ServerAuthController
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.utils.client.chat

/**
 * Auto account module (upgraded to the two-tier AES-256-GCM encrypted ServerAuthVault).
 *
 * Stores zero plaintext passwords in `modules.json`. Supports per-`(server, username)` multi-account
 * auto-login, opt-in auto-register, passive manual-login capture with 10-login previous-password
 * retention, MC 26.2 `DialogScreen` submission, and custom regex/command fallbacks.
 *
 * Command: [CommandAutoAccount] and `.mb auth`
 */
object ModuleAutoAccount : ClientModule(
    "AutoAccount",
    ModuleCategories.MISC,
    aliases = listOf("AutoLogin", "AutoRegister"),
) {

    internal val autoLoginSetting by boolean("AutoLogin", true)
    internal val autoRegisterSetting by boolean("AutoRegister", false)
    internal val useMcpVaultFallback by boolean("UseMcpVaultFallback", true)
    internal val captureManualLoginsSetting by boolean("CaptureManualLogins", true)
    internal val handleServerDialogsSetting by boolean("HandleServerDialogs", true)
    internal val handlePremiumPromptSetting by boolean("HandlePremiumPrompt", false)
    internal val allowDuringOpSecLock by boolean("AllowDuringOpSecLock", true)
    internal val joinSettleDelayRange by intRange("JoinSettleDelay", 20..35, 0..80, "ticks")

    internal val registerCommandSetting by text("RegisterCommand", "register")
    internal val loginCommandSetting by text("LoginCommand", "login")
    internal val customRegisterRegexSetting by regex("RegisterRegex", Regex("/register"))
    internal val customLoginRegexSetting by regex("LoginRegex", Regex("/login"))
    internal val repeatPasswordOnRegisterSetting by boolean("RepeatPasswordOnRegister", true)

    override val running: Boolean
        get() = !SelfDestruct.isDestructed &&
            enabled &&
            (allowDuringOpSecLock || !OpSecHardenedLock.isModuleBlocked(this))

    override fun onRegistration() {
        ServerAuthController.register()
    }

    override fun onEnabled() {
        ServerAuthController.register()
    }

    fun login() {
        val report = ServerAuthController.triggerHumanAction(AuthActionKind.LOGIN)
        if (report.status != "SUBMITTED") {
            chat("§e[AutoAccount] ${report.status}: ${report.serverMessage ?: ""}")
        }
    }

    fun register() {
        val report = ServerAuthController.triggerHumanAction(AuthActionKind.REGISTER)
        if (report.status != "SUBMITTED") {
            chat("§e[AutoAccount] ${report.status}: ${report.serverMessage ?: ""}")
        }
    }
}
