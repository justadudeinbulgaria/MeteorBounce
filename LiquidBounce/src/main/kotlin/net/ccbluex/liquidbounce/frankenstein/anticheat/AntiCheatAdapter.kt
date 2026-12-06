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

package net.ccbluex.liquidbounce.frankenstein.anticheat

import net.ccbluex.liquidbounce.config.types.RangedValue
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.hotpoint.UniversalRotationBridge
import java.util.Locale
import kotlin.math.abs

/**
 * Abstraction over LiquidBounce modules and [UniversalRotationBridge] so [AntiCheatAdapter]
 * can execute both in live Minecraft and in 100% headless JUnit tests.
 */
interface AdaptationTarget {
    var rotationHumanSmoothing: Boolean
    var rotationJitter: Float

    fun isModuleEnabled(moduleName: String): Boolean
    fun setModuleEnabled(moduleName: String, enabled: Boolean): Boolean
    fun getMode(moduleName: String, groupPath: String): String?
    fun setMode(moduleName: String, groupPath: String, modeTag: String): Boolean
    fun getFloat(moduleName: String, valuePath: String): Float?
    fun setFloat(moduleName: String, valuePath: String, value: Float): Boolean
    fun getBoolean(moduleName: String, valuePath: String): Boolean?
    fun setBoolean(moduleName: String, valuePath: String, value: Boolean): Boolean
}

private object ValuePathResolver {
    fun resolve(moduleName: String, path: String): Value<*>? {
        var current: Value<*> = ModuleManager[moduleName] ?: return null
        val segments = path.split('.').filter { it.isNotBlank() }
        for (segment in segments) {
            current = findChild(current, segment) ?: return null
        }
        return current
    }

    fun clampFloat(value: Value<*>, candidate: Float): Float {
        if (value !is RangedValue<*>) return candidate
        val min = value.range.start as? Float ?: return candidate
        val max = value.range.endInclusive as? Float ?: return candidate
        return candidate.coerceIn(min, max)
    }

    private fun findChild(parent: Value<*>, segment: String): Value<*>? {
        if (parent is ModeValueGroup<*>) {
            val modeMatch = parent.modes.firstOrNull { matchesName(it, segment) }
            if (modeMatch != null) return modeMatch
        }
        return (parent as? ValueGroup)?.inner?.firstOrNull { matchesName(it, segment) }
    }

    private fun matchesName(value: Value<*>, segment: String): Boolean =
        value.name.equals(segment, ignoreCase = true) ||
            value.aliases.any { it.equals(segment, ignoreCase = true) }
}

/**
 * Production [AdaptationTarget] backed by [ModuleManager] and [UniversalRotationBridge].
 *
 * Threading: Callers MUST invoke mutations on the Minecraft render/client thread (e.g. via `mc.execute`),
 * because toggling LiquidBounce modules and changing `Value`/`ModeValueGroup` instances dispatches
 * synchronous client events and interacts with game state.
 */
object LiveModuleAdaptationTarget : AdaptationTarget {

    override var rotationHumanSmoothing: Boolean
        get() = UniversalRotationBridge.humanSmoothingEnabled
        set(value) {
            UniversalRotationBridge.humanSmoothingEnabled = value
        }

    override var rotationJitter: Float
        get() = UniversalRotationBridge.jitterAmount
        set(value) {
            UniversalRotationBridge.jitterAmount = value
        }

    override fun isModuleEnabled(moduleName: String): Boolean =
        ModuleManager[moduleName]?.enabled == true

    override fun setModuleEnabled(moduleName: String, enabled: Boolean): Boolean {
        val module = ModuleManager[moduleName] ?: return false
        if (module.enabled != enabled) {
            module.enabled = enabled
        }
        return true
    }

    override fun getMode(moduleName: String, groupPath: String): String? {
        val group = ValuePathResolver.resolve(moduleName, groupPath) as? ModeValueGroup<*> ?: return null
        return group.activeMode.tag
    }

