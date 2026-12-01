/*
 * Headless Meteor ghost module: Flight.
 *
 * All logic is delegated to LiquidBounce's native ModuleFly.
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import meteordevelopment.meteorclient.settings.DoubleSetting
import meteordevelopment.meteorclient.systems.modules.Categories
import meteordevelopment.meteorclient.systems.modules.Module
import net.ccbluex.liquidbounce.frankenstein.bridge.ModuleProxy

object GhostFlight : Module(Categories.Movement, "flight", "FLYYYY! No Fall is recommended with this module.") {

    private val sgGeneral = settings.defaultGroup

    val speed: DoubleSetting = sgGeneral.add(DoubleSetting.Builder()
        .name("speed")
        .description("Flight speed.")
        .defaultValue(0.1)
        .min(0.0)
        .max(1.0)
        .build())

    override fun onActivate() {
        ModuleProxy.syncFromMeteor(this, true)
    }

    override fun onDeactivate() {
        ModuleProxy.syncFromMeteor(this, false)
    }
}
