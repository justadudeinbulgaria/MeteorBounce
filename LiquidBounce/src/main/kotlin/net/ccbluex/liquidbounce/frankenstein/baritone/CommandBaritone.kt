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

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import com.mojang.brigadier.suggestion.SuggestionProvider
import net.ccbluex.liquidbounce.features.command.CommandException
import net.ccbluex.liquidbounce.features.command.CommandRegistrar
import net.ccbluex.liquidbounce.features.command.arguments.ClientStringArgumentType
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.CmdLiteralScope
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.features.command.brigadier.onlinePlayers
import net.ccbluex.liquidbounce.features.command.brigadier.register
import net.ccbluex.liquidbounce.features.command.brigadier.suggestions
import net.ccbluex.liquidbounce.frankenstein.boat.BoatPilot
import net.ccbluex.liquidbounce.frankenstein.tungsten.AutomationRenderThrottle
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenNative
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.markAsError
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.minecraft.core.registries.BuiltInRegistries
import java.nio.file.Path

/**
 * `.baritone` / `.b`: drive Baritone from chat. The task queue, the bridge API and the Baritone
 * screen run the same subcommands.
 */
@Suppress("TooManyFunctions")
object CommandBaritone : CommandRegistrar {

    /**
     * Owner recorded for tasks started while this is set: "queue" while the queue runs a task,
     * "screen" for the Baritone screen. Otherwise tasks belong to "user".
     */
    val ownerOverride: ThreadLocal<String?> = ThreadLocal()

    private val owner: String
        get() = ownerOverride.get() ?: BaritoneService.OWNER_USER

