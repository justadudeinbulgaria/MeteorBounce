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
package net.ccbluex.liquidbounce.integration.interop.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.config.ModulesConfigSaver
import net.ccbluex.liquidbounce.config.ValueGroupDeserializer
import net.ccbluex.liquidbounce.config.gson.fileGson
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.config.types.RangedValue
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.ValueType
import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.config.types.list.ChoiceListValue
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomation
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomationView
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartFeature
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartSwitches
import net.ccbluex.liquidbounce.frankenstein.smart.automation.nonBooleanFields
import net.ccbluex.liquidbounce.frankenstein.smart.automation.smartUpdateFrom
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.minecraft.client.Minecraft

/**
 * Client-control MCP actions (`MODULES` scope) with policy denylist enforcement,
 * cross-engine `ValueGroup` setting mutation, Interconnect coordination, and Smart Automation switches.
 */
internal object McpClientTools {

    /** Overridable in headless unit tests where `ModuleManager` / `ConfigSystem` cannot load `mc.gameDirectory`. */
    internal var modulesProvider: () -> Iterable<ClientModule> = { ModuleManager }

    fun toggleModule(name: String, enabled: Boolean?): Map<String, Any?> =
        McpModuleSettingsEditor.toggleModule(name, enabled)

    fun setModuleSetting(moduleName: String, settingPath: String, value: JsonElement): Map<String, Any?> =
        McpModuleSettingsEditor.setModuleSetting(moduleName, settingPath, value)

    fun setSmartAutomation(updates: JsonObject?): Map<String, Any?> =
        McpSmartAutomationBridge.setSmartAutomation(updates)
}

@Suppress("TooManyFunctions")
private object McpModuleSettingsEditor {

    private const val REDACTED = "[REDACTED]"

    fun toggleModule(name: String, enabled: Boolean?): Map<String, Any?> {
        val mod = findModule(name)
        enforceModulePolicy("toggleModule", mod)

        val desired = enabled ?: !mod.enabled
        if (mod.enabled != desired) {
            mod.enabled = desired
            if (NullableBypass.mc() != null) {
                InterconnectManager.onModuleToggled(mod.name, mod.enabled)
            }
            ModulesConfigSaver.requestSave()
        }
        return mapOf(
            "name" to mod.name,
            "enabled" to mod.enabled,
        )
    }

    fun setModuleSetting(moduleName: String, settingPath: String, value: JsonElement): Map<String, Any?> {
        val mod = findModule(moduleName)
        enforceModulePolicy("setModuleSetting", mod)

        val target = resolveSettingValue(mod, settingPath)
        check(!target.isImmutable) { "Setting '${target.name}' on module '${mod.name}' is immutable" }

        val sensitive = McpAccessPolicy.isSensitiveSetting(mod.name, target.name) ||
            McpAccessPolicy.isSensitiveSetting(mod.name, settingPath)
        val previous = if (sensitive) REDACTED else formatTargetForResponse(target, mod.name)

        applySettingJson(target, value)
        ModulesConfigSaver.requestSave()

        val updated = if (sensitive) REDACTED else formatTargetForResponse(target, mod.name)
        return mapOf(
            "module" to mod.name,
            "setting" to settingPath,
            "settingName" to target.name,
            "previousValue" to previous,
            "newValue" to updated,
        )
    }

    private fun findModule(rawName: String): ClientModule {
        val trimmed = rawName.trim()
        require(trimmed.isNotEmpty()) { "Module name cannot be empty" }
        return McpClientTools.modulesProvider().firstOrNull { mod ->
            mod.name.equals(trimmed, ignoreCase = true) ||
                mod.aliases.any { alias -> alias.equals(trimmed, ignoreCase = true) }
        } ?: error("Module not found: $rawName")
    }

    private fun enforceModulePolicy(toolName: String, mod: ClientModule) {
        val check = McpAccessPolicy.checkToolAccess(
            toolName = toolName,
            requiredScopes = setOf(McpScope.MODULES),
            targetModuleName = mod.name,
            targetModuleAliases = mod.aliases,
        )
        if (!check.allowed) {
            error(check.denialMessage ?: "Module '${mod.name}' is denied by MCP policy")
        }
    }

    private fun resolveSettingValue(module: ClientModule, settingPath: String): Value<*> {
        val segments = settingPath.split('.')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        require(segments.isNotEmpty()) { "Setting path cannot be empty" }

        var group: ValueGroup = module
        for (i in 0 until segments.lastIndex) {
            val seg = segments[i]
            group = findChildGroup(group, seg)
                ?: throw IllegalArgumentException(
                    "Setting group '$seg' not found in path '$settingPath' on '${module.name}'",
                )
        }
        val leafName = segments.last()
        return findChildValue(group, leafName)
            ?: throw IllegalArgumentException(
                "Setting '$leafName' not found in path '$settingPath' on '${module.name}'",
            )
    }

