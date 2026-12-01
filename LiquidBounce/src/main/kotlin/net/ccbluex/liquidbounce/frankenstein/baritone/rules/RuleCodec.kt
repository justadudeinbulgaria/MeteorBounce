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
package net.ccbluex.liquidbounce.frankenstein.baritone.rules

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.TypeAdapter
import com.google.gson.TypeAdapterFactory
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter

/**
 * Saves and loads [RulesState] as JSON (config, import/export). Conditions and actions carry a
 * `"type"` field; anything unknown or incomplete is refused with a readable reason.
 */
object RuleCodec {

    private val CONDITIONS: Map<String, Class<out Condition>> = listOf(
        Condition.All::class.java, Condition.AnyOf::class.java, Condition.Not::class.java,
        Condition.For::class.java, Condition.Times::class.java, Condition.HealthAtMost::class.java,
        Condition.FoodAtMost::class.java, Condition.HealthFallingFaster::class.java, Condition.HitWithin::class.java,
        Condition.PlayerWithin::class.java, Condition.MobsWithin::class.java, Condition.DeathPredicted::class.java,
        Condition.Away::class.java, Condition.TotemsLeft::class.java, Condition.InCombat::class.java,
        Condition.OnFire::class.java, Condition.InLava::class.java, Condition.Falling::class.java,
        Condition.FreeSlots::class.java, Condition.ToolBelow::class.java, Condition.ArmourBelow::class.java,
        Condition.NearZone::class.java, Condition.NoProgress::class.java, Condition.TaskLonger::class.java,
        Condition.InDimension::class.java, Condition.HeightBelow::class.java, Condition.HeightAbove::class.java,
    ).associateBy { typeName(it) }

    private val ACTIONS: Map<String, Class<out Action>> = listOf(
        Action.Leave::class.java, Action.Pause::class.java, Action.StopTask::class.java, Action.Notify::class.java,
        Action.RunCommand::class.java, Action.SwitchProfile::class.java, Action.ToggleModule::class.java,
        Action.MarkZone::class.java,
    ).associateBy { typeName(it) }

    /** The instance of a Kotlin `object` (its static INSTANCE field), or null for a class */
    @Suppress("UNCHECKED_CAST")
    private fun <T> singleton(type: Class<out T>): T? =
        runCatching { type.getField("INSTANCE").get(null) as T }.getOrNull()

    /** `HealthAtMost` → `healthAtMost` */
    private fun typeName(type: Class<*>) = type.simpleName.replaceFirstChar { it.lowercase() }

    /**
     * Writes `"type"` plus the concrete class's fields, read back by `"type"`. Uses Gson's delegate
     * adapter for the concrete class, so nested conditions come back through this factory.
     */
    private class Polymorphic<T : Any>(
        private val base: Class<T>,
        private val types: Map<String, Class<out T>>,
        private val what: String,
    ) : TypeAdapterFactory {

        @Suppress("UNCHECKED_CAST")
        override fun <R : Any?> create(gson: Gson, type: TypeToken<R>): TypeAdapter<R>? {
            if (!base.isAssignableFrom(type.rawType)) return null
            val factory = this
            val elements = gson.getAdapter(JsonElement::class.java)
            return object : TypeAdapter<T>() {
                override fun write(out: JsonWriter, value: T?) {
                    if (value == null) {
                        out.nullValue()
                        return
                    }
                    val obj = JsonObject().apply { addProperty("type", typeName(value.javaClass)) }
                    if (singleton(value.javaClass) == null) {
                        val delegate = gson.getDelegateAdapter(factory, TypeToken.get(value.javaClass)) as TypeAdapter<T>
                        delegate.toJsonTree(value).asJsonObject.entrySet().forEach { (k, v) -> obj.add(k, v) }
                    }
                    elements.write(out, obj)
                }

                override fun read(input: JsonReader): T? {
                    val tree = elements.read(input)
                    if (tree == null || tree.isJsonNull) return null
                    val obj = tree.asJsonObject
                    val name = obj.get("type")?.asString ?: throw JsonParseException("$what without a type")
                    val concrete = types[name] ?: throw JsonParseException("Unknown $what type '$name'")
                    singleton(concrete)?.let { return it }
                    return gson.getDelegateAdapter(factory, TypeToken.get(concrete)).fromJsonTree(obj)
                }
            } as TypeAdapter<R>
        }
    }

    /** Also used by the REST routes for views that contain rule types */
    val gson: Gson = GsonBuilder()
        .registerTypeAdapterFactory(Polymorphic(Condition::class.java, CONDITIONS, "condition"))
        .registerTypeAdapterFactory(Polymorphic(Action::class.java, ACTIONS, "action"))
        .create()

    fun encode(state: RulesState): String = gson.toJson(state)

    fun decode(json: String): Result<RulesState> = runCatching {
        val state = gson.fromJson(json, RulesState::class.java) ?: throw JsonParseException("Empty rules")
        validate(state)
        state
    }

    /** Gson leaves missing fields null even in non-null Kotlin types: check every one */
    private fun validate(state: RulesState) {
        need(state.profiles, "profiles")
        need(state.active, "active profile")
        need(state.perDimension, "per-dimension profiles")
        need(state.dismissed, "dismissed zones")
        need(state.leaveLog, "leave log")
        for (profile in state.profiles) {
            need(profile.name, "profile name")
            val rules = need(profile.rules, "rules of ${profile.name}")
            need(rules.zones, "zones").forEach { zone ->
                need(zone.id, "zone id")
                need(zone.name, "zone name")
                need(zone.dimension, "zone dimension")
                need(zone.shape, "zone shape")
                need(zone.mode, "zone mode")
                need(zone.source, "zone source")
            }
            val blocks = need(rules.blocks, "block rules")
            need(blocks.neverBreak, "never-break blocks")
            need(blocks.neverBuildWith, "never-build-with blocks")
            need(blocks.keepAway, "keep-away blocks").forEach { need(it.block, "keep-away block") }
            need(rules.players, "player avoidance")
            need(rules.mobs, "mob avoidance")
            need(rules.triggers, "triggers").forEach { trigger ->
                need(trigger.name, "trigger name")
                validate(need(trigger.condition, "condition of ${trigger.name}"))
                need(trigger.actions, "actions of ${trigger.name}").forEach { action ->
                    need(action, "action of ${trigger.name}")
                    if (action is Action.RunCommand) need(action.command, "command")
                    if (action is Action.SwitchProfile) need(action.profile, "profile")
                    if (action is Action.ToggleModule) need(action.module, "module")
                }
            }
        }
    }

    private fun validate(condition: Condition) {
        when (condition) {
            is Condition.All -> need(condition.conditions, "group").forEach(::validate)
            is Condition.AnyOf -> need(condition.conditions, "group").forEach(::validate)
            is Condition.Not -> validate(need(condition.condition, "negated condition"))
            is Condition.For -> validate(need(condition.condition, "timed condition"))
            is Condition.Times -> validate(need(condition.condition, "counted condition"))
            is Condition.NearZone -> need(condition.minSeverity, "severity")
            is Condition.InDimension -> need(condition.dimension, "dimension")
            else -> Unit
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> need(value: T?, what: String): T =
        (value as Any?)?.let { it as T } ?: throw JsonParseException("Missing $what")
}