    override fun setMode(moduleName: String, groupPath: String, modeTag: String): Boolean {
        val group = ValuePathResolver.resolve(moduleName, groupPath) as? ModeValueGroup<*> ?: return false
        val matched = group.modes.firstOrNull { mode ->
            mode.tag.equals(modeTag, ignoreCase = true) ||
                mode.aliases.any { alias -> alias.equals(modeTag, ignoreCase = true) }
        } ?: return false
        if (group.activeMode === matched) return true
        return runCatching {
            group.setByString(matched.tag)
            true
        }.getOrDefault(false)
    }

    override fun getFloat(moduleName: String, valuePath: String): Float? =
        ValuePathResolver.resolve(moduleName, valuePath)?.get() as? Float

    @Suppress("UNCHECKED_CAST")
    override fun setFloat(moduleName: String, valuePath: String, value: Float): Boolean {
        val resolved = ValuePathResolver.resolve(moduleName, valuePath) ?: return false
        if (resolved.get() !is Float) return false
        val clamped = ValuePathResolver.clampFloat(resolved, value)
        return runCatching {
            (resolved as Value<Float>).set(clamped)
            true
        }.getOrDefault(false)
    }

    override fun getBoolean(moduleName: String, valuePath: String): Boolean? =
        when (val resolved = ValuePathResolver.resolve(moduleName, valuePath)) {
            is ToggleableValueGroup -> resolved.enabled
            else -> resolved?.get() as? Boolean
        }

    @Suppress("UNCHECKED_CAST")
    override fun setBoolean(moduleName: String, valuePath: String, value: Boolean): Boolean {
        val resolved = ValuePathResolver.resolve(moduleName, valuePath) ?: return false
        return when {
            resolved is ToggleableValueGroup -> runCatching {
                resolved.enabled = value
                true
            }.getOrDefault(false)
            resolved.get() is Boolean -> runCatching {
                (resolved as Value<Boolean>).set(value)
                true
            }.getOrDefault(false)
            else -> false
        }
    }
}

private sealed interface SnapshotValue {
    fun format(): String

    data class ModeVal(val value: String) : SnapshotValue {
        override fun format(): String = value
    }

    data class FloatVal(val value: Float) : SnapshotValue {
        override fun format(): String = String.format(Locale.ROOT, "%.2f", value)
    }

    data class BoolVal(val value: Boolean) : SnapshotValue {
        override fun format(): String = value.toString()
    }

    data class ModuleEnabledVal(val value: Boolean) : SnapshotValue {
        override fun format(): String = if (value) "Enabled" else "Disabled"
    }

    data class RotationSmoothingVal(val value: Boolean) : SnapshotValue {
        override fun format(): String = value.toString()
    }

    data class RotationJitterVal(val value: Float) : SnapshotValue {
        override fun format(): String = String.format(Locale.ROOT, "%.2f", value)
    }
}

private data class SnapshotEntry(
    val key: String,
    val moduleName: String,
    val settingName: String,
    val targetPath: String,
    val originalValue: SnapshotValue,
    var appliedValue: SnapshotValue,
    var userPinned: Boolean = false,
    var reason: String = "",
    var steppedDownProfile: AntiCheatProfile? = null
) {
    fun toRecord(): AdaptationRecord = AdaptationRecord(
        key = key,
        moduleName = moduleName,
        settingName = settingName,
        originalValue = originalValue.format(),
        adaptedValue = appliedValue.format(),
        userPinned = userPinned,
        reason = reason
    )
}

private object SnapshotOperations {
    const val FLOAT_EPSILON: Float = 1e-4f
    const val ROTATION_MODULE: String = "UniversalRotationBridge"
    const val ROTATION_SMOOTHING_KEY: String = "UniversalRotationBridge.HumanSmoothing"
    const val ROTATION_JITTER_KEY: String = "UniversalRotationBridge.Jitter"

