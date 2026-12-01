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

import com.mojang.brigadier.arguments.DoubleArgumentType
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import net.ccbluex.liquidbounce.features.command.CommandException
import net.ccbluex.liquidbounce.features.command.arguments.ClientStringArgumentType
import net.ccbluex.liquidbounce.features.command.brigadier.CmdLiteralScope
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.features.command.brigadier.suggestions
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.EvaluationService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Evaluation
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RuleEngine
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesApi
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.RulesService
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.Severity
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ZoneMode
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable

/**
 * `.b profile`, `.b safemode`, `.b zone`, `.b evaluate` and `.b rules test`: the rule system from
 * chat. The Baritone screen's Rules area does the same through the REST routes.
 */
internal object CommandBaritoneRules {

    private const val DEFAULT_ZONE_RADIUS = 16
    private const val MAX_ZONE_RADIUS = 1024

    fun register(scope: CmdLiteralScope) = with(scope) {
        profileCommand()
        literal("safemode") {
            literal("on") { exec { setSafeMode(true); 1 } }
            literal("off") { exec { setSafeMode(false); 1 } }
            exec { chat(regular("Safe mode is "), variable(if (ModuleBaritone.safeMode) "on" else "off")); 1 }
        }
        zoneCommand()
        literal("evaluate") {
            optional("radius", IntegerArgumentType.integer(8, 256)) { radius ->
                exec { ctx -> evaluate(ctx.get(radius)); 1 }
            }
        }
        literal("rules") {
            literal("test") { exec { testRules(); 1 } }
        }
    }

    private fun CmdLiteralScope.profileCommand() {
        literal("profile") {
            optional("name", StringArgumentType.greedyString(), suggests = suggestions { RulesService.state.profiles.map { it.name } }) { name ->
                exec { ctx -> profile(ctx.get(name)); 1 }
            }
        }
    }

    private fun CmdLiteralScope.zoneCommand() {
        literal("zone") {
            literal("add") {
                argument("name", ClientStringArgumentType.word()) { name ->
                    optional("radius", IntegerArgumentType.integer(1, MAX_ZONE_RADIUS)) { radius ->
                        optional("mode", ClientStringArgumentType.word(), suggests = suggestions { listOf("avoid", "forbid") }) { mode ->
                            optional("cost", DoubleArgumentType.doubleArg(1.0)) { cost ->
                                exec { ctx -> addZone(ctx.get(name), ctx.get(radius), ctx.get(mode), ctx.get(cost)); 1 }
                            }
                        }
                    }
                }
            }
            literal("remove") {
                argument("name", ClientStringArgumentType.word(), suggestions { zoneNames }) { name ->
                    exec { ctx -> removeZone(ctx.get(name)); 1 }
                }
            }
        }
    }

    private fun fail(message: String): Nothing = throw CommandException(markAsError(message))

    private fun profile(name: String?) {
        val state = RulesService.state
        if (name == null) {
            chat(regular("Profile: "), variable(RulesService.activeProfile.name), regular(" (${state.profiles.joinToString { it.name }})"))
            return
        }
        val next = RulesApi.withActive(state, name.trim()).getOrElse { fail(it.message ?: "No such profile") }
        RulesService.update(next)
        chat(regular("Baritone rules profile: "), variable(next.active))
    }

    private fun setSafeMode(on: Boolean) {
        ModuleBaritone.safeMode = on
        chat(regular("Safe mode "), variable(if (on) "on" else "off"),
            regular(if (on) ": danger leaves the server" else ": danger only warns"))
    }

    private fun addZone(name: String, radius: Int?, mode: String?, cost: Double?) {
        val player = mc.player ?: fail("Join a world first")
        val zoneMode = when (mode?.lowercase()) {
            null, "avoid" -> ZoneMode.AVOID
            "forbid" -> ZoneMode.FORBID
            else -> fail("Mode is avoid <cost> or forbid, not '$mode'")
        }
        if (zoneMode == ZoneMode.FORBID && cost != null) fail("A forbidden zone has no cost; use avoid <cost>")
        val zoneCost = if (zoneMode == ZoneMode.FORBID) Severity.HIGH.cost else cost ?: Severity.MEDIUM.cost
        val pos = player.blockPosition()
        val size = radius ?: DEFAULT_ZONE_RADIUS
        val zone = RulesApi.zoneAt(name, RulesService.dimension, pos.x, pos.y, pos.z, size, zoneMode, zoneCost)
        RulesService.update(RulesApi.withZone(RulesService.state, zone, RulesService.dimension))
        val what = if (zoneMode == ZoneMode.FORBID) "forbidden" else "avoided (cost ×${zoneCost.toInt()})"
        chat(regular("Zone "), variable(name), regular(" added: $size blocks around ${pos.x}, ${pos.y}, ${pos.z}, $what"))
    }

    private fun removeZone(name: String) {
        val next = RulesApi.withoutZone(RulesService.state, name, RulesService.dimension)
            ?: fail("No zone named '$name' in ${RulesService.activeProfile.name}; zones: ${zoneNames.joinToString().ifEmpty { "none" }}")
        RulesService.update(next)
        chat(regular("Zone "), variable(name), regular(" removed"))
    }

    private val zoneNames: List<String> get() = RulesService.activeProfile.rules.zones.map { it.name }

    private fun evaluate(radius: Int?) {
        if (mc.player == null) fail("Join a world first")
        EvaluationService.requestNow(radius) { printEvaluation(it) }
        chat(regular("Evaluating the area within "), variable("${radius ?: RulesService.planning().evaluationRadius}"), regular(" blocks…"))
    }

    private fun printEvaluation(evaluation: Evaluation) {
        chat(regular("Safety rating "), variable("${evaluation.rating}/100"), regular(", ${evaluation.zones.size} zones"))
        for (found in evaluation.zones.sortedByDescending { it.zone.severity?.ordinal ?: 0 }.take(MAX_LISTED)) {
            chat(regular("  ${found.zone.severity?.name?.lowercase() ?: "zone"}: "), variable(found.kind.label), regular(" — ${found.reason}"))
        }
    }

    private const val MAX_LISTED = 8

    private fun testRules() {
        val fired = RuleEngine.test()
        if (fired.isEmpty()) {
            chat(regular("No trigger of ${RulesService.activeProfile.name} would fire now"))
            return
        }
        for (f in fired) {
            chat(variable(f.trigger), regular(" would fire: ${f.why} → ${f.actions.joinToString { it.javaClass.simpleName }}"))
        }
    }
}
