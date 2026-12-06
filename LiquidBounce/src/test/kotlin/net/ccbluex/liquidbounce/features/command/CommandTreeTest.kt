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

package net.ccbluex.liquidbounce.features.command

import com.mojang.brigadier.CommandDispatcher
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.commands.client.CommandAltGui
import net.ccbluex.liquidbounce.features.command.commands.client.CommandAnubis
import net.ccbluex.liquidbounce.features.command.commands.client.CommandCev
import net.ccbluex.liquidbounce.features.command.commands.client.CommandCevUi
import net.ccbluex.liquidbounce.features.command.commands.client.CommandCustUi
import net.ccbluex.liquidbounce.features.command.commands.client.CommandCustUiDisable
import net.ccbluex.liquidbounce.features.command.commands.client.CommandCustUiEnable
import net.ccbluex.liquidbounce.features.command.commands.client.CommandHelp
import net.ccbluex.liquidbounce.features.command.commands.client.CommandKeyboard
import net.ccbluex.liquidbounce.features.command.commands.client.CommandMeteorBounce
import net.ccbluex.liquidbounce.features.command.commands.client.CommandOppStats
import net.ccbluex.liquidbounce.features.command.commands.client.CommandPreset
import net.ccbluex.liquidbounce.features.command.commands.client.CommandServerIntel
import net.ccbluex.liquidbounce.features.command.commands.client.CommandThunder
import net.ccbluex.liquidbounce.features.command.commands.client.CommandUiUtils
import net.ccbluex.liquidbounce.features.command.commands.client.CommandWorldMap
import net.ccbluex.liquidbounce.features.command.commands.client.CommandXpGui
import net.ccbluex.liquidbounce.frankenstein.baritone.CommandBaritone
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Builds the Brigadier tree for MeteorBounce's own commands. The command DSL validates each
 * command while building it (duplicate literals or aliases, greedy arguments that are not last,
 * conflicting executors), and a failure there would otherwise only show up as a crash when the
 * client starts.
 */
class CommandTreeTest {

    companion object {
        init {
            MinecraftBootstrap.ensureInitialized()
        }

        private val COMMANDS = listOf(
            CommandHelp, CommandMeteorBounce, CommandPreset, CommandCustUi, CommandCustUiEnable,
            CommandCustUiDisable, CommandCev, CommandThunder, CommandAnubis, CommandWorldMap, CommandOppStats,
            CommandXpGui, CommandAltGui, CommandUiUtils, CommandServerIntel, CommandKeyboard, CommandCevUi,
            CommandBaritone,
        )
    }

    @Test
    fun `every MeteorBounce command registers without clashing`() {
        val dispatcher = CommandDispatcher<ClientCommandSource>()
        COMMANDS.forEach { it.register(dispatcher) }

        val names = dispatcher.root.children.map { it.name }
        assertEquals(names.size, names.toSet().size, "duplicate root names: $names")
        for (expected in listOf(
            "help", "h", "meteorbounce", "mb", "preset", "cev", "thunder",
            "anubis", "anubisplus", "an", "worldmap", "baritone", "b",
        )) {
            check(expected in names) { "missing command '$expected'" }
        }
    }

    @Test
    fun `subcommands parse`() {
        val dispatcher = CommandDispatcher<ClientCommandSource>()
        COMMANDS.forEach { it.register(dispatcher) }

        for (input in listOf("mb perf", "mb deploy killaura", "mb multideploy killaura true", "preset load SMOOTH_STRICT",
            "cev guimode xp", "help commands 2", "help 3", "help modules auto tool", "custui toggle",
            "b goto 100 64 200", "b goto ~ ~ ~10", "b goto 100 -200", "b goto waypoint home", "b mine diamond_ore 64",
            "b mine diamond_ore,deepslate_diamond_ore", "b follow Steve", "b explore", "b farm 20", "b farm",
            "b build house.schem", "b stop", "b pause", "b resume", "b status", "baritone queue add goto 0 0",
            "b queue list", "b queue start", "b queue clear", "b queue remove 1", "b set allowBreak false",
            "b set allowBreak", "b set blocksToAvoid chest,ender_chest", "b gui", "b elytra 1000 -200", "b elytra ~500 ~",
            "b profile Mining", "b profile Anarchy travel", "b profile", "b safemode off", "b safemode on",
            "b zone add spawn 200 forbid", "b zone add trap 30 avoid 20", "b zone add here", "b zone add base 40",
            "b zone remove spawn", "b evaluate 120", "b evaluate", "b rules test",
            "anubis", "anubis status", "anubis credits", "anubisplus", "an", "an status", "an credits",
            "mb anubis", "mb anubisplus", "mb credits")) {
            val parse = dispatcher.parse(input, ClientCommandSource)
            check(parse.reader.canRead().not() && parse.exceptions.isEmpty()) { "'$input' did not parse: ${parse.exceptions}" }
        }
    }
}
