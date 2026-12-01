/*
 * This file is part of MeteorBounce / Frankenstein.
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package net.ccbluex.liquidbounce.features.command.commands.client

import com.mojang.brigadier.CommandDispatcher
import net.ccbluex.liquidbounce.features.command.CommandRegistrar
import net.ccbluex.liquidbounce.features.command.arguments.ClientStringArgumentType
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.features.command.brigadier.register
import net.ccbluex.liquidbounce.features.command.brigadier.suggestions
import net.ccbluex.liquidbounce.frankenstein.preset.PresetManager
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable

/**
 * CommandPreset
 *
 * Allows switching and managing cross-engine server presets in-game.
 * Syntax:
 *   .preset load <name>
 *   .preset save <name>
 *   .preset list
 */
object CommandPreset : CommandRegistrar {

    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) {
        dispatcher.register("preset", aliases = listOf("presets")) {
            literal("load") {
                argument(
                    "name",
                    ClientStringArgumentType.word(),
                    suggestions { PresetManager.getAvailablePresets() }
                ) { name ->
                    exec { ctx ->
                        val presetName = ctx.get(name)
                        if (PresetManager.applyPreset(presetName)) {
                            chat(regular("Successfully applied preset "), variable(presetName.uppercase()))
                        } else {
                            val available = PresetManager.getAvailablePresets().joinToString(", ")
                            chat(markAsError("Failed to apply preset '$presetName'. Available: $available"))
                        }
                        1
                    }
                }
            }
            literal("save") {
                argument("name", ClientStringArgumentType.word()) { name ->
                    exec { ctx ->
                        val presetName = ctx.get(name)
                        if (PresetManager.saveCurrentAsPreset(presetName)) {
                            chat(regular("Successfully saved current configuration as preset "), variable(presetName))
                        } else {
                            chat(markAsError("Failed to save preset '$presetName'."))
                        }
                        1
                    }
                }
            }
            literal("list") {
                exec {
                    val presets = PresetManager.getAvailablePresets()
                    val active = PresetManager.activePresetName ?: "None"
                    chat(regular("Available presets (${presets.size}): "), variable(presets.joinToString(", ")))
                    chat(regular("Active preset: "), variable(active))
                    1
                }
            }
        }
    }
}