    fun valuesMatch(first: SnapshotValue?, second: SnapshotValue): Boolean = when {
        first is SnapshotValue.ModeVal && second is SnapshotValue.ModeVal ->
            first.value.equals(second.value, ignoreCase = true)
        first is SnapshotValue.FloatVal && second is SnapshotValue.FloatVal ->
            abs(first.value - second.value) <= FLOAT_EPSILON
        first is SnapshotValue.BoolVal && second is SnapshotValue.BoolVal ->
            first.value == second.value
        first is SnapshotValue.ModuleEnabledVal && second is SnapshotValue.ModuleEnabledVal ->
            first.value == second.value
        first is SnapshotValue.RotationSmoothingVal && second is SnapshotValue.RotationSmoothingVal ->
            first.value == second.value
        first is SnapshotValue.RotationJitterVal && second is SnapshotValue.RotationJitterVal ->
            abs(first.value - second.value) <= FLOAT_EPSILON
        else -> false
    }

    fun readLiveValue(target: AdaptationTarget, entry: SnapshotEntry): SnapshotValue? = when (entry.originalValue) {
        is SnapshotValue.ModeVal -> target.getMode(entry.moduleName, entry.targetPath)?.let(SnapshotValue::ModeVal)
        is SnapshotValue.FloatVal -> target.getFloat(entry.moduleName, entry.targetPath)?.let(SnapshotValue::FloatVal)
        is SnapshotValue.BoolVal -> target.getBoolean(entry.moduleName, entry.targetPath)?.let(SnapshotValue::BoolVal)
        is SnapshotValue.ModuleEnabledVal -> SnapshotValue.ModuleEnabledVal(target.isModuleEnabled(entry.moduleName))
        is SnapshotValue.RotationSmoothingVal -> SnapshotValue.RotationSmoothingVal(target.rotationHumanSmoothing)
        is SnapshotValue.RotationJitterVal -> SnapshotValue.RotationJitterVal(target.rotationJitter)
    }

    fun writeValue(target: AdaptationTarget, entry: SnapshotEntry, value: SnapshotValue): Boolean = when (value) {
        is SnapshotValue.ModeVal -> target.setMode(entry.moduleName, entry.targetPath, value.value)
        is SnapshotValue.FloatVal -> target.setFloat(entry.moduleName, entry.targetPath, value.value)
        is SnapshotValue.BoolVal -> target.setBoolean(entry.moduleName, entry.targetPath, value.value)
        is SnapshotValue.ModuleEnabledVal -> target.setModuleEnabled(entry.moduleName, value.value)
        is SnapshotValue.RotationSmoothingVal -> {
            target.rotationHumanSmoothing = value.value
            true
        }
        is SnapshotValue.RotationJitterVal -> {
            target.rotationJitter = value.value
            true
        }
    }

    fun canonicalKey(moduleName: String, path: String): String = "$moduleName.$path"
    fun normalizeKey(key: String): String = key.trim().lowercase(Locale.ROOT)
}

/**
 * Snapshot store and pin-aware restore/upsert ledger shared by [AntiCheatAdapter] helpers.
 */
private class AdaptationLedger(val target: AdaptationTarget) {
    val snapshots = LinkedHashMap<String, SnapshotEntry>()
    val userPinnedKeys = mutableSetOf<String>()
    var exemptModules: Set<String> = emptySet()
    var restoring: Boolean = false
        private set

    inline fun withRestoringGuard(block: () -> Unit) {
        val previous = restoring
        restoring = true
        try {
            block()
        } finally {
            restoring = previous
        }
    }

    fun isExempt(moduleName: String): Boolean = moduleName.lowercase(Locale.ROOT) in exemptModules
    fun isPinned(key: String): Boolean = SnapshotOperations.normalizeKey(key) in userPinnedKeys

    fun markPinned(key: String) {
        val normalized = SnapshotOperations.normalizeKey(key)
        userPinnedKeys.add(normalized)
        snapshots.values.firstOrNull {
            SnapshotOperations.normalizeKey(it.key) == normalized
        }?.userPinned = true
    }

