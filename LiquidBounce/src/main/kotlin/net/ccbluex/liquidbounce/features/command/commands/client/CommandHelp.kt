/*
 * This file is part of MeteorBounce / Frankenstein.
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */
package net.ccbluex.liquidbounce.features.command.commands.client

import com.mojang.brigadier.CommandDispatcher
import com.mojang.brigadier.arguments.IntegerArgumentType
import com.mojang.brigadier.arguments.StringArgumentType
import net.ccbluex.liquidbounce.features.command.CommandRegistrar
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.CmdLiteralScope
import net.ccbluex.liquidbounce.features.command.brigadier.get
import net.ccbluex.liquidbounce.features.command.brigadier.register
import net.ccbluex.liquidbounce.features.command.preset.pagedQuery
import com.mojang.brigadier.tree.LiteralCommandNode
import net.ccbluex.liquidbounce.features.command.CommandManager
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.frankenstein.preset.PresetManager
import net.ccbluex.liquidbounce.frankenstein.screens.FrankensteinGuideScreen
import net.ccbluex.liquidbounce.lang.translation
import net.ccbluex.liquidbounce.utils.client.bold
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.onClick
import net.ccbluex.liquidbounce.utils.client.onHover
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.ccbluex.liquidbounce.utils.client.withColor
import net.ccbluex.liquidbounce.utils.text.asPlainText
import net.ccbluex.liquidbounce.utils.text.asText
import net.ccbluex.liquidbounce.utils.text.buildText
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent

/**
 * Help Command
 *
 * Provides a comprehensive client help system, including:
 * - Master keybinds & engine GUIs
 * - Cross-engine module encyclopedia & usage guide
 * - Server presets
 * - Multi-deploy architecture & conflict resolution
 * - In-game guide GUI launcher
 * - Command pagination
 */
