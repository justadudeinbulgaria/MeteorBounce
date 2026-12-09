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

import org.mozilla.javascript.Callable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import org.slf4j.LoggerFactory
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

internal data class RegisteredScriptCommand(
    val name: String,
    val description: String,
    val callback: Callable,
)

/**
 * Owns the Rhino scope, registered [ScriptClientModule]s, and script commands for a single file on disk.
 */
@Suppress("TooManyFunctions")
internal class ScriptInstance(
    val name: String,
    val fileName: String,
    val path: Path,
    private val sandbox: ScriptSandbox,
    private val host: ScriptHost,
) {
    private val stateLock = Any()
    private val modules = CopyOnWriteArrayList<ScriptClientModule>()
    private val commands = LinkedHashMap<String, RegisteredScriptCommand>()

    @Volatile
    var state: ScriptState = if (isDisabledFileName(fileName)) ScriptState.DISABLED else ScriptState.LOADED
        private set

    @Volatile
    var error: String? = null
        private set

    @Volatile
    var lastLoadedAtMs: Long = 0L
        private set

    @Volatile
    var contentSha256: String = ""
        private set

    @Volatile
    var isInitializing: Boolean = false
        private set

    @Volatile
    private var scope: ScriptableObject? = null

    fun moduleCount(): Int = modules.size

    fun <T> withExecutionLock(block: () -> T): T = synchronized(stateLock) { block() }

    fun load() {
        synchronized(stateLock) {
            if (isDisabledFileName(fileName)) {
                contentSha256 = ""
                state = ScriptState.DISABLED
                error = null
                lastLoadedAtMs = System.currentTimeMillis()
                return
            }

            val sourceBytes = try {
                Files.readAllBytes(path)
            } catch (ex: Exception) {
                contentSha256 = ""
                state = ScriptState.ERROR
                error = "Failed to read script file: ${ex.message ?: ex.javaClass.simpleName}"
                lastLoadedAtMs = System.currentTimeMillis()
                logger.warn("[Script:{}] Failed to read {}", name, fileName, ex)
                return
            }
            contentSha256 = sha256Hex(sourceBytes)
            val source = String(sourceBytes, StandardCharsets.UTF_8)

            try {
                isInitializing = true
                val evaluatedScope = try {
                    sandbox.evaluateScript(sourceName = fileName, source = source) { cx, scriptScope ->
                        val bridge = ScriptApiBridge(this, sandbox, host, scriptScope)
                        val jsScript = cx.wrapFactory.wrap(cx, scriptScope, bridge.scriptFacade, null)
                        val jsClient = cx.wrapFactory.wrap(cx, scriptScope, bridge.clientFacade, null)
                        ScriptableObject.putProperty(scriptScope, "script", jsScript)
                        ScriptableObject.putProperty(scriptScope, "client", jsClient)
                    }
                } finally {
                    isInitializing = false
                }
                scope = evaluatedScope
                state = ScriptState.LOADED
                error = null
                lastLoadedAtMs = System.currentTimeMillis()
                if (modules.isNotEmpty()) {
                    host.onModulesChanged()
                }
            } catch (t: Throwable) {
                if (ScriptSandbox.isFatalJvmError(t)) throw t
                unloadResources()
                state = ScriptState.ERROR
                error = ScriptSandbox.formatError(t)
                lastLoadedAtMs = System.currentTimeMillis()
                logger.warn("[Script:{}] Failed to load {}: {}", name, fileName, error)
            }
        }
    }

    fun registerModule(module: ScriptClientModule) {
        check(modules.size < ScriptApiBridge.MAX_MODULES_PER_SCRIPT) {
            "Script '$name' exceeded maximum of ${ScriptApiBridge.MAX_MODULES_PER_SCRIPT} modules"
        }
        host.registerModule(module)
        modules.add(module)
    }

    fun registerCommand(command: RegisteredScriptCommand) {
        val key = command.name.trim().lowercase(Locale.ROOT)
        synchronized(stateLock) {
            if (key !in commands && commands.size >= ScriptApiBridge.MAX_COMMANDS_PER_SCRIPT) {
                throw IllegalStateException(
                    "Script '$name' exceeded maximum of ${ScriptApiBridge.MAX_COMMANDS_PER_SCRIPT} commands",
                )
            }
            commands[key] = command
        }
    }

    fun onRuntimeCallbackFailure(moduleName: String, failure: Throwable) {
        val formatted = ScriptSandbox.formatError(failure)
        error = "Module '$moduleName': $formatted"
        state = ScriptState.ERROR
        logger.warn("[Script:{}] Runtime error in module '{}': {}", name, moduleName, formatted)
        if (failure is StackOverflowError || failure is OutOfMemoryError) {
            synchronized(stateLock) {
                unloadResources()
            }
        }
    }

    fun executeCommand(commandName: String, args: List<String>): ScriptCommandResult? {
        synchronized(stateLock) {
            val key = commandName.trim().lowercase(Locale.ROOT)
            val registered = commands[key] ?: return null
            val activeScope = scope ?: return ScriptCommandResult(
                found = true,
                success = false,
                message = "Script '$name' is not loaded",
            )
            return try {
                val result = sandbox.invokeCommandCallback(activeScope, registered.callback, args)
                val text = if (result == null || Undefined.isUndefined(result)) {
                    "Executed script command '${registered.name}'"
                } else {
                    ScriptApiBridge.stringifyJsValue(result)
                }
                ScriptCommandResult(found = true, success = true, message = text)
            } catch (t: Throwable) {
                if (ScriptSandbox.isFatalJvmError(t)) throw t
                val formatted = ScriptSandbox.formatError(t)
                error = "Command '${registered.name}': $formatted"
                state = ScriptState.ERROR
                if (t is StackOverflowError || t is OutOfMemoryError) {
                    unloadResources()
                }
                logger.warn("[Script:{}] Command '{}' failed: {}", name, registered.name, formatted)
                ScriptCommandResult(found = true, success = false, message = formatted)
            }
        }
    }

    fun listCommands(): List<Pair<String, String>> = synchronized(stateLock) {
        commands.values.map { it.name to it.description }
    }

    fun unload() = synchronized(stateLock) {
        unloadResources()
    }

    fun toInfo(): ScriptInfo {
        val cmdNames = synchronized(stateLock) { commands.values.map { it.name } }
        return ScriptInfo(
            name = name,
            fileName = fileName,
            path = path.toAbsolutePath().toString(),
            state = state,
            moduleNames = modules.map { it.name },
            commandNames = cmdNames,
            error = error,
            lastLoadedAtMs = lastLoadedAtMs,
        )
    }

    private fun unloadResources() {
        val hadModules = modules.isNotEmpty()
        for (module in modules) {
            runCatching { module.cleanupBeforeUnregister() }
            runCatching { host.unregisterModule(module) }
            runCatching { module.unregister() }
        }
        modules.clear()
        commands.clear()
        scope = null
        if (hadModules) {
            host.onModulesChanged()
        }
    }

    companion object {
        private val logger = LoggerFactory.getLogger("MeteorBounceScripts")

        fun computeFileSha256(path: Path): String? = runCatching {
            sha256Hex(Files.readAllBytes(path))
        }.getOrNull()

        internal fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val hex = StringBuilder(digest.size * 2)
            for (byte in digest) {
                val value = byte.toInt() and 0xFF
                hex.append(HEX_CHARS[value ushr 4])
                hex.append(HEX_CHARS[value and 0x0F])
            }
            return hex.toString()
        }

        private const val HEX_CHARS = "0123456789abcdef"

        fun isDisabledFileName(fileName: String): Boolean =
            fileName.lowercase(Locale.ROOT).endsWith(".js.disabled")

        fun isScriptFileName(fileName: String): Boolean {
            val lower = fileName.lowercase(Locale.ROOT)
            return lower.endsWith(".js") || lower.endsWith(".js.disabled")
        }

        fun logicalNameFor(fileName: String): String {
            val lower = fileName.lowercase(Locale.ROOT)
            return when {
                lower.endsWith(".js.disabled") -> fileName.dropLast(".js.disabled".length)
                lower.endsWith(".js") -> fileName.dropLast(".js".length)
                else -> fileName
            }
        }
    }
}
