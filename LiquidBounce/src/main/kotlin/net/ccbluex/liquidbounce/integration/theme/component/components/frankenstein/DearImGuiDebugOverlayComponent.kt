/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.frankenstein.hotpoint.UniversalRotationBridge
import net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager
import net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeGraphicsOptimizer
import net.ccbluex.liquidbounce.frankenstein.preset.PresetManager
import net.ccbluex.liquidbounce.frankenstein.modules.SmartRole
import net.ccbluex.liquidbounce.integration.theme.component.components.CardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudTelemetry
import net.ccbluex.liquidbounce.integration.theme.component.hud.Throttled

object DearImGuiDebugOverlayComponent : CardHudComponent(
    HudDefaults.DIAGNOSTICS,
    description = "Diagnostics: performance, memory, native optimisations, rotations, engines and the active preset.",
) {

    val showEngineBreakdown by boolean("ShowEngineBreakdown", true)
    val showNativeStats by boolean("ShowNativeStats", true)

    private data class Engines(val liquidBounce: Int, val meteor: Int, val wurst: Int, val multiDeploy: Int)

    private val engines = Throttled {
        var liquidBounce = 0
        var meteor = 0
        var wurst = 0
        for (module in ModuleManager) {
            if (!module.enabled) continue
            when (module) {
                is MeteorModuleAdapter -> meteor++
                is WurstHackAdapter -> wurst++
                else -> liquidBounce++
            }
        }
        Engines(liquidBounce, meteor, wurst, InterconnectManager.getAllFamilies().count { it.multiDeploy })
    }

    override val smartRole = SmartRole.DEBUG

    init {
        registerComponentListen(this)
    }

    override fun HudCard.content(): Boolean {
        val perf = HudTelemetry.performance()
        val tps = HudTelemetry.tps?.let(HudFormat::oneDecimal) ?: HudFormat.UNKNOWN
        val ping = HudTelemetry.pingMs?.let { "$it ms" } ?: HudFormat.UNKNOWN
        title("Diagnostics")
        row("Performance", "${HudFormat.whole(perf.currentFps)} FPS · $tps TPS · $ping")
        HudTelemetry.memory()?.let { mem ->
            row("Memory", "${HudFormat.whole(mem.usedMb)} / ${HudFormat.whole(mem.maxMb)} MB · ${mem.gcCount} GCs")
        }
        if (showNativeStats) {
            row(
                "Native",
                "culled ${NativeGraphicsOptimizer.culledEntitiesCount.get()} · " +
                    "matrices ${NativeGraphicsOptimizer.savedMatrixOpsCount.get()}",
            )
            row(
                "Rotations",
                "${UniversalRotationBridge.totalRotationsProcessed} · resolved ${UniversalRotationBridge.conflictResolutionsCount}",
            )
        }
        if (showEngineBreakdown) {
            val counts = engines.get()
            row("Engines", "LB ${counts.liquidBounce} · Meteor ${counts.meteor} · Wurst ${counts.wurst}")
            row("Multi-deploy", "${counts.multiDeploy} families")
        }
        row("Preset", PresetManager.activePresetName ?: "Custom", HudCard.GOOD)
        return true
    }
}
