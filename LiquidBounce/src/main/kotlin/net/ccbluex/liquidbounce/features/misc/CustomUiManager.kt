/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.features.misc

import net.ccbluex.liquidbounce.features.module.modules.render.ModuleClickGui
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.AntiCheatDiagnosticsHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.DurabilityStatusHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.ElytraTelemetryHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.GameStatsDashboardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.NetworkGraphHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.StatusHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.TargetHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.UnifiedModulesHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.minimap.MinimapHudComponent

object CustomUiManager {

    var isCustomUiEnabled: Boolean = true
        private set

    fun enable() {
        isCustomUiEnabled = true
        ModuleHud.enabled = true
        StatusHudComponent.enabled = true
        TargetHudComponent.enabled = true
        NetworkGraphHudComponent.enabled = true
        MinimapHudComponent.enabled = true
        UnifiedModulesHudComponent.enabled = true
        AntiCheatDiagnosticsHudComponent.enabled = true
        ElytraTelemetryHudComponent.enabled = true
        GameStatsDashboardHudComponent.enabled = true
        DurabilityStatusHudComponent.enabled = true
    }

    fun disable() {
        isCustomUiEnabled = false
        ModuleHud.enabled = false
        StatusHudComponent.enabled = false
        TargetHudComponent.enabled = false
        NetworkGraphHudComponent.enabled = false
        MinimapHudComponent.enabled = false
        UnifiedModulesHudComponent.enabled = false
        AntiCheatDiagnosticsHudComponent.enabled = false
        ElytraTelemetryHudComponent.enabled = false
        GameStatsDashboardHudComponent.enabled = false
        DurabilityStatusHudComponent.enabled = false
        if (ModuleClickGui.enabled) {
            ModuleClickGui.enabled = false
        }
    }

    fun toggle(): Boolean {
        if (isCustomUiEnabled) {
            disable()
        } else {
            enable()
        }
        return isCustomUiEnabled
    }
}
