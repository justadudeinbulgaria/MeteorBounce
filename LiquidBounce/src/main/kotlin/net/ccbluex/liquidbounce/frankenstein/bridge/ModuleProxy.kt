/*
 * Module Proxy (Work Component B).
 *
 * Ensures only one module is the source of truth. When a Meteor ghost module is
 * toggled, the equivalent LiquidBounce native module is enabled/disabled, and
 * vice versa.
 */
package net.ccbluex.liquidbounce.frankenstein.bridge

import meteordevelopment.meteorclient.systems.modules.Module
import meteordevelopment.meteorclient.systems.modules.Modules
import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.combat.killaura.ModuleKillAura
import net.ccbluex.liquidbounce.features.module.modules.movement.fly.ModuleFly
import net.ccbluex.liquidbounce.frankenstein.modules.GhostFlight
import net.ccbluex.liquidbounce.frankenstein.modules.GhostKillAura
import net.ccbluex.liquidbounce.utils.client.logger

object ModuleProxy : net.ccbluex.liquidbounce.event.EventListener {

    fun registerGhostModules() {
        Modules.get().add(GhostKillAura)
        Modules.get().add(GhostFlight)

        // Keep Meteor ghost state in sync when LB native modules are toggled.
        handler<ModuleToggleEvent> { event ->
            syncFromLiquidBounce(event.moduleName, event.enabled)
        }

        // Expose ghost modules in LiquidBounce's UI as native-looking modules.
        // Removed MeteorModuleAdapter.wrap(GhostKillAura) and GhostFlight
        // to prevent duplicate ghost modules from appearing in the LB ClickGUI,
        // since native LB modules already handle their functionality.

        logger.info("[Frankenstein] Ghost modules registered.")
    }

    /**
     * Reentrancy guard: syncing in either direction fires the other side's
     * toggle callbacks (ModuleToggleEvent / onDeactivate), which would
     * otherwise bounce the state back and recurse indefinitely.
     */
    @Volatile
    private var syncing = false

    /**
     * Meteor calls onActivate/onDeactivate of every active module on GameJoined/GameLeft to re-arm
     * it, without its state changing. Those calls must not toggle the LiquidBounce module: that is
     * what switched KillAura off on every disconnect (and saved it) and back on at the next join.
     */
    @Volatile
    private var inMeteorLifecycle = false

    fun <T> duringMeteorLifecycle(block: () -> T): T {
        inMeteorLifecycle = true
        try {
            return block()
        } finally {
            inMeteorLifecycle = false
        }
    }

    fun syncFromMeteor(meteorModule: Module, state: Boolean) {
        if (syncing || inMeteorLifecycle) return
        val lbModule = resolveLiquidBounceModule(meteorModule) ?: return
        if (lbModule.enabled == state) return

        syncing = true
        try {
            lbModule.enabled = state
        } finally {
            syncing = false
        }
        logger.info(
            "[Frankenstein] Synced LB module '{}' from Meteor ghost '{}' -> {}",
            lbModule.name, meteorModule.name, state
        )
    }

    fun syncFromLiquidBounce(lbModuleName: String, state: Boolean) {
        // Ghosts mirror their LiquidBounce module in both directions; multi-deploy is about real
        // counterpart engines, so disabling must always propagate
        if (syncing) return
        val meteorModule = resolveMeteorModule(lbModuleName) ?: return
        if (meteorModule.isActive == state) return

        syncing = true
        try {
            if (state) meteorModule.enable() else meteorModule.disable()
        } finally {
            syncing = false
        }
        logger.info(
            "[Frankenstein] Synced Meteor ghost module '{}' from LB module '{}' -> {}",
            meteorModule.name, lbModuleName, state
        )
    }

    private fun resolveLiquidBounceModule(meteorModule: Module): ClientModule? {
        val lbName = when (meteorModule) {
            is GhostKillAura -> "KillAura"
            is GhostFlight -> "Fly"
            else -> return null
        }
        return ModuleManager[lbName]
    }

    private fun resolveMeteorModule(lbModuleName: String): Module? = when (lbModuleName) {
        "KillAura" -> GhostKillAura
        "Fly" -> GhostFlight
        else -> null
    }

}
