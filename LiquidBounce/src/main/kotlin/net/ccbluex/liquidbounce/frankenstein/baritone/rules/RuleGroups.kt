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

/** Whole parts of the rules switched on or off in the module settings */
data class RuleGroups(
    val zones: Boolean = true,
    val blockRules: Boolean = true,
    val avoidPlayers: Boolean = true,
    val avoidMobs: Boolean = true,
) {
    fun apply(rules: RuleSet): RuleSet = rules.copy(
        zones = if (zones) rules.zones else emptyList(),
        blocks = if (blockRules) rules.blocks else BlockRules(emptyList(), emptyList(), emptyList()),
        players = if (avoidPlayers) rules.players else rules.players.copy(enabled = false),
        mobs = if (avoidMobs) rules.mobs else rules.mobs.copy(enabled = false),
    )
}

/**
 * Block rules as Baritone overrides: never-break blocks join `blocksToDisallowBreaking`,
 * never-build-with blocks leave `acceptableThrowawayItems`. Ids are compared without the
 * `minecraft:` namespace and written with it. Blocks a running mine task asked for are left out
 * of never-break: asking to mine chests is asking to break them.
 */
object BlockLayer {

    private const val NAMESPACE = "minecraft:"

    fun overrides(blocks: BlockRules, mining: List<String> = emptyList()): Map<String, (String) -> String> {
        val result = LinkedHashMap<String, (String) -> String>()
        val mined = mining.map(::id).toSet()
        val neverBreak = blocks.neverBreak.map(::id).filter { it !in mined }
        val neverBuild = blocks.neverBuildWith.map(::id).toSet()
        if (neverBreak.isNotEmpty()) {
            result["blocksToDisallowBreaking"] = { base -> join((split(base) + neverBreak).distinct()) }
        }
        if (neverBuild.isNotEmpty()) {
            result["acceptableThrowawayItems"] = { base -> join(split(base).filter { it !in neverBuild }) }
        }
        return result
    }

    /** The never-break blocks a mine task for [mining] may break meanwhile (namespaced) */
    fun allowedWhileMining(blocks: BlockRules, mining: List<String>): List<String> {
        val mined = mining.map(::id).toSet()
        return blocks.neverBreak.map(::id).filter { it in mined }.distinct().map { if (':' in it) it else NAMESPACE + it }
    }

    private fun id(name: String) = name.trim().lowercase().removePrefix(NAMESPACE)

    private fun split(list: String) = list.split(',').map(::id).filter(String::isNotEmpty)

    private fun join(ids: List<String>) = ids.joinToString(",") { if (':' in it) it else NAMESPACE + it }
}