    private fun findChildGroup(group: ValueGroup, segment: String): ValueGroup? {
        val direct = group.inner.firstOrNull { matchesValueName(it, segment) }
        if (direct is ValueGroup) return direct
        if (group is ModeValueGroup<*>) {
            val matchedMode = group.modes.firstOrNull { matchesValueName(it, segment) }
            if (matchedMode != null) return matchedMode
            val inActive = group.activeMode.inner.firstOrNull { matchesValueName(it, segment) }
            if (inActive is ValueGroup) return inActive
        }
        return null
    }

    private fun findChildValue(group: ValueGroup, segment: String): Value<*>? {
        val direct = group.inner.firstOrNull { matchesValueName(it, segment) }
        if (direct != null) return direct
        if (group is ModeValueGroup<*>) {
            return group.activeMode.inner.firstOrNull { matchesValueName(it, segment) }
        }
        return null
    }

    private fun matchesValueName(value: Value<*>, segment: String): Boolean =
        value.name.equals(segment, ignoreCase = true) ||
            value.aliases.any { alias -> alias.equals(segment, ignoreCase = true) }

    private fun applySettingJson(target: Value<*>, element: JsonElement) {
        val expectFloat = target.get() is Float ||
            (target is RangedValue<*> && (target.inner as? ClosedRange<*>)?.start is Float)
        validateFiniteJsonTree(element, target.name, expectFloat)
        if (target is ValueGroup) {
            validateGroupFloatTypes(target, element)
        }
        when (target) {
            is ModeValueGroup<*> -> applyModeSetting(target, element)
            is ToggleableValueGroup -> applyToggleableGroupSetting(target, element)
            is ValueGroup -> {
                require(element.isJsonObject) { "Expected JSON object for ValueGroup '${target.name}'" }
                ValueGroupDeserializer.deserializeValueGroup(target, element.asJsonObject, includeTransient = true)
            }
            is ChoiceListValue<*> -> {
                require(element.isJsonPrimitive && element.asJsonPrimitive.isString) {
                    "Expected string choice name for '${target.name}'"
                }
                target.setByString(element.asString)
            }
            is RangedValue<*> -> applyRangedSetting(target, element)
            else -> {
                if (target.get() is Boolean) {
                    require(element.isJsonPrimitive && element.asJsonPrimitive.isBoolean) {
                        "Expected boolean (true/false) for '${target.name}'"
                    }
                }
                target.deserializeFrom(fileGson, element)
            }
        }
    }

    private fun applyModeSetting(target: ModeValueGroup<*>, element: JsonElement) {
        when {
            element.isJsonPrimitive && element.asJsonPrimitive.isString -> target.setByString(element.asString)
            element.isJsonObject -> ValueGroupDeserializer.deserializeValue(
                target,
                element.asJsonObject,
                includeTransient = true,
            )
            else -> throw IllegalArgumentException("Expected mode name string or object for '${target.name}'")
        }
    }

    private fun applyToggleableGroupSetting(target: ToggleableValueGroup, element: JsonElement) {
        when {
            element.isJsonPrimitive && element.asJsonPrimitive.isBoolean -> target.enabled = element.asBoolean
            element.isJsonObject -> ValueGroupDeserializer.deserializeValueGroup(
                target,
                element.asJsonObject,
                includeTransient = true,
            )
            else -> throw IllegalArgumentException("Expected boolean or object for '${target.name}'")
        }
    }

    private fun applyRangedSetting(target: RangedValue<*>, element: JsonElement) {
        val inner = target.inner
        if (inner is ClosedRange<*>) {
            val isFloatRange = inner.start is Float
            when {
                element.isJsonPrimitive && element.asJsonPrimitive.isString -> {
                    validateFiniteRangeString(element.asString, target.name, isFloatRange)
                    target.setByString(element.asString)
                }
                element.isJsonArray -> {
                    val arr: JsonArray = element.asJsonArray
                    require(arr.size() == 2) { "Range array for '${target.name}' must have 2 elements" }
                    validateRangeEndpoint(arr[0], target.name, isFloatRange)
                    validateRangeEndpoint(arr[1], target.name, isFloatRange)
                    target.setByString("${arr[0].asString}..${arr[1].asString}")
                }
                element.isJsonObject -> {
                    val obj = element.asJsonObject
                    val from = obj.get("from")
                    val to = obj.get("to")
                    require(from != null && to != null) {
                        "Range object for '${target.name}' must have 'from' and 'to'"
                    }
                    validateRangeEndpoint(from, target.name, isFloatRange)
                    validateRangeEndpoint(to, target.name, isFloatRange)
                    target.deserializeFrom(fileGson, element)
                }
                else -> throw IllegalArgumentException(
                    "Expected 'min..max', [min,max], or {from,to} for '${target.name}'",
                )
            }
            return
        }
        require(element.isJsonPrimitive && element.asJsonPrimitive.isNumber) {
            "Expected numeric value for '${target.name}'"
        }
        validateFiniteNumberPrimitive(element.asJsonPrimitive, target.name, expectFloat = inner is Float)
        target.deserializeFrom(fileGson, element)
    }

