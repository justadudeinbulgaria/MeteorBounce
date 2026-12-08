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

package net.ccbluex.liquidbounce.frankenstein.smart.automation

import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * One row of the Smart tab. [kind], [risk] and [state] are the enum constant names. A [locked] row
 * cannot be switched on from the tab or by REST (see [lockedWhile]); it can still be switched off.
 */
internal data class SmartFeatureView(
    val id: String,
    val name: String,
    val kind: String,
    val risk: String,
    val situations: String,
    val enabled: Boolean,
    val state: String,
    val locked: Boolean,
)

/**
 * With the master off a switch in the tab is the module's own setting and acts at once, with no
 * Unsafe gate in front of it. So a feature that carries a risk is locked there until the master is on.
 */
internal fun SmartFeature.lockedWhile(masterOn: Boolean): Boolean = !masterOn && risk.unsafe

/**
 * [at] is when the entry was created. [lastAt] is its latest coalesced repeat in steps of
 * [LAST_AT_STEP_MS] (see [shownLastAt]), so an entry that repeats every tick changes the view once
 * per step and not on every repeat. The tab sorts and labels by [lastAt], as the HUD card does.
 */
internal data class SmartActionView(
    val seq: Long,
    val feature: String,
    val text: String,
    val at: Long,
    val lastAt: Long,
)

private const val LAST_AT_STEP_MS = 10_000L

/** [lastAt] rounded down to a step, but never before the entry was created. */
internal fun shownLastAt(at: Long, lastAt: Long): Long = maxOf(at, lastAt - lastAt % LAST_AT_STEP_MS)

/**
 * Everything the Smart tab, the HUD card and REST show. The field names are the JSON contract.
 * [activity] and [danger] are the enum constant names; [pauseKey] is empty when no key is bound.
 */
internal data class SmartAutomationView(
    val master: Boolean,
    val allowUnsafe: Boolean,
    val paused: Boolean,
    val showActions: Boolean,
    val pauseKey: String,
    val activity: String,
    val danger: String,
    val features: List<SmartFeatureView>,
    val heldBack: List<String>,
    val actions: List<SmartActionView>,
)

/** The parts of the view that come from neither the gate nor the feed. */
internal data class ViewExtras(val showActions: Boolean, val pauseKey: String, val heldBack: List<String>)

/** [switchOn] is each feature's own switch; it is shown as it is even while the master is off. */
internal fun buildView(
    snapshot: SmartSnapshot,
    switchOn: (SmartFeature) -> Boolean,
    extras: ViewExtras,
    actions: List<SmartAction>,
): SmartAutomationView = SmartAutomationView(
    master = snapshot.master,
    allowUnsafe = snapshot.allowUnsafe,
    paused = snapshot.paused,
    showActions = extras.showActions,
    pauseKey = extras.pauseKey,
    activity = snapshot.activity.name,
    danger = snapshot.danger.name,
    features = SmartFeature.entries.map { feature ->
        val on = switchOn(feature)
        SmartFeatureView(
            id = feature.id,
            name = feature.displayName,
            kind = feature.kind.name,
            risk = feature.risk.name,
            situations = feature.situation.label,
            enabled = on,
            state = snapshot.stateOf(feature, on).name,
            locked = feature.lockedWhile(snapshot.master),
        )
    },
    heldBack = extras.heldBack,
    actions = actions.map { SmartActionView(it.seq, it.feature, it.text, it.at, shownLastAt(it.at, it.lastAt)) },
)