    fun syncManualEdits() {
        for (entry in snapshots.values) {
            if (entry.userPinned) continue
            val live = SnapshotOperations.readLiveValue(target, entry) ?: continue
            if (!SnapshotOperations.valuesMatch(live, entry.appliedValue)) {
                entry.userPinned = true
                userPinnedKeys.add(SnapshotOperations.normalizeKey(entry.key))
            }
        }
    }

    fun recordChange(
        key: String,
        moduleName: String,
        path: String,
        original: SnapshotValue,
        applied: SnapshotValue,
        reason: String,
        steppedDownProfile: AntiCheatProfile? = null
    ) {
        val existing = snapshots[key]
        if (existing != null) {
            existing.appliedValue = applied
            existing.reason = reason
            existing.steppedDownProfile = steppedDownProfile
            return
        }
        snapshots[key] = SnapshotEntry(
            key = key,
            moduleName = moduleName,
            settingName = path,
            targetPath = path,
            originalValue = original,
            appliedValue = applied,
            reason = reason,
            steppedDownProfile = steppedDownProfile
        )
    }

    fun restoreSingleKey(key: String) {
        val entry = snapshots.remove(key) ?: return
        if (entry.userPinned || isPinned(key)) return
        SnapshotOperations.writeValue(target, entry, entry.originalValue)
    }

    fun restoreObsoleteKeys(desiredNormalizedKeys: Set<String>) {
        withRestoringGuard {
            val obsolete = snapshots.keys.filter { SnapshotOperations.normalizeKey(it) !in desiredNormalizedKeys }
            obsolete.forEach(::restoreSingleKey)
        }
    }

    fun restoreAll(clearUserPins: Boolean) {
        withRestoringGuard {
            syncManualEdits()
            snapshots.keys.toList().forEach(::restoreSingleKey)
            snapshots.clear()
            if (clearUserPins) {
                userPinnedKeys.clear()
            }
        }
    }
}

/**
 * Applies declarative [ProfileAdaptationPlan] rules and watchdog step-downs against an [AdaptationLedger].
 */
private class AdaptationRuleApplier(private val ledger: AdaptationLedger) {

    fun computeDesiredKeys(plan: ProfileAdaptationPlan): Set<String> {
        val disableSet = if (plan.strictness == AdaptStrictness.CONSERVATIVE) {
            plan.disableOnConservative
                .map { it.lowercase(Locale.ROOT) }
                .filterNot { ledger.isExempt(it) || ledger.isPinned("$it.Enabled") }
                .toSet()
        } else {
            emptySet()
        }
        val desired = mutableSetOf<String>()
        disableSet.forEach { module ->
            desired.add(SnapshotOperations.normalizeKey("$module.Enabled"))
        }
        collectActiveRuleKeys(desired, disableSet, plan.modeOverrides.map { it.moduleName to it.groupPath })
        collectActiveRuleKeys(desired, disableSet, plan.valueCaps.map { it.moduleName to it.valuePath })
        collectActiveRuleKeys(desired, disableSet, plan.boolOverrides.map { it.moduleName to it.valuePath })
        if (plan.hygiene.applyRotationOverrides) {
            desired.add(SnapshotOperations.normalizeKey(SnapshotOperations.ROTATION_SMOOTHING_KEY))
            desired.add(SnapshotOperations.normalizeKey(SnapshotOperations.ROTATION_JITTER_KEY))
        }
        return desired
    }

    fun applyConservativeDisables(plan: ProfileAdaptationPlan) {
        for (moduleName in plan.disableOnConservative) {
            val key = SnapshotOperations.canonicalKey(moduleName, "Enabled")
            if (ledger.isExempt(moduleName) || ledger.isPinned(key) || !ledger.target.isModuleEnabled(moduleName)) {
                continue
            }
            if (ledger.target.setModuleEnabled(moduleName, false)) {
                ledger.recordChange(
                    key = key,
                    moduleName = moduleName,
                    path = "Enabled",
                    original = SnapshotValue.ModuleEnabledVal(true),
                    applied = SnapshotValue.ModuleEnabledVal(false),
                    reason = "${plan.profile.displayName} conservative disable"
                )
            }
        }
    }