    private fun validateFiniteJsonTree(element: JsonElement, settingName: String, expectFloat: Boolean) {
        when {
            element.isJsonPrimitive -> {
                val prim = element.asJsonPrimitive
                if (prim.isNumber) {
                    validateFiniteNumberPrimitive(prim, settingName, expectFloat)
                }
            }
            element.isJsonArray -> {
                for (item in element.asJsonArray) {
                    validateFiniteJsonTree(item, settingName, expectFloat)
                }
            }
            element.isJsonObject -> {
                val obj = element.asJsonObject
                if (obj.has("from") && obj.has("to")) {
                    validateRangeEndpoint(obj.get("from"), settingName, expectFloat)
                    validateRangeEndpoint(obj.get("to"), settingName, expectFloat)
                }
                val valueTypeStr = obj.get("valueType")
                    ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
                    ?.asString
                val floatValueType = valueTypeStr.equals("FLOAT", ignoreCase = true) ||
                    valueTypeStr.equals("FLOAT_RANGE", ignoreCase = true)
                for ((key, child) in obj.entrySet()) {
                    val childExpectFloat = expectFloat || (key == "value" && floatValueType)
                    validateFiniteJsonTree(child, settingName, childExpectFloat)
                }
            }
        }
    }

    private fun validateGroupFloatTypes(group: ValueGroup, element: JsonElement) {
        if (!element.isJsonObject) return
        val obj = element.asJsonObject
        if (group is ModeValueGroup<*>) {
            validateModeChoicesFloatTypes(group, obj)
        }
        val storedValues = obj.get("value")?.takeIf { it.isJsonArray }?.asJsonArray ?: return
        for (item in storedValues) {
            if (item.isJsonObject) {
                validateGroupEntryFloatType(group, item.asJsonObject)
            }
        }
    }

    private fun validateModeChoicesFloatTypes(group: ModeValueGroup<*>, obj: JsonObject) {
        val choicesObj = obj.get("choices")?.takeIf { it.isJsonObject }?.asJsonObject ?: return
        for (choice in group.modes) {
            val choiceElem = choicesObj.get(choice.name)
                ?: choice.aliases.firstNotNullOfOrNull { alias -> choicesObj.get(alias) }
            if (choiceElem != null) {
                validateGroupFloatTypes(choice, choiceElem)
            }
        }
    }

    private fun validateGroupEntryFloatType(group: ValueGroup, itemObj: JsonObject) {
        val childName = itemObj.get("name")?.takeIf { it.isJsonPrimitive }?.asString ?: return
        val child = group.inner.firstOrNull { matchesValueName(it, childName) } ?: return
        if (child is ValueGroup) {
            validateGroupFloatTypes(child, itemObj)
        } else if (child.valueType == ValueType.FLOAT || child.valueType == ValueType.FLOAT_RANGE) {
            itemObj.get("value")?.let { validateFiniteJsonTree(it, child.name, expectFloat = true) }
        }
    }

    private fun validateFiniteNumberPrimitive(
        prim: com.google.gson.JsonPrimitive,
        settingName: String,
        expectFloat: Boolean,
    ) {
        val asDouble = prim.asDouble
        require(asDouble.isFinite()) {
            "Numeric value for '$settingName' must be finite (got $asDouble)"
        }
        if (expectFloat) {
            val asFloat = prim.asFloat
            require(asFloat.isFinite()) {
                "Float value for '$settingName' must be finite (got $asDouble)"
            }
        }
    }

    private fun validateFiniteRangeString(raw: String, settingName: String, isFloatRange: Boolean) {
        val parts = raw.split("..")
        require(parts.size == 2) { "Invalid range string '$raw' for '$settingName' (expected 'min..max')" }
        validateFiniteEndpointString(parts[0], settingName, isFloatRange)
        validateFiniteEndpointString(parts[1], settingName, isFloatRange)
    }

