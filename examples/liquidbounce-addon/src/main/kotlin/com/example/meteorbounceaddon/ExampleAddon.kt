package com.example.meteorbounceaddon

import net.ccbluex.liquidbounce.event.events.PlayerTickEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.addon.LiquidBounceAddon
import net.ccbluex.liquidbounce.features.command.CommandRegistrar
import net.ccbluex.liquidbounce.features.command.brigadier.register
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategory
import net.ccbluex.liquidbounce.utils.client.chat

/** Shown as its own panel in the ClickGUI. */
val EXAMPLE_CATEGORY = ModuleCategory("Example")

/**
 * Entry point, declared under the `liquidbounce` entrypoint in fabric.mod.json.
 * Register everything through the add-on's `register*` helpers so a failing add-on can be
 * rolled back cleanly.
 */
object ExampleAddon : LiquidBounceAddon() {

    override val categories = listOf(EXAMPLE_CATEGORY)

    override fun onInitialize() {
        registerModules(ExampleGreeter)
        registerCommand(CommandRegistrar { dispatcher ->
            dispatcher.register("example") {
                exec {
                    chat("Hello from ${ExampleAddon.displayName} ${ExampleAddon.version}!")
                    1
                }
            }
        })
        logger.info("Example add-on initialized")
    }
}

object ExampleGreeter : ClientModule("ExampleGreeter", EXAMPLE_CATEGORY) {

    private val interval by int("Interval", 100, 20..1200, "ticks")

    private var ticks = 0

    override fun onEnabled() {
        ticks = 0
        chat("ExampleGreeter enabled. Hello!")
    }

    @Suppress("unused")
    private val tickHandler = handler<PlayerTickEvent> {
        if (++ticks % interval == 0) {
            chat("ExampleGreeter has been on for $ticks ticks")
        }
    }
}