    fun applyModuleRules(plan: ProfileAdaptationPlan, filterModule: String?) {
        plan.modeOverrides.filter { isActiveTarget(it.moduleName, filterModule) }.forEach {
            applyModeRule(it, plan.profile)
        }
        plan.valueCaps.filter { isActiveTarget(it.moduleName, filterModule) }.forEach {
            applyNumericCap(it, plan.profile)
        }
        plan.boolOverrides.filter { isActiveTarget(it.moduleName, filterModule) }.forEach(::applyBoolRule)
    }

    fun applyRotationRules(plan: ProfileAdaptationPlan) {
        if (!plan.hygiene.applyRotationOverrides) return
        val reason = "${plan.profile.displayName} rotation smoothing"
        applyRotationSmoothing(plan.humanRotations, reason)
        applyRotationJitter(plan.rotationJitter, reason)
    }

    private fun collectActiveRuleKeys(
        desired: MutableSet<String>,
        disableSet: Set<String>,
        pairs: List<Pair<String, String>>
    ) {
        for ((module, path) in pairs) {
            val lower = module.lowercase(Locale.ROOT)
            if (lower !in disableSet && !ledger.isExempt(lower) && ledger.target.isModuleEnabled(module)) {
                desired.add(SnapshotOperations.normalizeKey(SnapshotOperations.canonicalKey(module, path)))
            }
        }
    }

    private fun isActiveTarget(moduleName: String, filterModule: String?): Boolean {
        if (filterModule != null && !moduleName.equals(filterModule, ignoreCase = true)) return false
        return !ledger.isExempt(moduleName) && ledger.target.isModuleEnabled(moduleName)
    }

    private fun applyModeRule(rule: ModeRule, profile: AntiCheatProfile) {
        val key = SnapshotOperations.canonicalKey(rule.moduleName, rule.groupPath)
        if (ledger.isPinned(key)) return
        val existing = ledger.snapshots[key]
        if (existing?.steppedDownProfile == profile) return
        val current = ledger.target.getMode(rule.moduleName, rule.groupPath) ?: return
        val original = (existing?.originalValue as? SnapshotValue.ModeVal)?.value ?: current

        if (original.equals(rule.targetMode, ignoreCase = true)) {
            if (existing != null) ledger.restoreSingleKey(key)
            return
        }
        if (current.equals(rule.targetMode, ignoreCase = true)) {
            existing?.appliedValue = SnapshotValue.ModeVal(rule.targetMode)
            existing?.reason = rule.reason
            existing?.steppedDownProfile = null
            return
        }
        if (!ledger.target.setMode(rule.moduleName, rule.groupPath, rule.targetMode)) return
        ledger.recordChange(
            key = key,
            moduleName = rule.moduleName,
            path = rule.groupPath,
            original = SnapshotValue.ModeVal(original),
            applied = SnapshotValue.ModeVal(rule.targetMode),
            reason = rule.reason
        )
    }

    private fun applyNumericCap(rule: NumericCapRule, profile: AntiCheatProfile) {
        val key = SnapshotOperations.canonicalKey(rule.moduleName, rule.valuePath)
        if (ledger.isPinned(key)) return
        val existing = ledger.snapshots[key]
        if (existing?.steppedDownProfile == profile) return
        val current = ledger.target.getFloat(rule.moduleName, rule.valuePath) ?: return
        val original = (existing?.originalValue as? SnapshotValue.FloatVal)?.value ?: current

        if (original <= rule.maxFloat + SnapshotOperations.FLOAT_EPSILON) {
            if (existing != null) ledger.restoreSingleKey(key)
            return
        }
        val desired = minOf(original, rule.maxFloat)
        if (abs(current - desired) <= SnapshotOperations.FLOAT_EPSILON) {
            existing?.appliedValue = SnapshotValue.FloatVal(desired)
            existing?.reason = rule.reason
            existing?.steppedDownProfile = null
            return
        }
        if (!ledger.target.setFloat(rule.moduleName, rule.valuePath, desired)) return
        val actualApplied = ledger.target.getFloat(rule.moduleName, rule.valuePath) ?: desired
        ledger.recordChange(
            key = key,
            moduleName = rule.moduleName,
            path = rule.valuePath,
            original = SnapshotValue.FloatVal(original),
            applied = SnapshotValue.FloatVal(actualApplied),
            reason = rule.reason
        )
    }

