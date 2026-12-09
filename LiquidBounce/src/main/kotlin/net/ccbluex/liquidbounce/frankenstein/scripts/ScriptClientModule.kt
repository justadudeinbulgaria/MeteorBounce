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

import net.ccbluex.liquidbounce.config.types.RangedValue
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.ValueType
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.config.types.list.Tagged.Companion.asTagged
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleCategory
import org.mozilla.javascript.Undefined
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Runtime [ClientModule] backed by a hot-reloadable Rhino JavaScript script.
 *
 * Declared `internal` so dynamic script wrappers stay outside the `@AddonApi` binary surface
 * while still registering cleanly in [net.ccbluex.liquidbounce.features.module.ModuleManager].
 */
@Suppress("TooManyFunctions")
internal class ScriptClientModule(
    val scriptName: String,
    moduleName: String,
    category: ModuleCategory,
    private val moduleDescription: String,
    private val onCallbackFailure: (Throwable) -> Unit,
    private val host: ScriptHost,
    private val runInSharedBudget: (() -> Unit) -> Unit = { it() },
) : ClientModule(
    name = moduleName,
    category = category,
) {
    private val enableCallbacks = CopyOnWriteArrayList<() -> Unit>()
    private val disableCallbacks = CopyOnWriteArrayList<() -> Unit>()
    private val tickCallbacks = CopyOnWriteArrayList<() -> Unit>()
    private val scriptSettings = LinkedHashMap<String, Value<*>>()

    @Volatile
    private var unregistered = false

    val isUnregistered: Boolean
        get() = unregistered

    @Volatile
    private var pendingDisableAfterEnableFailure = false

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        runCallbacks(tickCallbacks, disableOnFailure = true)
    }

    init {
        notPersistent()
        doNotIncludeAlways()
        literalDescription {
            moduleDescription.ifBlank { "Script module from $scriptName" }
        }
        enabledValue.onChanged { newState ->
            if (newState && pendingDisableAfterEnableFailure) {
                pendingDisableAfterEnableFailure = false
                runCatching { enabled = false }
                return@onChanged
            }
            if (host.headlessModuleCallbacks && !inGame && !unregistered) {
                handleHeadlessStateChange(newState)
            }
        }
    }

    override val running: Boolean
        get() = when {
            unregistered -> false
            host.headlessModuleCallbacks -> enabled && !host.isModuleBlockedByHardenedLock(this)
            else -> super.running && !host.isModuleBlockedByHardenedLock(this)
        }

    override fun onEnabled() {
        runCallbacks(enableCallbacks, disableOnFailure = true)
    }

    override fun onDisabled() {
        runCallbacks(disableCallbacks, disableOnFailure = false)
    }

    fun registerHook(eventName: String, callback: () -> Unit) {
        check(!unregistered) { "Cannot register hook '$eventName' on unloaded module '$name'" }
        when (eventName.trim().lowercase(Locale.ROOT)) {
            "enable", "onenable" -> addHookWithCap(enableCallbacks, "enable", callback)
            "disable", "ondisable" -> addHookWithCap(disableCallbacks, "disable", callback)
            "tick", "ontick" -> addHookWithCap(tickCallbacks, "tick", callback)
            else -> throw IllegalArgumentException(
                "Unknown module hook '$eventName'. Supported hooks: enable, disable, tick",
            )
        }
    }

    private fun addHookWithCap(
        list: CopyOnWriteArrayList<() -> Unit>,
        canonicalEvent: String,
        callback: () -> Unit,
    ) {
        synchronized(list) {
            check(!unregistered) { "Cannot register hook '$canonicalEvent' on unloaded module '$name'" }
            check(list.size < ScriptApiBridge.MAX_HOOKS_PER_EVENT) {
                "Module '$name' exceeded maximum of ${ScriptApiBridge.MAX_HOOKS_PER_EVENT} '$canonicalEvent' hooks"
            }
            list.add(callback)
        }
    }

    fun addBooleanSetting(key: String, default: Boolean): Value<Boolean> {
        val value = boolean(key, default).notPersistent().doNotIncludeAlways()
        scriptSettings[key] = value
        return value
    }

    fun addIntSetting(key: String, default: Int, min: Int, max: Int): Value<Int> {
        val lo = minOf(min, max)
        val hi = maxOf(min, max)
        val clamped = default.coerceIn(lo, hi)
        val value = int(key, clamped, lo..hi).notPersistent().doNotIncludeAlways()
        scriptSettings[key] = value
        return value
    }

    fun addFloatSetting(key: String, default: Float, min: Float, max: Float): Value<Float> {
        require(default.isFinite() && min.isFinite() && max.isFinite()) {
            "Float setting '$key' requires finite default, min, and max values"
        }
        val lo = minOf(min, max)
        val hi = maxOf(min, max)
        val clamped = default.coerceIn(lo, hi)
        val value = float(key, clamped, lo..hi).notPersistent().doNotIncludeAlways()
        scriptSettings[key] = value
        return value
    }

    fun addTextSetting(key: String, default: String): Value<String> {
        val value = text(key, default).notPersistent().doNotIncludeAlways()
        scriptSettings[key] = value
        return value
    }

    fun addChoiceSetting(key: String, default: String, choices: List<String>): Value<Tagged> {
        val uniqueTags = LinkedHashSet<Tagged>()
        val seenLower = HashSet<String>()
        for (raw in choices) {
            val item = raw.trim()
            if (item.isNotEmpty() && seenLower.add(item.lowercase(Locale.ROOT))) {
                uniqueTags.add(item.asTagged())
            }
        }
        require(uniqueTags.isNotEmpty()) { "Choice setting '$key' must specify a non-empty choices list" }
        val matchedDefault = uniqueTags.firstOrNull { it.tag.equals(default.trim(), ignoreCase = true) }
            ?: uniqueTags.first()
        val value = enumChoice<Tagged>(key, matchedDefault, uniqueTags).notPersistent().doNotIncludeAlways()
        scriptSettings[key] = value
        return value
    }

    fun getSetting(key: String): Any? {
        val setting = findSetting(key)
            ?: throw IllegalArgumentException("Unknown setting '$key' on module '$name'")
        return when (val current = setting.get()) {
            is Tagged -> current.tag
            else -> current
        }
    }

    @Suppress("UNCHECKED_CAST", "ThrowsCount")
    fun setSetting(key: String, rawValue: Any?) {
        val setting = findSetting(key)
            ?: throw IllegalArgumentException("Unknown setting '$key' on module '$name'")
        when (setting.valueType) {
            ValueType.BOOLEAN -> (setting as Value<Boolean>).set(coerceBoolean(key, rawValue))
            ValueType.INT -> {
                val ranged = setting as RangedValue<Int>
                val range = ranged.range as IntRange
                ranged.set(coerceInt(key, rawValue).coerceIn(range.first, range.last))
            }
            ValueType.FLOAT -> {
                val ranged = setting as RangedValue<Float>
                val range = ranged.range as ClosedFloatingPointRange<Float>
                ranged.set(coerceFloat(key, rawValue).coerceIn(range.start, range.endInclusive))
            }
            ValueType.TEXT -> {
                val textVal = if (rawValue == null || Undefined.isUndefined(rawValue)) {
                    ""
                } else {
                    ScriptApiBridge.stringifyJsValue(rawValue)
                }
                (setting as Value<String>).set(textVal)
            }
            ValueType.CHOOSE -> {
                if (rawValue == null || Undefined.isUndefined(rawValue)) {
                    throw IllegalArgumentException("Setting '$key' expects a choice string")
                }
                val choiceName = ScriptApiBridge.stringifyJsValue(rawValue).trim()
                setting.setByString(choiceName)
            }
            else -> throw IllegalArgumentException("Unsupported script setting type: ${setting.valueType}")
        }
    }

    fun cleanupBeforeUnregister() {
        if (enabled && !unregistered) {
            runCatching { enabled = false }
        }
        unregistered = true
        enableCallbacks.clear()
        disableCallbacks.clear()
        tickCallbacks.clear()
    }

    private fun handleHeadlessStateChange(newState: Boolean) {
        if (newState) {
            if (!host.isModuleBlockedByHardenedLock(this)) {
                onEnabled()
            }
        } else {
            onDisabled()
        }
    }

    private fun findSetting(key: String): Value<*>? =
        scriptSettings[key] ?: scriptSettings.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value

    @Suppress("CognitiveComplexMethod")
    private fun runCallbacks(callbacks: CopyOnWriteArrayList<() -> Unit>, disableOnFailure: Boolean) {
        if (unregistered || callbacks.isEmpty()) return
        try {
            runInSharedBudget {
                for (callback in callbacks) {
                    if (unregistered) return@runInSharedBudget
                    callback()
                }
            }
        } catch (t: Throwable) {
            if (ScriptSandbox.isFatalJvmError(t)) throw t
            onCallbackFailure(t)
            if (disableOnFailure) {
                if (enabled) {
                    runCatching { enabled = false }
                } else {
                    pendingDisableAfterEnableFailure = true
                }
            }
        }
    }

    companion object {
        fun resolveCategory(rawCategory: String?): ModuleCategory {
            val trimmed = rawCategory?.trim().orEmpty()
            if (trimmed.isEmpty()) return ModuleCategories.MISC
            return ModuleCategories.byName(trimmed) ?: ModuleCategories.MISC
        }

        private fun coerceBoolean(key: String, raw: Any?): Boolean = when (raw) {
            is Boolean -> raw
            is Number -> raw.toDouble() != 0.0
            is String -> when (raw.trim().lowercase(Locale.ROOT)) {
                "true", "1", "yes", "on" -> true
                "false", "0", "no", "off" -> false
                else -> throw IllegalArgumentException("Setting '$key' expects a boolean, got '$raw'")
            }
            else -> throw IllegalArgumentException("Setting '$key' expects a boolean")
        }

        private fun coerceInt(key: String, raw: Any?): Int = when (raw) {
            is Number -> raw.toInt()
            is String -> raw.trim().toIntOrNull()
                ?: throw IllegalArgumentException("Setting '$key' expects an int, got '$raw'")
            else -> throw IllegalArgumentException("Setting '$key' expects an int")
        }

        private fun coerceFloat(key: String, raw: Any?): Float {
            val value = when (raw) {
                is Number -> raw.toFloat()
                is String -> raw.trim().toFloatOrNull()
                    ?: throw IllegalArgumentException("Setting '$key' expects a float, got '$raw'")
                else -> throw IllegalArgumentException("Setting '$key' expects a float")
            }
            require(value.isFinite()) { "Setting '$key' expects a finite float, got '$raw'" }
            return value
        }
    }
}
