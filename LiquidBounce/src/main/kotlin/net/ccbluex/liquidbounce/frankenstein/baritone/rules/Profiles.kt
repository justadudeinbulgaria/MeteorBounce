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

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Action.Leave
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Action.Notify
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Action.StopTask
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Condition.All
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Condition.AnyOf
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Condition.Not

/**
 * The built-in profiles (copyable, editable copies; the originals are never deleted). Triggers
 * follow the spec's sets; their Leave actions only leave with Safe mode on.
 */
object Profiles {

    private val COLOURS = listOf(
        "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
        "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black",
    )

    /** Storage and respawn blocks that are never worth breaking on the way */
    private val PROTECTED = listOf("minecraft:chest", "minecraft:trapped_chest", "minecraft:ender_chest",
        "minecraft:barrel", "minecraft:shulker_box", "minecraft:respawn_anchor") +
        COLOURS.map { "minecraft:${it}_shulker_box" } + COLOURS.map { "minecraft:${it}_bed" }

    private val KEEP_AWAY = listOf(
        KeepAway("minecraft:lava", 3, 6.0),
        KeepAway("minecraft:fire", 2, 3.0),
        KeepAway("minecraft:soul_fire", 2, 3.0),
        KeepAway("minecraft:magma_block", 1, 3.0),
        KeepAway("minecraft:cactus", 1, 2.0),
        KeepAway("minecraft:powder_snow", 1, 4.0),
        KeepAway("minecraft:sweet_berry_bush", 1, 2.0),
        KeepAway("minecraft:wither_rose", 1, 3.0),
    )

    private fun blocks() = BlockRules(PROTECTED, emptyList(), KEEP_AWAY)

    private fun builtIn(name: String, condition: Condition, vararg actions: Action) =
        Trigger(name, condition, actions.toList(), builtIn = true)

    private val DEATH = builtIn("Imminent death", Condition.DeathPredicted, Leave)

    /** Anarchy travel; [lowHealth] and [threatRange] move earlier in the Safe profile */
    private const val LOW_HEALTH_MARGIN = 6f

    private fun anarchyTriggers(lowHealth: Float, threatRange: Int) = listOf(
        DEATH,
        builtIn(
            "Low health under attack",
            All(listOf(Condition.HealthAtMost(lowHealth), AnyOf(listOf(Condition.HitWithin(3_000), Condition.PlayerWithin(16, 2))))),
            Leave,
        ),
        builtIn(
            "Threat closing in while away",
            All(listOf(Condition.PlayerWithin(threatRange, 2, 2_000), Condition.Away())),
            Leave,
        ),
        builtIn(
            "Threat closing in",
            All(listOf(Condition.PlayerWithin(threatRange, 2, 2_000), Not(Condition.Away()))),
            Notify, Action.MarkZone(threatRange, Severity.MEDIUM.cost, aroundThreat = true),
        ),
        // Low health too: fighting a player without totems at full health is no reason to leave
        builtIn(
            "No totems in combat",
            All(listOf(Condition.TotemsLeft(0), Condition.InCombat, Condition.HealthAtMost(lowHealth + LOW_HEALTH_MARGIN))),
            Leave,
        ),
        builtIn("Player nearby", Condition.PlayerWithin(64, 0), Notify),
        builtIn("Stuck while away", All(listOf(Condition.NoProgress(30_000), Condition.Away())), StopTask, Notify),
    )

    private fun miningTriggers(leaveHealth: Float, mobHealth: Float): List<Trigger> {
        val losingHealth = AnyOf(listOf(Condition.HealthFallingFaster(2f, 2_000), Condition.InLava))
        return listOf(
            DEATH,
            builtIn("Losing health", losingHealth, StopTask, Notify),
            builtIn("Losing health, low", All(listOf(losingHealth, Condition.HealthAtMost(leaveHealth))), Leave),
            builtIn(
                "Mobs around",
                All(listOf(Condition.For(Condition.MobsWithin(8, 4), 5_000), Condition.HealthAtMost(mobHealth))),
                Leave,
            ),
            builtIn("Inventory full", Condition.FreeSlots(0), StopTask, Notify),
            builtIn("Tool almost broken", Condition.ToolBelow(8), StopTask, Notify),
        )
    }

    val ANARCHY = Profile(
        "Anarchy travel", true,
        RuleSet(emptyList(), blocks(), EntityAvoidance(true, 24, 8.0), EntityAvoidance(true, 6, 3.0), anarchyTriggers(6f, 24)),
    )

    val MINING = Profile(
        "Mining", true,
        RuleSet(emptyList(), blocks(), EntityAvoidance(true, 16, 4.0), EntityAvoidance(true, 8, 4.0), miningTriggers(8f, 11.5f)),
    )

    /** Both sets, earlier: health ≤ 10, threats from 32 blocks */
    val SAFE = Profile(
        "Safe", true,
        RuleSet(
            emptyList(), blocks(), EntityAvoidance(true, 32, 12.0), EntityAvoidance(true, 10, 6.0),
            anarchyTriggers(10f, 32) + miningTriggers(10f, 14f).drop(1),
        ),
    )

    val OFF = Profile(
        "Off", true,
        RuleSet(
            emptyList(), BlockRules(emptyList(), emptyList(), emptyList()),
            EntityAvoidance(false, 16, 1.0), EntityAvoidance(false, 8, 1.0), emptyList(),
        ),
    )

    val builtIns = listOf(ANARCHY, MINING, SAFE, OFF)

    fun defaults() = RulesState(builtIns, ANARCHY.name, emptyMap(), emptySet(), emptyList())

    /** The profile that applies in [dimension]: its own, else the active one, else Off */
    fun activeFor(state: RulesState, dimension: String): Profile {
        val name = state.perDimension[dimension] ?: state.active
        return state.profiles.firstOrNull { it.name == name } ?: OFF
    }
}