    private fun validateRangeEndpoint(elem: JsonElement, settingName: String, isFloatRange: Boolean) {
        require(elem.isJsonPrimitive) { "Range endpoint for '$settingName' must be a finite number" }
        val prim = elem.asJsonPrimitive
        if (prim.isNumber) {
            validateFiniteNumberPrimitive(prim, settingName, isFloatRange)
        } else if (prim.isString) {
            validateFiniteEndpointString(prim.asString, settingName, isFloatRange)
        } else {
            throw IllegalArgumentException("Range endpoint '$elem' for '$settingName' must be numeric")
        }
    }

    private fun validateFiniteEndpointString(raw: String, settingName: String, isFloatRange: Boolean) {
        val trimmed = raw.trim()
        val asDouble = trimmed.toDoubleOrNull()
            ?: throw IllegalArgumentException("Range endpoint '$raw' for '$settingName' is not a valid number")
        require(asDouble.isFinite()) {
            "Range endpoint '$raw' for '$settingName' must be finite"
        }
        if (isFloatRange) {
            val asFloat = asDouble.toFloat()
            require(asFloat.isFinite()) {
                "Float range endpoint '$raw' for '$settingName' overflows finite Float"
            }
        }
    }

    private fun formatTargetForResponse(target: Value<*>, moduleName: String): Any? {
        if (target is ValueGroup && target !is ModeValueGroup<*>) {
            val serializedTree = if (Minecraft.getInstance() != null) {
                ConfigSystem.serializeValueGroup(target, gson = interopGson)
            } else {
                interopGson.toJsonTree(target, ValueGroup::class.javaObjectType)
            }
            val sanitized = McpPerceptionTools.sanitizeModuleSettingsJson(serializedTree, moduleName)
            return McpToolSupport.sanitizeSpecialNumbers(McpPerceptionTools.jsonElementToKotlin(sanitized))
        }
        return McpToolSupport.sanitizeSpecialNumbers(formatValueForResponse(target.getValue()))
    }

    private fun formatValueForResponse(raw: Any): Any = when (raw) {
        is IntArray -> raw.toList()
        is Array<*> -> raw.toList()
        else -> raw
    }
}

private object McpSmartAutomationBridge {

    private val SMART_TOP_LEVEL_KEYS = setOf("master", "allowUnsafe", "showActions", "paused", "features")

    fun setSmartAutomation(updates: JsonObject?): Map<String, Any?> {
        if (updates != null && updates.size() > 0) {
            val normalized = normalizeSmartUpdateBody(updates)
            val badFields = nonBooleanFields(normalized)
            require(badFields.isEmpty()) {
                "Smart automation needs true or false: ${badFields.joinToString(", ")}"
            }
            val parsed = smartUpdateFrom(normalized)
                ?: throw IllegalArgumentException("Invalid Smart Automation update payload")
            val refusal = SmartSwitches.apply(parsed)
            require(refusal == null) { refusal ?: "Smart Automation update refused" }
            ModulesConfigSaver.requestSave()
        }
        return viewToMap(SmartAutomation.view())
    }

    private fun normalizeSmartUpdateBody(raw: JsonObject): JsonObject {
        val unwrapped = raw.get("updates")?.takeIf { it.isJsonObject }?.asJsonObject ?: raw
        val out = JsonObject()
        val featuresObj = (unwrapped.get("features") as? JsonObject)?.deepCopy() ?: JsonObject()
        var hasTopLevelFeature = false

        for ((key, value) in unwrapped.entrySet()) {
            if (key == "features") continue
            if (key in SMART_TOP_LEVEL_KEYS) {
                out.add(key, value)
            } else if (SmartFeature.byId(key) != null) {
                featuresObj.add(key, value)
                hasTopLevelFeature = true
            } else {
                featuresObj.add(key, value)
                hasTopLevelFeature = true
            }
        }
        if (unwrapped.has("features") || hasTopLevelFeature) {
            out.add("features", featuresObj)
        }
        return out
    }

    private fun viewToMap(view: SmartAutomationView): Map<String, Any?> = mapOf(
        "master" to view.master,
        "allowUnsafe" to view.allowUnsafe,
        "paused" to view.paused,
        "showActions" to view.showActions,
        "pauseKey" to view.pauseKey,
        "activity" to view.activity,
        "danger" to view.danger,
        "heldBack" to view.heldBack,
        "features" to view.features.map { f ->
            mapOf(
                "id" to f.id,
                "name" to f.name,
                "kind" to f.kind,
                "risk" to f.risk,
                "situations" to f.situations,
                "enabled" to f.enabled,
                "state" to f.state,
                "locked" to f.locked,
            )
        },
        "actions" to view.actions.map { a ->
            mapOf(
                "seq" to a.seq,
                "feature" to a.feature,
                "text" to a.text,
                "at" to a.at,
                "lastAt" to a.lastAt,
            )
        },
    )
}