/** Converts [SmartAutomationView] into a plain map for MCP telemetry tools. */
internal fun SmartAutomationView.toSummaryMap(): Map<String, Any?> = mapOf(
    "master" to master,
    "allowUnsafe" to allowUnsafe,
    "paused" to paused,
    "showActions" to showActions,
    "pauseKey" to pauseKey,
    "activity" to activity,
    "danger" to danger,
    "heldBack" to heldBack,
    "features" to features.map { f ->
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
    "actions" to actions.map { a ->
        mapOf(
            "seq" to a.seq,
            "feature" to a.feature,
            "text" to a.text,
            "at" to a.at,
            "lastAt" to a.lastAt,
        )
    },
)

/**
 * Body of PUT /api/v1/client/smart/automation, read by [smartUpdateFrom]; absent fields are left
 * alone. A feature whose value is JSON null is a null in [features], which refuses the update.
 */
internal data class SmartUpdate(
    val master: Boolean? = null,
    val allowUnsafe: Boolean? = null,
    val showActions: Boolean? = null,
    val paused: Boolean? = null,
    val features: Map<String, Boolean?>? = null,
) {

    /** Feature ids the registry does not know, in the order given. */
    fun unknownFeatures(): List<String> = features.orEmpty().keys.filter { SmartFeature.byId(it) == null }

    /** Feature ids given without a true or false. */
    fun valuelessFeatures(): List<String> = features.orEmpty().filterValues { it == null }.keys.toList()

    /**
     * Ids of the features this update would switch on although they are locked: the master, as this
     * update leaves it ([masterOn] is its value before), is off, the feature carries a risk and
     * [switchOn] says it is off now. Switching one off, or naming one that is on already, locks nothing.
     */
    fun lockedFeatures(masterOn: Boolean, switchOn: (SmartFeature) -> Boolean): List<String> {
        val masterAfter = master ?: masterOn
        return features.orEmpty().filter { (id, on) ->
            val feature = SmartFeature.byId(id)
            on == true && feature != null && feature.lockedWhile(masterAfter) && !switchOn(feature)
        }.keys.toList()
    }

    /** Why the whole update is refused in this state, or null when it can be applied. */
    fun refusal(masterOn: Boolean, switchOn: (SmartFeature) -> Boolean): String? {
        rejection()?.let { return it }
        val locked = lockedFeatures(masterOn, switchOn)
        if (locked.isEmpty()) return null
        return "Smart Automation is off: turn the master on to switch on ${locked.joinToString(", ")}"
    }

    /** Why the body is refused whatever the state, or null. [refusal] adds what depends on the state. */
    fun rejection(): String? {
        val unknown = unknownFeatures()
        val valueless = valuelessFeatures()
        return when {
            unknown.isNotEmpty() -> "Unknown smart feature: ${unknown.joinToString(", ")}"
            valueless.isNotEmpty() -> "Smart feature needs true or false: ${valueless.joinToString(", ")}"
            else -> null
        }
    }
}

private val UPDATE_SWITCHES = listOf("master", "allowUnsafe", "showActions", "paused")
private const val UPDATE_FEATURES = "features"

private fun JsonElement?.isAbsent() = this == null || isJsonNull

private fun JsonElement?.isTrueOrFalse() = this != null && isJsonPrimitive && asJsonPrimitive.isBoolean

private fun JsonObject.switch(name: String): Boolean? = get(name)?.takeIf { it.isTrueOrFalse() }?.asBoolean

/**
 * Names of the values in a PUT body that are neither true, false nor JSON null, in the order the
 * update reads them. A feature is named as `features.<id>`. Gson's own Boolean reading turns any
 * string but "true" into false, so the body is checked here before anything is applied.
 */
internal fun nonBooleanFields(body: JsonObject): List<String> {
    val wrong = UPDATE_SWITCHES.filterTo(mutableListOf()) { !body[it].isAbsent() && !body[it].isTrueOrFalse() }
    val features = body[UPDATE_FEATURES]
    when {
        features.isAbsent() -> Unit
        features is JsonObject -> features.entrySet()
            .filter { !it.value.isAbsent() && !it.value.isTrueOrFalse() }
            .mapTo(wrong) { "$UPDATE_FEATURES.${it.key}" }
        else -> wrong += UPDATE_FEATURES
    }
    return wrong
}

/**
 * The update a PUT body asks for, or null when [nonBooleanFields] names something. A JSON null
 * switch counts as absent; a JSON null feature is kept as null for [SmartUpdate.rejection] to name.
 */
internal fun smartUpdateFrom(body: JsonObject): SmartUpdate? {
    if (nonBooleanFields(body).isNotEmpty()) return null
    return SmartUpdate(
        master = body.switch("master"),
        allowUnsafe = body.switch("allowUnsafe"),
        showActions = body.switch("showActions"),
        paused = body.switch("paused"),
        features = (body[UPDATE_FEATURES] as? JsonObject)?.entrySet()
            ?.associate { it.key to it.value.takeIf { v -> v.isTrueOrFalse() }?.asBoolean },
    )
}

/**
 * Lets a value through when it differs from the last one sent and at least [intervalMs] have passed
 * since that send. The first offer always goes through. A change that comes too early is not lost
 * as long as the caller keeps offering the current value.
 */
internal class ChangeThrottle<T>(private val intervalMs: Long = 250L) {

    private var sentOnce = false
    private var lastSent: T? = null
    private var lastSentAt = 0L

    fun offer(value: T, now: Long): Boolean {
        if (sentOnce && (value == lastSent || now - lastSentAt < intervalMs)) return false
        sentOnce = true
        lastSent = value
        lastSentAt = now
        return true
    }
}
