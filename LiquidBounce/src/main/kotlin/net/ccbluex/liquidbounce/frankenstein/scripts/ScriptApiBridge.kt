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
import org.mozilla.javascript.Callable
import org.mozilla.javascript.Context
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined
import org.slf4j.LoggerFactory
import java.util.Locale

/**
 * Explicit allowlisted facade objects exposed to Rhino scripts as `script`, `client`, and
 * module handles returned by `script.registerModule(...)`.
 */
class ScriptApiBridge internal constructor(
    private val owner: ScriptInstance,
    private val sandbox: ScriptSandbox,
    private val host: ScriptHost,
    private val scope: ScriptableObject,
) {
    val scriptFacade: ScriptFacade = ScriptFacade(owner, sandbox, host, scope)
    val clientFacade: ClientFacade = ClientFacade(owner.name, host)

    class ScriptFacade internal constructor(
        private val owner: ScriptInstance,
        private val sandbox: ScriptSandbox,
        private val host: ScriptHost,
        private val scope: ScriptableObject,
    ) {
        fun registerModule(spec: Any?): ModuleHandle {
            check(owner.isInitializing) {
                "script.registerModule can only be called during initial script load"
            }
            check(owner.moduleCount() < MAX_MODULES_PER_SCRIPT) {
                "Script '${owner.name}' exceeded maximum of $MAX_MODULES_PER_SCRIPT modules"
            }
            val specObj = spec as? Scriptable
                ?: throw IllegalArgumentException("script.registerModule expects a specification object")
            val moduleName = readRequiredString(specObj, "name", "script.registerModule")
            val categoryName = readOptionalString(specObj, "category")
            val description = readOptionalString(specObj, "description").orEmpty()
            val module = ScriptClientModule(
                scriptName = owner.name,
                moduleName = moduleName,
                category = ScriptClientModule.resolveCategory(categoryName),
                moduleDescription = description,
                onCallbackFailure = { failure -> owner.onRuntimeCallbackFailure(moduleName, failure) },
                host = host,
                runInSharedBudget = { action ->
                    owner.withExecutionLock {
                        sandbox.withSandboxedContext { action() }
                    }
                },
            )
            try {
                val rawSettings = readRawProperty(specObj, "settings")
                if (rawSettings is Scriptable) {
                    populateModuleSettings(module, rawSettings)
                }
                owner.registerModule(module)
            } catch (t: Throwable) {
                runCatching { module.cleanupBeforeUnregister() }
                runCatching { module.unregister() }
                throw t
            }
            return ModuleHandle(module, sandbox, host, scope)
        }

        fun registerCommand(spec: Any?) {
            check(owner.isInitializing) {
                "script.registerCommand can only be called during initial script load"
            }
            val specObj = spec as? Scriptable
                ?: throw IllegalArgumentException("script.registerCommand expects a specification object")
            val commandName = readRequiredString(specObj, "name", "script.registerCommand")
            val description = readOptionalString(specObj, "description").orEmpty()
            val execRaw = readRawProperty(specObj, "exec")
            val execFn = execRaw as? Callable
                ?: throw IllegalArgumentException("script.registerCommand '$commandName' requires an exec function")
            owner.registerCommand(
                RegisteredScriptCommand(
                    name = commandName,
                    description = description,
                    callback = execFn,
                ),
            )
        }
    }

    class ModuleHandle internal constructor(
        private val module: ScriptClientModule,
        private val sandbox: ScriptSandbox,
        private val host: ScriptHost,
        private val scope: ScriptableObject,
    ) {
        fun on(eventName: String, callback: Any?): ModuleHandle {
            check(!module.isUnregistered) {
                "Cannot register hook '$eventName' on unloaded module '${module.name}'"
            }
            val fn = callback as? Callable
                ?: throw IllegalArgumentException("mod.on('$eventName', fn) requires a callable function")
            module.registerHook(eventName) {
                sandbox.invokeCallback(scope, fn, emptyArray())
            }
            return this
        }

        fun get(key: String): Any? = module.getSetting(key)

        fun set(key: String, value: Any?) {
            module.setSetting(key, value)
        }

        fun isEnabled(): Boolean = module.enabled

        fun setEnabled(enabled: Boolean): Boolean {
            if (enabled && (host.isHardenedLockActive() || host.isModuleBlockedByHardenedLock(module))) {
                scriptLogger.warn(
                    "[Script:{}] Blocked setEnabled(true) on '{}' while OpSecHardenedLock is active",
                    module.scriptName,
                    module.name,
                )
                return false
            }
            module.enabled = enabled
            return module.enabled
        }

        fun getName(): String = module.name
    }

    class ClientFacade internal constructor(
        private val scriptName: String,
        private val host: ScriptHost,
    ) {
        fun log(message: Any?) {
            scriptLogger.info("[Script:{}] {}", scriptName, stringifyJsValue(message))
        }

        fun chat(message: Any?) {
            host.chat(scriptName, stringifyJsValue(message))
        }

        fun notify(title: Any?, message: Any?) {
            host.notify(stringifyJsValue(title), stringifyJsValue(message))
        }

        fun isModuleEnabled(name: String): Boolean =
            host.findModule(name)?.enabled == true

        fun setModuleEnabled(name: String, enabled: Boolean): Boolean {
            val module = resolveMutableModule(name, enabled) ?: return false
            module.enabled = enabled
            return true
        }

        private fun resolveMutableModule(name: String, enabled: Boolean): ClientModule? {
            var blockedReason: String? = when {
                isProtectedSecurityModule(name) -> "protected security module"
                host.isHardenedLockActive() -> "OpSecHardenedLock is active"
                else -> null
            }
            val module = if (blockedReason == null) host.findModule(name) else null
            if (module != null) {
                blockedReason = when {
                    isProtectedSecurityModule(module.name) -> "protected security module"
                    enabled && host.isModuleBlockedByHardenedLock(module) -> "OpSecHardenedLock"
                    else -> null
                }
            }
            if (blockedReason != null) {
                scriptLogger.warn(
                    "[Script:{}] Blocked client.setModuleEnabled('{}', {}) ({})",
                    scriptName,
                    module?.name ?: name,
                    enabled,
                    blockedReason,
                )
                return null
            }
            return module
        }

        fun player(): Map<String, Any?>? = host.playerSnapshot()

        fun server(): Map<String, Any?> = host.serverSnapshot()
    }

    @Suppress("TooManyFunctions")
    companion object {
        const val MAX_CHOICES = 256
        const val MAX_SETTINGS_PER_MODULE = 64
        const val MAX_MODULES_PER_SCRIPT = 16
        const val MAX_COMMANDS_PER_SCRIPT = 16
        const val MAX_HOOKS_PER_EVENT = 8

        private val scriptLogger = LoggerFactory.getLogger("MeteorBounceScripts")
        private const val DEFAULT_INT_BOUND = 1000
        private const val DEFAULT_FLOAT_BOUND = 1000f
        private val RESERVED_SETTING_NAMES = setOf("enabled", "bind", "hidden")
        private val PROTECTED_SECURITY_MODULES = setOf("opsec", "security", "antiexploit")

        internal fun isProtectedSecurityModule(rawName: String): Boolean =
            normalizeModuleName(rawName) in PROTECTED_SECURITY_MODULES

        private fun normalizeModuleName(rawName: String): String {
            val stripped = rawName.trim().lowercase(Locale.ROOT)
                .removeSuffix(" - meteor")
                .removeSuffix(" - wurst")
                .trim()
            return buildString(stripped.length) {
                for (ch in stripped) {
                    if (ch.isLetterOrDigit()) {
                        append(ch)
                    }
                }
            }
        }

        internal fun stringifyJsValue(value: Any?): String = when {
            value == null -> "null"
            Undefined.isUndefined(value) -> "undefined"
            value is Double -> formatJsDouble(value)
            else -> value.toString()
        }

        private fun formatJsDouble(value: Double): String {
            if (value.isFinite() && value % 1.0 == 0.0 && value >= Long.MIN_VALUE && value <= Long.MAX_VALUE) {
                return value.toLong().toString()
            }
            return value.toString()
        }

        @Suppress("ThrowsCount")
        private fun populateModuleSettings(module: ScriptClientModule, settingsObj: Scriptable) {
            val rawIds = settingsObj.ids
            if (rawIds.size > MAX_SETTINGS_PER_MODULE) {
                throw IllegalArgumentException(
                    "Module '${module.name}' exceeded maximum of $MAX_SETTINGS_PER_MODULE settings",
                )
            }
            val seenLower = HashSet<String>(rawIds.size)
            for (rawId in rawIds) {
                val settingName = rawId?.toString()?.trim() ?: continue
                if (settingName.isEmpty()) continue
                val lower = settingName.lowercase(Locale.ROOT)
                if (lower in RESERVED_SETTING_NAMES) {
                    throw IllegalArgumentException(
                        "Setting name '$settingName' on module '${module.name}' is reserved by ClientModule",
                    )
                }
                if (!seenLower.add(lower)) {
                    throw IllegalArgumentException(
                        "Duplicate setting name '$settingName' on module '${module.name}'",
                    )
                }
                val defObj = ScriptableObject.getProperty(settingsObj, settingName) as? Scriptable
                    ?: throw IllegalArgumentException(
                        "Setting '$settingName' on module '${module.name}' must be an object",
                    )
                registerSingleSetting(module, settingName, defObj)
            }
        }

        private fun registerSingleSetting(
            module: ScriptClientModule,
            settingName: String,
            defObj: Scriptable,
        ) {
            val type = readRequiredString(defObj, "type", "setting '$settingName'").lowercase(Locale.ROOT)
            val rawDefault = readRawProperty(defObj, "default")
            when (type) {
                "boolean", "bool" -> {
                    val defaultVal = rawDefault?.let(Context::toBoolean) ?: false
                    module.addBooleanSetting(settingName, defaultVal)
                }
                "int", "integer" -> {
                    val defaultVal = toIntOrDefault(rawDefault, 0)
                    val minVal = toIntOrDefault(readRawProperty(defObj, "min"), minOf(-DEFAULT_INT_BOUND, defaultVal))
                    val maxVal = toIntOrDefault(readRawProperty(defObj, "max"), maxOf(DEFAULT_INT_BOUND, defaultVal))
                    module.addIntSetting(settingName, defaultVal, minVal, maxVal)
                }
                "float", "double", "number" -> {
                    val defaultVal = toFloatOrDefault(rawDefault, 0f)
                    val minVal = toFloatOrDefault(
                        readRawProperty(defObj, "min"),
                        minOf(-DEFAULT_FLOAT_BOUND, defaultVal),
                    )
                    val maxVal = toFloatOrDefault(
                        readRawProperty(defObj, "max"),
                        maxOf(DEFAULT_FLOAT_BOUND, defaultVal),
                    )
                    module.addFloatSetting(settingName, defaultVal, minVal, maxVal)
                }
                "text", "string" -> {
                    val defaultVal = if (rawDefault == null || Undefined.isUndefined(rawDefault)) {
                        ""
                    } else {
                        stringifyJsValue(rawDefault)
                    }
                    module.addTextSetting(settingName, defaultVal)
                }
                "choice", "enum", "mode" -> {
                    val choices = readStringList(readRawProperty(defObj, "choices"))
                    val defaultVal = if (rawDefault == null || Undefined.isUndefined(rawDefault)) {
                        choices.firstOrNull().orEmpty()
                    } else {
                        stringifyJsValue(rawDefault)
                    }
                    module.addChoiceSetting(settingName, defaultVal, choices)
                }
                else -> throw IllegalArgumentException(
                    "Unsupported setting type '$type' for '$settingName'. " +
                        "Supported: boolean, int, float, text, choice",
                )
            }
        }

        private fun readRawProperty(obj: Scriptable, key: String): Any? {
            val raw = ScriptableObject.getProperty(obj, key)
            if (raw === Scriptable.NOT_FOUND || Undefined.isUndefined(raw)) return null
            return raw
        }

        private fun readOptionalString(obj: Scriptable, key: String): String? =
            readRawProperty(obj, key)?.let(::stringifyJsValue)?.trim()?.takeIf(String::isNotEmpty)

        private fun readRequiredString(obj: Scriptable, key: String, context: String): String =
            readOptionalString(obj, key)
                ?: throw IllegalArgumentException("$context requires a non-empty '$key' string")

        private fun toIntOrDefault(raw: Any?, fallback: Int): Int = when (raw) {
            null -> fallback
            is Number -> raw.toInt()
            else -> raw.toString().trim().toIntOrNull() ?: fallback
        }

        private fun toFloatOrDefault(raw: Any?, fallback: Float): Float = when (raw) {
            null -> fallback
            is Number -> raw.toFloat()
            else -> raw.toString().trim().toFloatOrNull() ?: fallback
        }

        private fun parseBoundedChoiceLength(rawLen: Any?): Int {
            if (rawLen == null) return 0
            val numeric = when (rawLen) {
                is Number -> rawLen.toDouble()
                else -> rawLen.toString().trim().toDoubleOrNull()
                    ?: throw IllegalArgumentException("Invalid choice list length '$rawLen'")
            }
            if (!numeric.isFinite() || numeric < 0.0 || numeric > MAX_CHOICES.toDouble()) {
                throw IllegalArgumentException(
                    "Choice list length ($numeric) must be between 0 and $MAX_CHOICES",
                )
            }
            return numeric.toInt()
        }

        private fun readStringList(raw: Any?): List<String> = when (raw) {
            is NativeArray -> readNativeArrayChoices(raw)
            is Collection<*> -> readCollectionChoices(raw)
            is Scriptable -> readScriptableChoices(raw)
            else -> emptyList()
        }

        private fun readNativeArrayChoices(raw: NativeArray): List<String> {
            val arrLen = raw.length
            if (arrLen < 0L || arrLen > MAX_CHOICES.toLong()) {
                throw IllegalArgumentException(
                    "Choice list length ($arrLen) exceeds maximum of $MAX_CHOICES",
                )
            }
            val indexIds = raw.indexIds
            if (indexIds.size > MAX_CHOICES) {
                throw IllegalArgumentException(
                    "Choice list entries (${indexIds.size}) exceed maximum of $MAX_CHOICES",
                )
            }
            return indexIds.mapNotNull { idx ->
                val item = raw.get(idx, raw)
                if (item === Scriptable.NOT_FOUND || item == null || Undefined.isUndefined(item)) {
                    null
                } else {
                    stringifyJsValue(item)
                }
            }
        }

        private fun readCollectionChoices(raw: Collection<*>): List<String> {
            if (raw.size > MAX_CHOICES) {
                throw IllegalArgumentException(
                    "Choice list length (${raw.size}) exceeds maximum of $MAX_CHOICES",
                )
            }
            return raw.mapNotNull { item ->
                if (item == null || Undefined.isUndefined(item)) null else stringifyJsValue(item)
            }
        }

        private fun readScriptableChoices(raw: Scriptable): List<String> {
            val len = parseBoundedChoiceLength(readRawProperty(raw, "length"))
            return (0 until len).mapNotNull { idx ->
                val item = ScriptableObject.getProperty(raw, idx)
                if (item === Scriptable.NOT_FOUND || item == null || Undefined.isUndefined(item)) {
                    null
                } else {
                    stringifyJsValue(item)
                }
            }
        }
    }
}
