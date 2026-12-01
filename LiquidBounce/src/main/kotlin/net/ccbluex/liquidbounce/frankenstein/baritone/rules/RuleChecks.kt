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

/**
 * Numbers in rules that would break routes or triggers (a ×0 zone cancels a forbidden one, a
 * negative cost gives Baritone negative steps, "away for 0 s" is always true): refused with the
 * place and the reason, so an import or a typo never becomes a silent rule.
 */
internal object RuleChecks {

    private const val MIN_AWAY_MS = 1_000L

    fun check(profile: Profile) {
        val where = "Profile '${profile.name}'"
        val rules = profile.rules
        for (zone in rules.zones) {
            require(zone.cost.isFinite() && zone.cost >= 1.0) { "$where, zone '${zone.name}': cost must be at least 1" }
            require(zone.radius >= 0) { "$where, zone '${zone.name}': radius cannot be negative" }
        }
        for ((name, avoidance) in listOf("players" to rules.players, "mobs" to rules.mobs)) {
            require(avoidance.radius >= 0) { "$where, $name: radius cannot be negative" }
            require(avoidance.cost.isFinite() && avoidance.cost >= 1.0) { "$where, $name: cost must be at least 1" }
        }
        for (k in rules.blocks.keepAway) {
            require(k.radius >= 0 && k.cost.isFinite() && k.cost >= 1.0) { "$where, keep away from ${k.block}: radius ≥ 0 and cost ≥ 1" }
        }
        val names = HashSet<String>()
        for (trigger in rules.triggers) {
            require(names.add(trigger.name)) { "$where: trigger '${trigger.name}' is there twice" }
            require(trigger.cooldownMs >= 0) { "$where, trigger '${trigger.name}': cooldown cannot be negative" }
            checkCondition(trigger.condition) { "$where, trigger '${trigger.name}': $it" }
            checkActions(trigger.actions) { "$where, trigger '${trigger.name}': $it" }
        }
    }

    private fun checkCondition(c: Condition, fail: (String) -> String) {
        when (c) {
            is Condition.All -> c.conditions.forEach { checkCondition(it, fail) }
            is Condition.AnyOf -> c.conditions.forEach { checkCondition(it, fail) }
            is Condition.Not -> checkCondition(c.condition, fail)
            is Condition.For -> {
                require(c.ms >= 0) { fail("a duration cannot be negative") }
                checkCondition(c.condition, fail)
            }
            is Condition.Times -> {
                require(c.times >= 1 && c.withinMs > 0) { fail("happens repeatedly needs at least once within some time") }
                checkCondition(c.condition, fail)
            }
            is Condition.Away -> require(c.ms >= MIN_AWAY_MS) { fail("away needs at least 1 s") }
            is Condition.PlayerWithin -> require(c.radius >= 0 && (c.approachingForMs ?: 0) >= 0) { fail("player radius and time cannot be negative") }
            is Condition.MobsWithin -> require(c.radius >= 0 && c.count >= 1) { fail("mobs need a radius and at least one") }
            else -> Unit
        }
    }

    private fun checkActions(actions: List<Action>, fail: (String) -> String) {
        for (a in actions) {
            when (a) {
                is Action.Pause -> require(a.resumeDelayMs >= 0) { fail("pause delay cannot be negative") }
                is Action.MarkZone -> require(a.radius >= 1 && a.cost.isFinite() && a.cost >= 1.0) { fail("a marked zone needs radius ≥ 1 and cost ≥ 1") }
                else -> Unit
            }
        }
    }
}