    private fun applyBoolRule(rule: BoolRule) {
        val key = SnapshotOperations.canonicalKey(rule.moduleName, rule.valuePath)
        if (ledger.isPinned(key)) return
        val existing = ledger.snapshots[key]
        val current = ledger.target.getBoolean(rule.moduleName, rule.valuePath) ?: return
        val original = (existing?.originalValue as? SnapshotValue.BoolVal)?.value ?: current

        if (original == rule.targetValue) {
            if (existing != null) ledger.restoreSingleKey(key)
            return
        }
        if (current == rule.targetValue) {
            existing?.appliedValue = SnapshotValue.BoolVal(rule.targetValue)
            existing?.reason = rule.reason
            return
        }
        if (!ledger.target.setBoolean(rule.moduleName, rule.valuePath, rule.targetValue)) return
        ledger.recordChange(
            key = key,
            moduleName = rule.moduleName,
            path = rule.valuePath,
            original = SnapshotValue.BoolVal(original),
            applied = SnapshotValue.BoolVal(rule.targetValue),
            reason = rule.reason
        )
    }

    private fun applyRotationSmoothing(desired: Boolean, reason: String) {
        val key = SnapshotOperations.ROTATION_SMOOTHING_KEY
        if (ledger.isPinned(key)) return
        val existing = ledger.snapshots[key]
        val current = ledger.target.rotationHumanSmoothing
        val original = (existing?.originalValue as? SnapshotValue.RotationSmoothingVal)?.value ?: current

        if (original == desired) {
            if (existing != null) ledger.restoreSingleKey(key)
            return
        }
        if (current != desired) {
            ledger.target.rotationHumanSmoothing = desired
        }
        ledger.recordChange(
            key = key,
            moduleName = SnapshotOperations.ROTATION_MODULE,
            path = "HumanSmoothing",
            original = SnapshotValue.RotationSmoothingVal(original),
            applied = SnapshotValue.RotationSmoothingVal(desired),
            reason = reason
        )
    }

    private fun applyRotationJitter(desired: Float, reason: String) {
        val key = SnapshotOperations.ROTATION_JITTER_KEY
        if (ledger.isPinned(key)) return
        val existing = ledger.snapshots[key]
        val current = ledger.target.rotationJitter
        val original = (existing?.originalValue as? SnapshotValue.RotationJitterVal)?.value ?: current

        if (abs(original - desired) <= SnapshotOperations.FLOAT_EPSILON) {
            if (existing != null) ledger.restoreSingleKey(key)
            return
        }
        if (abs(current - desired) > SnapshotOperations.FLOAT_EPSILON) {
            ledger.target.rotationJitter = desired
        }
        ledger.recordChange(
            key = key,
            moduleName = SnapshotOperations.ROTATION_MODULE,
            path = "Jitter",
            original = SnapshotValue.RotationJitterVal(original),
            applied = SnapshotValue.RotationJitterVal(desired),
            reason = reason
        )
    }
}

private class AdaptationStepDown(private val ledger: AdaptationLedger) {

    fun stepDown(moduleName: String, plan: ProfileAdaptationPlan): String? {
        val modeStep = plan.modeOverrides
            .asSequence()
            .filter { it.moduleName.equals(moduleName, ignoreCase = true) }
            .firstNotNullOfOrNull { tryStepDownMode(it, plan.profile) }
        if (modeStep != null) return modeStep

        val numericCandidates = prioritizeActiveModeCaps(
            plan.valueCaps.filter { it.moduleName.equals(moduleName, ignoreCase = true) }
        )
        return numericCandidates.firstNotNullOfOrNull { tryStepDownNumeric(it, plan.profile) }
    }

