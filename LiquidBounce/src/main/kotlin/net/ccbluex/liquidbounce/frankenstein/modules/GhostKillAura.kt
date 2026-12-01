/*
 * Headless Meteor ghost module: KillAura.
 *
 * All logic is delegated to LiquidBounce's native ModuleKillAura.
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import meteordevelopment.meteorclient.settings.BoolSetting
import meteordevelopment.meteorclient.settings.DoubleSetting
import meteordevelopment.meteorclient.systems.modules.Categories
import meteordevelopment.meteorclient.systems.modules.Module
import net.ccbluex.liquidbounce.frankenstein.bridge.ModuleProxy

object GhostKillAura : Module(Categories.Combat, "kill-aura", "Attacks specified entities around you.") {

    private val sgGeneral = settings.defaultGroup

    val range: DoubleSetting = sgGeneral.add(DoubleSetting.Builder()
        .name("range")
        .description("Maximum attack range.")
        .defaultValue(4.5)
        .min(0.0)
        .max(6.0)
        .build())

    val onlyWeapons: BoolSetting = sgGeneral.add(BoolSetting.Builder()
        .name("only-weapons")
        .description("Only attack when holding a weapon.")
        .defaultValue(false)
        .build())

    override fun onActivate() {
        ModuleProxy.syncFromMeteor(this, true)
    }

    override fun onDeactivate() {
        ModuleProxy.syncFromMeteor(this, false)
    }
}