    /** Block ids for `mine`, completing the last entry of a comma-separated list. */
    private val blockSuggestions = SuggestionProvider<ClientCommandSource> { _, builder ->
        val remaining = builder.remaining.lowercase()
        val split = remaining.lastIndexOf(',') + 1
        val prefix = remaining.substring(0, split)
        val partial = remaining.substring(split)
        BuiltInRegistries.BLOCK.keySet().asSequence()
            .map { if (it.namespace == "minecraft") it.path else it.toString() }
            .filter { it.startsWith(partial) }
            .sorted()
            .forEach { builder.suggest(prefix + it) }
        builder.buildFuture()
    }

    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) {
        dispatcher.register("baritone", aliases = listOf("b")) {
            gotoCommand()
            smartCommand()
            elytraCommand()
            boatCommand()
            tungstenCommand()
            taskCommands()
            controlCommands()
            queueCommand()
            setCommand()
            CommandBaritoneRules.register(this)
        }
    }

    private fun CmdLiteralScope.tungstenCommand() {
        literal("tungsten") {
            exec { printTungstenStatus(); 1 }
            literal("status") {
                exec { printTungstenStatus(); 1 }
            }
            literal("on") {
                exec {
                    ModuleBaritone.TungstenSettings.enabled = true
                    chat(regular("Tungsten physics engine: "), variable("on"))
                    1
                }
            }
            literal("off") {
                exec {
                    ModuleBaritone.TungstenSettings.enabled = false
                    TungstenEngine.stopStandalone()
                    chat(regular("Tungsten physics engine: "), variable("off"))
                    1
                }
            }
            literal("boost") {
                exec {
                    val next = !ModuleBaritone.ComputeBoostSettings.throttleRenderForSpeed
                    ModuleBaritone.ComputeBoostSettings.throttleRenderForSpeed = next
                    chat(regular("Automation Compute Boost (render throttle): "), variable(if (next) "on" else "off"))
                    1
                }
                literal("on") {
                    exec {
                        ModuleBaritone.ComputeBoostSettings.throttleRenderForSpeed = true
                        chat(regular("Automation Compute Boost (render throttle): "), variable("on"))
                        1
                    }
                }
                literal("off") {
                    exec {
                        ModuleBaritone.ComputeBoostSettings.throttleRenderForSpeed = false
                        chat(regular("Automation Compute Boost (render throttle): "), variable("off"))
                        1
                    }
                }
            }
        }
    }

    private fun printTungstenStatus() {
        val tel = TungstenEngine.nativeTelemetry()
        val boost = ModuleBaritone.ComputeBoostSettings.throttleRenderForSpeed
        val banner = AutomationRenderThrottle.isThrottlingActive
        chat(
            regular("Tungsten: enabled="),
            variable("${ModuleBaritone.TungstenSettings.enabled}"),
            regular(", native="),
            variable("${TungstenNative.isAvailable}"),
            regular(", metal4="),
            variable("${tel.metalAvailable}"),
            regular(", mode="),
            variable(TungstenEngine.activeModeLabel()),
            regular(", sim="),
            variable("${TungstenEngine.simulatedTicksPerSecond} ticks/s (${TungstenEngine.rolloutsPerSecond} rollouts/s)"),
            regular(", boost="),
            variable(if (boost) if (banner) "ACTIVE (30 FPS)" else "READY" else "OFF (WARN)"),
        )
    }

    private fun CmdLiteralScope.boatCommand() {
        literal("boat") {
            literal("on") {
                exec {
                    ModuleBaritone.BoatPilotSettings.enabled = true
                    chat(regular("BoatPilot enabled"))
                    1
                }
            }
            literal("off") {
                exec {
                    ModuleBaritone.BoatPilotSettings.enabled = false
                    BoatPilot.stop()
                    chat(regular("BoatPilot disabled"))
                    1
                }
            }
            boatRacecarCommand()
            literal("status") {
                exec { printBoatStatus(); 1 }
            }
            literal("sim") {
                optional("ticks", IntegerArgumentType.integer(1, 200), 40) { ticksArg ->
                    exec { ctx -> printBoatSim(ctx.get(ticksArg)); 1 }
                }
            }
            literal("preset") {
                argument(
                    "mode",
                    ClientStringArgumentType.word(),
                    suggestions { listOf("default", "safe", "tokyo", "racecar") }
                ) { modeArg ->
                    exec { ctx -> applyBoatPreset(ctx.get(modeArg)); 1 }
                }
            }
        }
    }

    private fun CmdLiteralScope.boatRacecarCommand() {
        literal("racecar") {
            exec {
                val next = !ModuleBaritone.BoatPilotSettings.racecarMode
                ModuleBaritone.BoatPilotSettings.racecarMode = next
                if (next) {
                    ModuleBaritone.BoatPilotSettings.enabled = true
                    BoatPilot.clearRacecarDisengage()
                }
                chat(regular("BoatPilot racecar mode: "), variable(if (next) "on" else "off"))
                1
            }
            literal("on") {
                exec {
                    ModuleBaritone.BoatPilotSettings.enabled = true
                    ModuleBaritone.BoatPilotSettings.racecarMode = true
                    BoatPilot.clearRacecarDisengage()
                    chat(regular("BoatPilot racecar mode: "), variable("on"))
                    1
                }
            }
            literal("off") {
                exec {
                    ModuleBaritone.BoatPilotSettings.racecarMode = false
                    chat(regular("BoatPilot racecar mode: "), variable("off"))
                    1
                }
            }
        }
    }

    private fun applyBoatPreset(mode: String) {
        val cfg = ModuleBaritone.BoatPilotSettings
        when (mode.lowercase()) {
            "default" -> {
                cfg.enabled = true
                cfg.racecarMode = false
                cfg.waterTriggerBlocks = 150
                cfg.iceTriggerBlocks = 75
                cfg.detourPercent = 25
                cfg.lowerWaterSwitchBlocks = 75
                cfg.stealRadius = 50
                cfg.autoBreakCollect = true
                cfg.driftAggression = 100
            }
            "safe" -> {
                cfg.enabled = true
                cfg.racecarMode = false
                cfg.driftAggression = 60
                cfg.autoBreakCollect = true
            }
            "tokyo" -> {
                cfg.enabled = true
                cfg.racecarMode = false
                cfg.driftAggression = 135
                cfg.autoBreakCollect = true
            }
            "racecar" -> {
                cfg.enabled = true
                cfg.racecarMode = true
                cfg.driftAggression = 125
                BoatPilot.clearRacecarDisengage()
            }
            else -> fail("Unknown boat preset '$mode' (expected default, safe, tokyo, or racecar)")
        }
        chat(regular("Applied BoatPilot preset: "), variable(mode.lowercase()))
    }

    private fun printBoatStatus() {
        val s = BoatPilot.status()
        chat(
            regular("BoatPilot: enabled="),
            variable("${s["enabled"]}"),
            regular(", racecar="),
            variable("${s["racecarMode"]}"),
            regular(", phase="),
            variable("${s["phase"]}"),
            regular(", speed="),
            variable("%.1f m/s".format(s["speedBps"] as? Double ?: 0.0)),
            regular(", stopDist="),
            variable("%.1f m".format(s["stoppingDistanceBlocks"] as? Double ?: 0.0))
        )
    }

    private fun printBoatSim(ticks: Int) {
        val sim = BoatPilot.simulateCurrent(ticks) ?: fail("Join a world first")
        val endSpeed = sim.frames.lastOrNull()?.speedBps ?: 0.0
        chat(
            regular("BoatSim (${sim.frames.size}t): peak="),
            variable("%.1f m/s".format(sim.peakSpeedBps)),
            regular(", end="),
            variable("%.1f m/s".format(endSpeed)),
            regular(", dist="),
            variable("%.1f m".format(sim.totalDistance)),
            regular(", brake="),
            variable("%.1f m (${sim.stoppingTicks}t)".format(sim.stoppingDistanceBlocks))
        )
    }

    private fun CmdLiteralScope.gotoCommand() {
        literal("goto") {
            literal("waypoint") {
                argument(
                    "name", ClientStringArgumentType.string(),
                    suggestions { BaritoneService.waypoints().map { it.first } }
                ) { name ->
                    exec { ctx -> gotoWaypoint(ctx.get(name)); 1 }
                }
            }
            argument("a", ClientStringArgumentType.word()) { a ->
                argument("b", ClientStringArgumentType.word()) { b ->
                    optional("c", ClientStringArgumentType.word()) { c ->
                        exec { ctx -> goto(ctx.get(a), ctx.get(b), ctx.get(c)); 1 }
                    }
                }
            }
        }
    }

    private fun CmdLiteralScope.smartCommand() {
        literal("smart") {
            literal("waypoint") {
                argument(
                    "name", ClientStringArgumentType.string(),
                    suggestions { BaritoneService.waypoints().map { it.first } }
                ) { name ->
                    exec { ctx -> smartWaypoint(ctx.get(name)); 1 }
                }
            }
            argument("a", ClientStringArgumentType.word()) { a ->
                argument("b", ClientStringArgumentType.word()) { b ->
                    optional("c", ClientStringArgumentType.word()) { c ->
                        exec { ctx -> smart(ctx.get(a), ctx.get(b), ctx.get(c)); 1 }
                    }
                }
            }
        }
    }

    private fun CmdLiteralScope.elytraCommand() {
        literal("elytra") {
            argument("x", ClientStringArgumentType.word()) { x ->
                argument("z", ClientStringArgumentType.word()) { z ->
                    exec { ctx -> elytra(ctx.get(x), ctx.get(z)); 1 }
                }
            }
        }
    }

    private fun CmdLiteralScope.taskCommands() {
        literal("mine") {
            argument("blocks", ClientStringArgumentType.word(), blockSuggestions) { blocks ->
                optional("count", IntegerArgumentType.integer(0), 0) { count ->
                    exec { ctx ->
                        val names = ctx.get(blocks).split(',').map(String::trim).filter(String::isNotEmpty)
                        require(BaritoneService.mine(names, ctx.get(count), owner))
                        1
                    }
                }
            }
        }
        literal("follow") {
            argument("player", ClientStringArgumentType.word(), onlinePlayers()) { player ->
                exec { ctx -> require(BaritoneService.follow(ctx.get(player), owner)); 1 }
            }
        }
        literal("explore") {
            exec { require(BaritoneService.explore(owner)); 1 }
        }
        literal("farm") {
            optional("range", IntegerArgumentType.integer(0), 0) { range ->
                exec { ctx -> require(BaritoneService.farm(ctx.get(range), owner)); 1 }
            }
        }
        literal("build") {
            argument("schematic", ClientStringArgumentType.string(), suggestions { schematicFiles() }) { file ->
                exec { ctx -> build(ctx.get(file)); 1 }
            }
        }
    }

    private fun CmdLiteralScope.controlCommands() {
        literal("stop") {
            exec {
                BaritoneService.queue.stop()
                BaritoneService.stop(owner)
                chat(regular("Baritone stopped"))
                1
            }
        }
        literal("pause") {
            exec {
                BaritonePauseArbiter.pause(BaritoneService.OWNER_USER, "paused with .b pause")
                chat(regular("Baritone paused; "), variable(".b resume"), regular(" continues"))
                1
            }
        }
        literal("resume") {
            exec {
                BaritonePauseArbiter.resume(BaritoneService.OWNER_USER)
                chat(regular("Baritone resumed"))
                1
            }
        }
        literal("status") {
            exec { printStatus(); 1 }
        }
        literal("gui", aliases = listOf("screen")) {
            exec { CustomScreenType.BARITONE.open(); 1 }
        }
    }

    private fun CmdLiteralScope.queueCommand() {
        literal("queue") {
            literal("add") {
                argument("command", StringArgumentType.greedyString()) { command ->
                    exec { ctx ->
                        val text = ctx.get(command).trim().removePrefix(".b ").removePrefix(".baritone ")
                        BaritoneService.queue.add(BaritoneTask(text))
                        chat(regular("Queued "), variable(text), regular(" (${BaritoneService.queue.tasks.size})"))
                        1
                    }
                }
            }
            literal("list") {
                exec { printQueue(); 1 }
            }
            literal("remove") {
                argument("index", IntegerArgumentType.integer(1)) { index ->
                    exec { ctx -> BaritoneService.queue.remove(ctx.get(index) - 1); printQueue(); 1 }
                }
            }
            literal("clear") {
                exec { BaritoneService.queue.clear(); chat(regular("Queue cleared")); 1 }
            }
            literal("start") {
                exec {
                    if (!BaritoneEvents.startQueue()) fail("The queue is empty; add tasks with .b queue add <command>")
                    1
                }
            }
        }
    }

    private fun CmdLiteralScope.setCommand() {
        literal("set") {
            argument(
                "setting", ClientStringArgumentType.word(),
                suggestions { BaritoneService.settingNames() }
            ) { setting ->
                optional("value", StringArgumentType.greedyString()) { value ->
                    exec { ctx -> setOrShow(ctx.get(setting), ctx.get(value)); 1 }
                }
            }
        }
    }

    private fun require(started: Boolean) {
        if (!started) fail(BaritoneService.lastActionError ?: "Baritone could not start that")
    }

    private fun fail(message: String): Nothing = throw CommandException(markAsError(message))

    private fun goto(a: String, b: String, c: String?) {
        require(BaritoneService.goto(parseGoal(a, b, c), owner))
    }

    private fun smart(a: String, b: String, c: String?) {
        require(BaritoneService.smartTravel(parseGoal(a, b, c), owner))
    }

    private fun parseGoal(a: String, b: String, c: String?): BaritoneGoal {
        val player = mc.player ?: fail("Join a world first")
        return try {
            if (c == null) {
                BaritoneGoal.XZ(parseCoordinate(a, player.blockX), parseCoordinate(b, player.blockZ))
            } else {
                BaritoneGoal.Block(
                    parseCoordinate(a, player.blockX),
                    parseCoordinate(b, player.blockY),
                    parseCoordinate(c, player.blockZ)
                )
            }
        } catch (e: IllegalArgumentException) {
            fail(e.message ?: "Invalid coordinates")
        }
    }

    private fun elytra(xText: String, zText: String) {
        val player = mc.player ?: fail("Join a world first")
        val (x, z) = try {
            parseCoordinate(xText, player.blockX) to parseCoordinate(zText, player.blockZ)
        } catch (e: IllegalArgumentException) {
            fail(e.message ?: "Invalid coordinates")
        }
        require(BaritoneService.elytra(x, z, owner))
    }

    private fun gotoWaypoint(name: String) {
        val pos = resolveWaypoint(name)
        require(BaritoneService.goto(BaritoneGoal.Block(pos.x, pos.y, pos.z), owner))
    }

    private fun smartWaypoint(name: String) {
        val pos = resolveWaypoint(name)
        require(BaritoneService.smartTravel(BaritoneGoal.Block(pos.x, pos.y, pos.z), owner))
    }

    private fun resolveWaypoint(name: String) =
        (BaritoneService.waypoints().firstOrNull { it.first.equals(name, ignoreCase = true) }
            ?: fail("No Baritone waypoint named '$name'")).second

    private fun schematicDir(): Path = mc.gameDirectory.toPath().resolve("schematics")

    /** Schematic files in .minecraft/schematics, for `.b build` and the Build tab */
    internal fun schematicFiles(): List<String> = runCatching {
        schematicDir().toFile().list()?.sorted()?.toList()
    }.getOrNull().orEmpty()

    private fun build(file: String) {
        val path = schematicDir().resolve(file).normalize()
        if (!path.startsWith(schematicDir()) || !path.toFile().isFile) fail("No schematic '$file' in .minecraft/schematics")
        require(BaritoneService.build(path, owner))
    }

    private fun setOrShow(setting: String, value: String?) {
        if (value == null) {
            val current = BaritoneService.getSetting(setting) ?: fail("Unknown Baritone setting '$setting'")
            chat(regular("$setting = "), variable(current))
            return
        }
        BaritoneService.setSetting(setting, value)
            .onSuccess { chat(regular("Set $setting to "), variable(BaritoneService.getSetting(setting) ?: value)) }
            .onFailure { fail("Could not set $setting: ${it.message}") }
    }

    private fun printStatus() {
        val status = BaritoneService.status
        chat(regular("Baritone: "), variable(status.headline()))
        status.detail()?.let { chat(regular(it)) }
        status.owner?.let { chat(regular("Started by "), variable(it)) }
        if (BaritoneService.queue.tasks.isNotEmpty()) printQueue()
    }

    private fun printQueue() {
        val queue = BaritoneService.queue
        if (queue.tasks.isEmpty()) {
            chat(regular("The queue is empty"))
            return
        }
        queue.tasks.forEachIndexed { i, task ->
            val marker = if (i == queue.currentIndex) "▶ " else "  "
            chat(regular("$marker${i + 1}. "), variable(task.command))
        }
    }
}