    private fun prioritizeActiveModeCaps(rules: List<NumericCapRule>): List<NumericCapRule> {
        if (rules.size <= 1) return rules
        val matchingActive = mutableListOf<NumericCapRule>()
        val others = mutableListOf<NumericCapRule>()
        for (rule in rules) {
            val segments = rule.valuePath.split('.')
            val activeMode = if (segments.size >= 3) {
                ledger.target.getMode(rule.moduleName, segments[0])
            } else {
                null
            }
            if (activeMode != null && segments[1].equals(activeMode, ignoreCase = true)) {
                matchingActive.add(rule)
            } else {
                others.add(rule)
            }
        }
        return matchingActive + others
    }

    private fun tryStepDownMode(rule: ModeRule, profile: AntiCheatProfile): String? {
        val stepTarget = rule.strictnessStepDownMode ?: return null
        val key = SnapshotOperations.canonicalKey(rule.moduleName, rule.groupPath)
        if (ledger.isPinned(key)) return null
        val current = ledger.target.getMode(rule.moduleName, rule.groupPath) ?: return null
        if (current.equals(stepTarget, ignoreCase = true)) return null
        if (!ledger.target.setMode(rule.moduleName, rule.groupPath, stepTarget)) return null

        ledger.recordChange(
            key = key,
            moduleName = rule.moduleName,
            path = rule.groupPath,
            original = SnapshotValue.ModeVal(current),
            applied = SnapshotValue.ModeVal(stepTarget),
            reason = "Watchdog step-down (${profile.displayName})",
            steppedDownProfile = profile
        )
        return "${rule.moduleName}.${rule.groupPath}: $current -> $stepTarget"
    }

    private fun tryStepDownNumeric(rule: NumericCapRule, profile: AntiCheatProfile): String? {
        val stepTarget = rule.stepDownFloat ?: return null
        val key = SnapshotOperations.canonicalKey(rule.moduleName, rule.valuePath)
        if (ledger.isPinned(key)) return null
        val current = ledger.target.getFloat(rule.moduleName, rule.valuePath) ?: return null
        if (current <= stepTarget + SnapshotOperations.FLOAT_EPSILON) return null
        if (!ledger.target.setFloat(rule.moduleName, rule.valuePath, stepTarget)) return null

        val actualApplied = ledger.target.getFloat(rule.moduleName, rule.valuePath) ?: stepTarget
        ledger.recordChange(
            key = key,
            moduleName = rule.moduleName,
            path = rule.valuePath,
            original = SnapshotValue.FloatVal(current),
            applied = SnapshotValue.FloatVal(actualApplied),
            reason = "Watchdog step-down (${profile.displayName})",
            steppedDownProfile = profile
        )
        return "${rule.moduleName}.${rule.valuePath}: $current -> $actualApplied"
    }
}

/**
 * Snapshot-backed, reversible Active Adaptation engine.
 *
 * Strictly opt-in (`adaptEnabled` defaults to `false`). Records every original setting before
 * modifying it, preserves manual user edits as `userPinned`, and cleanly restores all non-pinned
 * values on disable, profile change, disconnect, or `SelfDestruct`.
 */
