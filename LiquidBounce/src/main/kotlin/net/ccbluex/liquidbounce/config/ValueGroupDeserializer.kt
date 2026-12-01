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

package net.ccbluex.liquidbounce.config

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import net.ccbluex.liquidbounce.config.gson.fileGson
import net.ccbluex.liquidbounce.config.types.Value
import net.ccbluex.liquidbounce.config.types.group.ModeValueGroup
import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura
import net.ccbluex.liquidbounce.utils.client.clientLogger

/**
 * Applies JSON (from the config file or the user interface) to a [ValueGroup]. Separate from
 * [ConfigSystem], whose set-up needs a running game, so it can be tested on its own.
 */
internal object ValueGroupDeserializer {

    private val logger = clientLogger("ConfigSystem")

    /**
     * Deserialize a config from a [JsonElement] (a [JsonObject]). With [includeTransient], values that are
     * not saved to the config file ([Value.notPersistent]) are applied too.
     */
    fun deserializeValueGroup(valueGroup: ValueGroup, jsonElement: JsonElement, includeTransient: Boolean) {
        val jsonObject = jsonElement.asJsonObject

        // Check if the name is the same as the config name
        val name = jsonObject.getAsJsonPrimitive("name").asString
        check(name == valueGroup.name || valueGroup.aliases.contains(name)) {
            "config name does not match the name in the json object"
        }

        valueGroup.prepareDeserialize(jsonObject)

        val storedValues = jsonObject.getAsJsonArray("value")
        val valuesByName = buildMap {
            for (valueElem in storedValues) {
                val valueObj = valueElem.asJsonObject
                val valueName = valueObj["name"].asString
                this.getOrPut(valueName) { ArrayDeque(1) }.addLast(valueObj)
            }
        }

        // Migration Code for KillAura's Range Values
        if (valueGroup is ModuleKillAura) {
            valueGroup.range.migrateFromValues(valuesByName)
        }

        for (value in valueGroup.inner) {
            if (!value.isPersistent && !includeTransient) continue

            val queue = valuesByName[value.name]
                ?: value.aliases.firstNotNullOfOrNull { valuesByName[it] }
                ?: continue
            if (queue.isEmpty()) continue

            deserializeValue(value, queue.removeFirst(), includeTransient)
        }
    }

    /**
     * Deserialize a value from a json object
     */
    fun deserializeValue(value: Value<*>, jsonObject: JsonObject, includeTransient: Boolean) {
        // In the case of a config, we need to go deeper and deserialize the config itself
        if (value is ValueGroup) {
            runCatching {
                if (value is ModeValueGroup<*>) {
                    // Set current active choice
                    runCatching {
                        value.setByString(jsonObject["active"].asString)
                    }.onFailure {
                        logger.error("Unable to deserialize active choice for ${value.name}", it)
                    }

                    // Deserialize each choice
                    val choices = jsonObject["choices"].asJsonObject

                    for (choice in value.modes) {
                        runCatching {
                            val choiceElement = choices[choice.name]
                                // Alias support
                                ?: choice.aliases.firstNotNullOfOrNull { alias -> choices[alias] }
                                ?: error("Choice ${choice.name} not found")

                            deserializeValueGroup(choice, choiceElement, includeTransient)
                        }.onFailure {
                            logger.error("Unable to deserialize choice ${choice.name}", it)
                        }
                    }
                }

                // Deserialize the rest of the config
                deserializeValueGroup(value, jsonObject, includeTransient)
            }.onFailure {
                logger.error("Unable to deserialize config ${value.name}", it)
            }

            return
        }

        // Otherwise, we simply deserialize the value
        runCatching {
            value.deserializeFrom(fileGson, jsonObject["value"])
        }.onFailure {
            logger.error("Unable to deserialize value ${value.name}", it)
        }
    }
}
