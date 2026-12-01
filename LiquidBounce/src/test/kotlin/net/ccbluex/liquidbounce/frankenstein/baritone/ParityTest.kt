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
package net.ccbluex.liquidbounce.frankenstein.baritone

import com.google.gson.JsonParser
import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.tree.CommandNode
import com.mojang.brigadier.tree.LiteralCommandNode
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Everything `.b` can do has a control in the Baritone screen: every subcommand (literal paths up
 * to two deep, e.g. "queue add") is listed in baritone-ui-parity.json with the `data-parity` id of
 * its control. The Playwright suite checks those ids exist in the screen.
 */
class ParityTest {

    companion object {
        init {
            MinecraftBootstrap.ensureInitialized()
        }

        const val TABLE = "/resources/liquidbounce/data/baritone-ui-parity.json"
    }

    private fun subcommands(): Set<String> {
        val dispatcher = CommandDispatcher<ClientCommandSource>()
        CommandBaritone.register(dispatcher)
        val root = dispatcher.root.getChild("baritone")
        val paths = HashSet<String>()
        fun walk(node: CommandNode<ClientCommandSource>, prefix: String, depth: Int) {
            for (child in node.children) {
                if (child !is LiteralCommandNode) continue
                val path = if (prefix.isEmpty()) child.name else "$prefix ${child.name}"
                paths += path
                if (depth < 2) walk(child, path, depth + 1)
            }
        }
        walk(root, "", 1)
        return paths
    }

    private fun table(): Map<String, String> {
        val stream = javaClass.getResourceAsStream(TABLE) ?: error("$TABLE is missing")
        val json = stream.reader().use { JsonParser.parseReader(it).asJsonObject }
        return json.entrySet().associate { (k, v) -> k to v.asString }
    }

    @Test
    fun `every subcommand has a control in the Baritone screen`() {
        val missing = subcommands() - table().keys
        assertTrue(missing.isEmpty(), "No UI control listed for: ${missing.sorted()}")
    }

    @Test
    fun `the table lists only real subcommands`() {
        val stale = table().keys - subcommands()
        assertTrue(stale.isEmpty(), "Not a subcommand any more: ${stale.sorted()}")
    }
}