class AntiCheatAdapter(
    target: AdaptationTarget = LiveModuleAdaptationTarget
) {

    private val lock = Any()
    private val ledger = AdaptationLedger(target)
    private val applier = AdaptationRuleApplier(ledger)
    private val stepDown = AdaptationStepDown(ledger)

    @Volatile
    private var enabledFlag: Boolean = false

    var adaptEnabled: Boolean
        get() = enabledFlag
        set(value) {
            synchronized(lock) {
                if (enabledFlag == value) return
                enabledFlag = value
                if (!value) {
                    ledger.restoreAll(clearUserPins = true)
                }
            }
        }

    private var currentProfile: AntiCheatProfile = AntiCheatProfile.UNKNOWN
    private var currentStrictness: AdaptStrictness = AdaptStrictness.BALANCED

    /**
     * Applies [AntiCheatProfileRules] for [profile] and [strictness] when [adaptEnabled] is `true`.
     * No-op when [adaptEnabled] is `false`.
     */
    fun apply(profile: AntiCheatProfile, strictness: AdaptStrictness) {
        synchronized(lock) {
            currentProfile = profile
            currentStrictness = strictness
            if (!enabledFlag) return

            ledger.syncManualEdits()
            val plan = AntiCheatProfileRules.planFor(profile, strictness)
            ledger.restoreObsoleteKeys(applier.computeDesiredKeys(plan))

            if (strictness == AdaptStrictness.CONSERVATIVE) {
                applier.applyConservativeDisables(plan)
            }
            applier.applyModuleRules(plan, filterModule = null)
            applier.applyRotationRules(plan)
        }
    }

    /**
     * Immediately adapts [moduleName] when it is enabled while Active Adapt is ON.
     */
    fun onModuleEnabled(moduleName: String) {
        synchronized(lock) {
            if (!enabledFlag || ledger.restoring || ledger.isExempt(moduleName)) return
            ledger.syncManualEdits()

            val plan = AntiCheatProfileRules.planFor(currentProfile, currentStrictness)
            val enabledKey = SnapshotOperations.canonicalKey(moduleName, "Enabled")
            val normalizedEnabled = SnapshotOperations.normalizeKey(enabledKey)
            val wasDisabledByAdapt = ledger.snapshots.values.any {
                SnapshotOperations.normalizeKey(it.key) == normalizedEnabled
            }
            val isConservativeDisableTarget = currentStrictness == AdaptStrictness.CONSERVATIVE &&
                plan.disableOnConservative.any { it.equals(moduleName, ignoreCase = true) }
            if (wasDisabledByAdapt || isConservativeDisableTarget) {
                ledger.markPinned(enabledKey)
            }

            applier.applyModuleRules(plan, filterModule = moduleName)
        }
    }

    /**
     * Steps down a flagging [moduleName] to a stricter sub-mode or tighter numeric cap when available
     * under [profile], respecting exempt modules and user pins.
     */
    fun stepDownModule(moduleName: String, profile: AntiCheatProfile): String? = synchronized(lock) {
        if (!enabledFlag || ledger.isExempt(moduleName) || !ledger.target.isModuleEnabled(moduleName)) {
            return@synchronized null
        }
        ledger.syncManualEdits()
        stepDown.stepDown(moduleName, AntiCheatProfileRules.planFor(profile, currentStrictness))
    }

    /**
     * Marks a snapshot/setting [key] as user-pinned so Active Adapt will neither overwrite nor restore it.
     */
    fun markUserPinned(key: String) {
        synchronized(lock) {
            ledger.markPinned(key)
        }
    }

    /**
     * Updates the exempt module set and immediately restores any active non-pinned snapshots for
     * newly exempted modules.
     */
    fun setExemptModules(modules: Set<String>) {
        synchronized(lock) {
            ledger.exemptModules = modules.map { it.lowercase(Locale.ROOT) }.toSet()
            ledger.syncManualEdits()
            ledger.withRestoringGuard {
                val toRestore = ledger.snapshots.values.filter { ledger.isExempt(it.moduleName) }.map { it.key }
                toRestore.forEach(ledger::restoreSingleKey)
            }
        }
    }

    fun isExempt(moduleName: String): Boolean = synchronized(lock) { ledger.isExempt(moduleName) }

    /**
     * Restores all non-pinned snapshotted values back to their exact original pre-adaptation state.
     * Preserves user-pinned keys by default while [adaptEnabled] remains `true`.
     */
    fun restoreAll(clearUserPins: Boolean = !enabledFlag) {
        synchronized(lock) {
            ledger.restoreAll(clearUserPins = clearUserPins)
        }
    }

    /**
     * Returns the live diff list of adapted settings for ClickGUI / `.mb ac` / REST visibility.
     */
    fun activeAdaptations(): List<AdaptationRecord> = synchronized(lock) {
        ledger.syncManualEdits()
        ledger.snapshots.values.map { it.toRecord() }
    }
}