@Suppress("TooManyFunctions")
object CommandHelp : CommandRegistrar {

    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) {
        dispatcher.register("help", aliases = listOf("h", "guide")) {
            exec {
                printMainHelp()
                1
            }
            // `.help <page>` is short for `.help commands <page>`
            argument("page", IntegerArgumentType.integer(1)) { page ->
                exec { ctx ->
                    CommandManager.execute("help commands ${ctx.get(page)}")
                    1
                }
            }
            bindsSubcommand()
            modulesSubcommand()
            presetsSubcommand()
            multiSubcommand()
            guiSubcommand()
            commandsSubcommand()
        }
    }

    private fun printMainHelp() {
        val prefix = CommandManager.GlobalSettings.prefix
        chat(
            regular("═══════════════════════════════════════")
                .withStyle(ChatFormatting.DARK_GRAY)
        )
        chat(
            regular("⚡ ")
                .withStyle(ChatFormatting.GOLD)
                .append(regular("Frankenstein Unified Client Help").withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD))
        )
        chat(
            regular("Keys: ")
                .withStyle(ChatFormatting.GRAY)
                .append(regular("[RShift]").withStyle(ChatFormatting.AQUA).onHover(HoverEvent.ShowText(regular("ClickGUI, HUD editor and Interconnect Hub"))))
                .append(regular(" ClickGUI  ").withStyle(ChatFormatting.DARK_GRAY))
                .append(regular("[.]").withStyle(ChatFormatting.GREEN).onHover(HoverEvent.ShowText(regular("Start a chat message with . to run a command"))))
                .append(regular(" commands").withStyle(ChatFormatting.DARK_GRAY))
        )
        chat(
            regular("Quick Actions & Guides:").withStyle(ChatFormatting.GRAY)
        )
        chat(
            regular("  ")
                .append(
                    regular("[⚡ Keybinds Guide]")
                        .withStyle(ChatFormatting.AQUA)
                        .onClick(ClickEvent.RunCommand("${prefix}help binds"))
                        .onHover(HoverEvent.ShowText(regular("Click to view all client keybinds & shortcuts")))
                )
                .append(regular("  "))
                .append(
                    regular("[📚 Module Guide]")
                        .withStyle(ChatFormatting.GREEN)
                        .onClick(ClickEvent.SuggestCommand("${prefix}help modules "))
                        .onHover(HoverEvent.ShowText(regular("Click to search modules across all engines")))
                )
        )
        chat(
            regular("  ")
                .append(
                    regular("[⚙ Server Presets]")
                        .withStyle(ChatFormatting.GOLD)
                        .onClick(ClickEvent.RunCommand("${prefix}help presets"))
                        .onHover(HoverEvent.ShowText(regular("Click to view server presets (2b2t, GrimAC, etc.)")))
                )
                .append(regular("  "))
                .append(
                    regular("[⚔ Multi-Deploy Info]")
                        .withStyle(ChatFormatting.RED)
                        .onClick(ClickEvent.RunCommand("${prefix}help multi"))
                        .onHover(HoverEvent.ShowText(regular("Click to learn about cross-engine multi-deploy")))
                )
        )
        chat(
            regular("  ")
                .append(
                    regular("[💻 All Commands]")
                        .withStyle(ChatFormatting.BLUE)
                        .onClick(ClickEvent.RunCommand("${prefix}help commands 1"))
                        .onHover(HoverEvent.ShowText(regular("Click to view all commands list")))
                )
                .append(regular("  "))
                .append(
                    regular("[🖥 Open Guide Screen]")
                        .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD)
                        .onClick(ClickEvent.RunCommand("${prefix}help gui"))
                        .onHover(HoverEvent.ShowText(regular("Click to open the interactive Frankenstein Guide window")))
                )
        )
        chat(
            regular("═══════════════════════════════════════")
                .withStyle(ChatFormatting.DARK_GRAY)
        )
    }

    private fun CmdLiteralScope.bindsSubcommand() {
        literal("binds", aliases = listOf("keys", "keybinds")) {
            exec {
                    val prefix = CommandManager.GlobalSettings.prefix
                    chat(regular("⚡ Keys & Screens:").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD))
                    chat(regular("  [Right Shift] ").withStyle(ChatFormatting.AQUA).append(regular("- ClickGUI with the HUD editor and Interconnect Hub").withStyle(ChatFormatting.GRAY)))
                    chat(regular("  [Period .]    ").withStyle(ChatFormatting.GREEN).append(regular("- Commands (${prefix}help, ${prefix}t, ${prefix}bind, ${prefix}preset)").withStyle(ChatFormatting.GRAY)))
                    chat(regular("  ${prefix}keyboard, ${prefix}xpgui, ${prefix}altgui, ${prefix}worldmap ").withStyle(ChatFormatting.LIGHT_PURPLE).append(regular("- other screens").withStyle(ChatFormatting.GRAY)))
                    chat(regular("Modules have no keys by default; bind the ones you use:").withStyle(ChatFormatting.YELLOW))
                    chat(regular("Binding Commands:").withStyle(ChatFormatting.YELLOW))
                    chat(regular("  ${prefix}bind <module> <key> ").withStyle(ChatFormatting.AQUA).append(regular("- Bind a module to a key (e.g. ${prefix}bind killaura r)").withStyle(ChatFormatting.GRAY)))
                    chat(regular("  ${prefix}binds              ").withStyle(ChatFormatting.AQUA).append(regular("- List all active keybindings").withStyle(ChatFormatting.GRAY)))
                    chat(regular("  ${prefix}bind <module> none ").withStyle(ChatFormatting.AQUA).append(regular("- Unbind a module").withStyle(ChatFormatting.GRAY)))
                1
            }
        }
    }

    private fun CmdLiteralScope.modulesSubcommand() {
        literal("modules", aliases = listOf("mods", "module")) {
            exec {
                modulesSubcommandBody(null)
                1
            }
            argument("query", StringArgumentType.greedyString()) { query ->
                exec { ctx ->
                    modulesSubcommandBody(ctx.get(query))
                    1
                }
            }
        }
    }

    private fun modulesSubcommandBody(queryArg: String?) {
        val query = queryArg?.trim()?.lowercase() ?: ""
        val prefix = CommandManager.GlobalSettings.prefix

        val allEntries = net.ccbluex.liquidbounce.frankenstein.screens.GuideModuleCache.getEntries()
        val matches = allEntries.filter { entry ->
            if (query.isEmpty()) true
            else entry.searchIndex.contains(query)
        }

        chat(
            regular("📚 Modules Guide ")
                .withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD)
                .append(regular(if (query.isNotEmpty()) "matching '$query' (${matches.size}):" else "(${matches.size} total):").withStyle(ChatFormatting.GRAY))
        )

        val displayLimit = 10
        matches.take(displayLimit).forEach { entry ->
            val engine = entry.engineName
            val engineColor = getEngineColor(engine)
            val statusText = if (entry.module.enabled) "[ON]" else "[OFF]"
            val statusColor = if (entry.module.enabled) ChatFormatting.GREEN else ChatFormatting.DARK_GRAY

            val text = regular("  ")
                .append(regular("[$engine] ").withStyle(engineColor))
                .append(regular(entry.name).withStyle(ChatFormatting.WHITE))
                .append(regular(" $statusText ").withStyle(statusColor))
                .append(
                    regular("[Toggle]")
                        .withStyle(ChatFormatting.YELLOW)
                        .onClick(ClickEvent.RunCommand("${prefix}t ${entry.name}"))
                        .onHover(HoverEvent.ShowText(regular("Click to toggle ${entry.name}")))
                )
                .onHover(
                    HoverEvent.ShowText(
                        regular("${entry.name} ($engine)\nCategory: ${entry.categoryTag}\nDescription: ${entry.fullDescription}")
                    )
                )

            chat(text)
        }

        if (matches.size > displayLimit) {
            chat(
                regular("  ... and ${matches.size - displayLimit} more modules. Refine with '${prefix}help modules <name>' or open ")
                    .withStyle(ChatFormatting.GRAY)
                    .append(
                        regular("[Interactive Guide GUI]")
                            .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
                            .onClick(ClickEvent.RunCommand("${prefix}help gui"))
                    )
            )
        }
    }

    private fun CmdLiteralScope.presetsSubcommand() {
        literal("presets", aliases = listOf("preset")) {
            exec {
                    val prefix = CommandManager.GlobalSettings.prefix
                    val active = PresetManager.activePresetName ?: "None / Custom"

                    chat(regular("⚙ Cross-Engine Server Presets:").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD))
                    chat(regular("Currently Active: ").withStyle(ChatFormatting.GRAY).append(regular(active).withStyle(ChatFormatting.YELLOW)))

                    val presets = PresetManager.builtIns.map { it.name to it.description }

                    for ((pName, pDesc) in presets) {
                        chat(
                            regular("  ")
                                .append(
                                    regular("[$pName]")
                                        .withStyle(ChatFormatting.AQUA)
                                        .onClick(ClickEvent.RunCommand("${prefix}preset load $pName"))
                                        .onHover(HoverEvent.ShowText(regular("Click to load preset $pName")))
                                )
                                .append(regular(" - $pDesc").withStyle(ChatFormatting.GRAY))
                        )
                    }
                    chat(regular("Usage: ${prefix}preset load <name> | ${prefix}preset save <name> | ${prefix}preset list").withStyle(ChatFormatting.DARK_GRAY))
                1
            }
        }
    }

    private fun CmdLiteralScope.multiSubcommand() {
        literal("multi", aliases = listOf("multideploy", "interconnect")) {
            exec {
                    chat(regular("⚔ Cross-Engine Multi-Deploy Architecture:").withStyle(ChatFormatting.RED, ChatFormatting.BOLD))
                    chat(regular("Why run 2 modules together?").withStyle(ChatFormatting.YELLOW))
                    chat(regular("  Normally, enabling Meteor KillAura disables LiquidBounce KillAura.").withStyle(ChatFormatting.GRAY))
                    chat(regular("  With Multi-Deploy, both engines run at the same time.").withStyle(ChatFormatting.GRAY))
                    chat(regular("  Example: LiquidBounce KillAura (for its rotation options) + Meteor KillAura (for rapid crystal sequencing & packet bursts).").withStyle(ChatFormatting.WHITE))
                    chat(regular("Priority Arbitration:").withStyle(ChatFormatting.YELLOW))
                    chat(regular("  Resolves same-tick aim & packet conflicts so the engines do not fight each other.").withStyle(ChatFormatting.GRAY))
                    chat(regular("  Rotations are smoothly quantized to Minecraft's mouse sensitivity GCD step.").withStyle(ChatFormatting.GRAY))
                    chat(regular("Manage Multi-Deploy in presets (.help presets) or in the Guide GUI (.help gui).").withStyle(ChatFormatting.AQUA))
                1
            }
        }
    }

    private fun CmdLiteralScope.guiSubcommand() {
        literal("gui", aliases = listOf("window", "screen")) {
            exec {
                guiSubcommandBody(null)
                1
            }
            argument("tab", StringArgumentType.greedyString()) { tab ->
                exec { ctx ->
                    guiSubcommandBody(ctx.get(tab))
                    1
                }
            }
        }
    }

    private fun guiSubcommandBody(tabArg: String?) {
        val tabName = tabArg?.trim()?.lowercase()
        val targetTab = when (tabName) {
            "mods", "modules", "module" -> FrankensteinGuideScreen.GuideTab.MODULE_GUIDE
            "multi", "multideploy" -> FrankensteinGuideScreen.GuideTab.MULTI_DEPLOY
            "presets", "preset" -> FrankensteinGuideScreen.GuideTab.PRESETS
            "native", "simd" -> FrankensteinGuideScreen.GuideTab.NATIVE_DIAGNOSTICS
            else -> FrankensteinGuideScreen.GuideTab.KEYBINDS
        }
        mc.gui.setScreen(FrankensteinGuideScreen(mc.gui.screen(), targetTab))
    }

    private fun CmdLiteralScope.commandsSubcommand() {
        literal("commands", aliases = listOf("cmd", "cmds")) {
            pagedQuery(
                header = {
                    t("help").withColor(ChatFormatting.RED).bold(true)
                },
                items = {
                    CommandManager.mainCommandNodes
                },
                eachRow = { _, node ->
                    buildRow(node)
                }
            )
        }
    }

    private fun getEngineName(mod: ClientModule): String {
        return when {
            mod is MeteorModuleAdapter -> "Meteor"
            mod is WurstHackAdapter -> "Wurst"
            mod.isThunder -> "Thunder"
            else -> "LiquidBounce"
        }
    }

    private fun getEngineColor(engine: String): ChatFormatting {
        return when (engine) {
            "Meteor" -> ChatFormatting.LIGHT_PURPLE
            "Wurst" -> ChatFormatting.GOLD
            "Thunder" -> ChatFormatting.GREEN
            else -> ChatFormatting.AQUA
        }
    }

    private fun buildRow(node: LiteralCommandNode<ClientCommandSource>): Component {
        val commandName = node.name
        val commandStart = CommandManager.GlobalSettings.prefix + commandName
        return "\u2B25 ".asText()
            .withStyle(ChatFormatting.BLUE)
            .onHover(
                HoverEvent.ShowText(
                    translation("liquidbounce.command.$commandName.description")
                )
            )
            .append(
                commandStart.asText()
                    .withStyle(ChatFormatting.GRAY)
                    .onClick(ClickEvent.SuggestCommand(commandStart))
            )
            .append(buildAliasesText(node))
    }

    /**
     * Alias nodes are registered as redirecting literals that share the main node's subtree.
     */
    private fun buildAliasesText(mainNode: LiteralCommandNode<ClientCommandSource>): Component = buildText {
        val aliases = CommandManager.rootCommandNodes
            .filter { it.redirect === mainNode }
            .map { it.name }

        aliases.forEach { alias ->
            this += ", ".asPlainText(ChatFormatting.DARK_GRAY)
            this += regular(alias).withStyle(ChatFormatting.GRAY)
                .onClick(ClickEvent.SuggestCommand(CommandManager.GlobalSettings.prefix + alias))
        }
    }
}
