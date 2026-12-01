/*
 * Frankenstein entrypoint.
 *
 * LiquidBounce's fabric.mod.json has no main entrypoint; it boots from a mixin.
 * We add a `client` entrypoint so the bridge can register itself on the LB event
 * bus before the first Minecraft tick.
 */
package net.ccbluex.liquidbounce.frankenstein

import net.fabricmc.api.ClientModInitializer

class FrankensteinEntrypoint : ClientModInitializer {
    override fun onInitializeClient() {
        FrankensteinBridge.register()
        WurstBridge.register()
    }
}
