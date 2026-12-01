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

import net.ccbluex.liquidbounce.features.misc.ClientProtection
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.exploitpreventer.ExpCompatibility

/**
 * Security Features
 *
 * Master switch and configuration for client-side exploit mitigations and
 * ExploitPreventer integration. Appears as its own category in the ClickGUI.
 */
object ModuleSecurity : ClientModule("Security", ModuleCategories.SECURITY_FEATURES, state = true) {

    val sanitizeChat by boolean("SanitizeChat", true)
    val rateLimitScreens by boolean("RateLimitScreens", true)
        .onChanged { enabled ->
            if (!enabled) {
                ClientProtection.resetScreenState()
            }
        }

    init {
        enabledValue.onChanged { enabled ->
            if (!enabled) {
                ClientProtection.resetScreenState()
            }
        }

        if (usesExploitPreventer()) {
            registerExploitPreventerToggles()
        }
    }

    private fun registerExploitPreventerToggles() {
        val modules = runCatching {
            ExpCompatibility.INSTANCE.modules
        }.getOrElse {
            logger.error("Failed to list ExploitPreventer modules", it)
            return
        }

        val usedNames = HashSet<String>(modules.size)

        for ((enumName, displayName) in modules) {
            val settingName = displayName.toLegalName()
            if (!usedNames.add(settingName)) {
                logger.warn(
                    "Skipping duplicate ExploitPreventer setting '{}' (enum {})",
                    settingName, enumName
                )
                continue
            }

            val default = runCatching {
                ExpCompatibility.INSTANCE.isModuleEnabled(enumName)
            }.getOrElse {
                logger.error("Failed to read ExploitPreventer module state for {}", enumName, it)
                false
            }

            boolean(settingName, default)
                .onChanged { state ->
                    runCatching {
                        ExpCompatibility.INSTANCE.setModuleEnabled(enumName, state)
                    }.onFailure {
                        logger.error("Failed to set ExploitPreventer module state for {}", enumName, it)
                    }
                }
        }
    }

    /**
     * LiquidBounce value names are written together (e.g. "ChatComponent").
     * ExploitPreventer uses spaced names (e.g. "Chat Component").
     */
    private fun String.toLegalName() = split(" ")
        .joinToString("") { it.replaceFirstChar { c -> c.uppercaseChar() } }

    private fun usesExploitPreventer(): Boolean = runCatching {
        Class.forName("com.nikoverflow.exploitpreventer.ExploitPreventerMod")
        true
    }.getOrDefault(false)

}
