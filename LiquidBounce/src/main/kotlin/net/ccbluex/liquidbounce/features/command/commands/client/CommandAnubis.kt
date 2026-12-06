/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.features.command.commands.client

import com.mojang.brigadier.CommandDispatcher
import net.ccbluex.liquidbounce.features.command.CommandRegistrar
import net.ccbluex.liquidbounce.features.command.brigadier.ClientCommandSource
import net.ccbluex.liquidbounce.features.command.brigadier.register
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.utils.client.MessageMetadata
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.client.variable
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.Component

/**
 * CommandAnubis
 *
 * Inspects native Anubis 0.9.9 ported modules and prints GPL-3.0 upstream attribution.
 */
object CommandAnubis : CommandRegistrar {

    private val metadata = MessageMetadata(id = "CAnubis", remove = false)

    private fun say(text: Component) = chat(text, metadata = metadata)

    override fun register(dispatcher: CommandDispatcher<ClientCommandSource>) {
        dispatcher.register("anubis", aliases = listOf("anubisplus", "an")) {
            exec {
                reportAnubisStatus()
                1
            }
            literal("status") {
                exec {
                    reportAnubisStatus()
                    1
                }
            }
            literal("credits") {
                exec {
                    reportAnubisCredits()
                    1
                }
            }
        }
    }

    private fun reportAnubisCredits() {
        say(regular("--- Anubis 0.9.9 Credits ---"))
        say(regular("Project: ").append(variable("Anubis 0.9.9 (anubisplus 0.9.9+mc1.21.11)")))
        say(regular("Author: ").append(variable("4ldenz")))
        say(regular("License: ").append(variable("GPL-3.0-only")))
        say(
            regular("Origin: ").append(
                variable("Anubis-0.9.9-source.zip (archived https://github.com/4ldenz/Anubis-client)")
            )
        )
        say(
            regular("Integrated: ").append(
                variable("Procedural Egyptian visuals, modern PvP/totem combat utilities, and SMP/base-hunting detectors")
            )
        )
    }

    private fun reportAnubisStatus() {
        say(regular("=== Anubis 0.9.9 Native Ports ==="))
        say(regular("Credits: ").append(variable("4ldenz (Anubis 0.9.9, GPL-3.0-only)")))

        val anubisMods = ModuleManager.filter { it.isAnubis }
        say(regular("Origin Modules (${anubisMods.size}):"))
        for (m in anubisMods) {
            val statusColor = if (m.enabled) ChatFormatting.GREEN else ChatFormatting.RED
            val statusText = if (m.enabled) "[ENABLED]" else "[DISABLED]"
            say(
                variable("  * ${m.name}: ")
                    .append(regular(statusText).withStyle(statusColor))
                    .append(regular(" - ${m.description.get()?.substringBefore(" [Anubis") ?: m.name}"))
            )
        }
    }
}
