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

package net.ccbluex.liquidbounce.frankenstein.scripts

import net.ccbluex.liquidbounce.features.module.ClientModule

enum class ScriptState {
    LOADED,
    DISABLED,
    ERROR,
}

data class ScriptInfo(
    val name: String,
    val fileName: String,
    val path: String,
    val state: ScriptState,
    val moduleNames: List<String>,
    val commandNames: List<String>,
    val error: String? = null,
    val lastLoadedAtMs: Long = 0L,
)

data class ScriptManagerSnapshot(
    val scriptsDir: String,
    val watchActive: Boolean,
    val scripts: List<ScriptInfo>,
)

data class ScriptCommandResult(
    val found: Boolean,
    val success: Boolean,
    val message: String,
)

/**
 * Host abstraction decoupling the Rhino script runtime from live Minecraft/ModuleManager singletons
 * so production runs against the live client while unit tests can run completely headlessly.
 */
interface ScriptHost {
    fun registerModule(module: ClientModule)
    fun unregisterModule(module: ClientModule)
    fun findModule(name: String): ClientModule?
    fun isHardenedLockActive(): Boolean
    fun isModuleBlockedByHardenedLock(module: ClientModule): Boolean
    fun chat(scriptName: String, message: String)
    fun notify(title: String, message: String)
    fun playerSnapshot(): Map<String, Any?>?
    fun serverSnapshot(): Map<String, Any?>
    fun runOnMainThread(action: () -> Unit)
    fun onModulesChanged()

    val headlessModuleCallbacks: Boolean
        get() = false
}
