/*
 * This file is part of MeteorBounce / Frankenstein.
 */
@file:Suppress("MaxLineLength", "LongMethod")
package net.ccbluex.liquidbounce.features.command.commands.client

import com.mojang.brigadier.CommandDispatcher
import net.ccbluex.liquidbounce.features.command.CommandRegistrar
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.register
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.render.ModulePerformance
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleFastLatency
import net.ccbluex.liquidbounce.utils.client.MessageMetadata
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component

/**
 * CommandThunder
 *
 * Provides inspection and control for ThunderHack-Recode modules and optimizations:
 * - AutoAnchor, ThunderCrystal, PistonAura, Blocker, HoleSnap, BowPop, FastLatency
 * - 8-corner fast explosion exposure status
 * - Sub-tick ping resolution
 */
object CommandThunder : CommandRegistrar {

    private val metadata = MessageMetadata(id = "CThunder", remove = false)

    private fun say(text: Component) = chat(text, metadata = metadata)

    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) {
        dispatcher.register("thunder", aliases = listOf("thunderhack", "th")) {
            exec {
                reportThunderStatus()
                1
            }
            literal("status") {
                exec {
                    reportThunderStatus()
                    1
                }
            }
            literal("credits") {
                exec {
                    say(regular("--- ThunderHack-Recode Credits ---"))
                    say(regular("Project: ").append(variable("ThunderHack-Recode")))
                    say(regular("Author: ").append(variable("Pan4ur (https://github.com/Pan4ur/ThunderHack-Recode)")))
                    say(regular("Integrated: ").append(variable("Core HvH/PvP combat engines & 8-corner fast exposure math")))
                    1
                }
            }
        }
    }

    private fun reportThunderStatus() {
        say(regular("=== ThunderHack-Recode Modules & Optimizations ==="))
        say(regular("Credits: ").append(variable("Pan4ur (ThunderHack-Recode)")))

        val thunderMods = ModuleManager.filter { it.isThunder }
        say(regular("Origin Modules (${thunderMods.size}):"))
        for (m in thunderMods) {
            val statusColor = if (m.enabled) ChatFormatting.GREEN else ChatFormatting.RED
            val statusText = if (m.enabled) "[ENABLED]" else "[DISABLED]"
            say(
                variable("  ⚡ ${m.name}: ")
                    .append(regular(statusText).withStyle(statusColor))
                    .append(regular(" - ${m.description.get()?.substringBefore(" [ThunderHack") ?: m.name}"))
            )
        }

        val fastExp = if (ModulePerformance.fastExplosionExposure) "ACTIVE (8-corner box lerp)" else "OFF (vanilla 100-ray)"
        val fastExpColor = if (ModulePerformance.fastExplosionExposure) ChatFormatting.GREEN else ChatFormatting.YELLOW
        say(regular("Fast Explosion Math: ").append(variable(fastExp).withStyle(fastExpColor)))

        if (ModuleFastLatency.enabled) {
            say(regular("Sub-Tick Latency: ").append(variable("${ModuleFastLatency.resolvedPing} ms")))
        }
    }
}
