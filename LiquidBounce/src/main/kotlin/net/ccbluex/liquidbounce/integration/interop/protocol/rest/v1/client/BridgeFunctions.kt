/*
 * This file is part of LiquidBounce (https://github.com/CCBlueX/LiquidBounce)
 *
 * Copyright (c) 2015 - 2026 CCBlueX
 *
 * LiquidBounce is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LiquidBounce is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LiquidBounce. If not, see <https://www.gnu.org/licenses/>.
 */

@file:Suppress("CognitiveComplexMethod", "TooManyFunctions", "LongMethod")

package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client

import kotlinx.coroutines.Dispatchers
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import kotlinx.coroutines.withContext
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import meteordevelopment.meteorclient.systems.modules.Modules
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.modules.misc.ModuleSecurity
import net.ccbluex.liquidbounce.frankenstein.CevFeatures
import net.ccbluex.liquidbounce.frankenstein.FrankensteinBridge
import net.ccbluex.liquidbounce.frankenstein.WurstBridge
import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.frankenstein.modules.GhostFlight
import net.ccbluex.liquidbounce.frankenstein.modules.GhostKillAura
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.DurabilityStatusHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.ElytraTelemetryHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.GameStatsDashboardHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.SmartAutomationHudComponent
import net.ccbluex.liquidbounce.frankenstein.bridge.EngineGuard
import net.ccbluex.liquidbounce.frankenstein.AddonInventory
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstEventTransmuter
import net.ccbluex.liquidbounce.frankenstein.bridge.ModuleCostTracker
import net.wurstclient.WurstClient

// GET /api/v1/client/bridge/status
private fun Route.getBridgeStatus() = get("/status") {
    // Built on the game thread: module state is not thread-safe, and the first touch of a Meteor
    // module class initialises it, which needs the render thread
    val resp = withContext(Dispatchers.Minecraft) { bridgeStatus() }
    call.respond(resp)
}

private fun bridgeStatus(): JsonObject {
    val meteorLoaded = runCatching { Modules.get().getAll().size }.getOrDefault(0)
    val meteorActive = runCatching { Modules.get().getActive().size }.getOrDefault(0)
    val meteorAdapted = ModuleManager.filter { it is MeteorModuleAdapter }.size

    val wurstLoaded = runCatching { WurstClient.INSTANCE.hax.allHax.size }.getOrDefault(0)
    val wurstActive = runCatching { WurstClient.INSTANCE.hax.allHax.count { it.isEnabled } }.getOrDefault(0)
    val wurstAdapted = ModuleManager.filter { it is WurstHackAdapter }.size

    val lbEnabled = ModuleManager.count { it.enabled }

    return JsonObject().apply {
        addProperty("ready", FrankensteinBridge.isReady)
        add("meteor", JsonObject().apply {
            addProperty("state", FrankensteinBridge.sandboxState.name)
            addProperty("failure", FrankensteinBridge.sandboxFailure)
            addProperty("loaded", meteorLoaded)
            addProperty("adapted", meteorAdapted)
            addProperty("active", meteorActive)
            add("ghostSync", JsonObject().apply {
                addProperty("killAura", GhostKillAura.isActive)
                addProperty("fly", GhostFlight.isActive)
            })
        })

        add("wurst", JsonObject().apply {
            addProperty("state", WurstBridge.sandboxState.name)
            addProperty("failure", WurstBridge.sandboxFailure)
            addProperty("loaded", wurstLoaded)
            addProperty("adapted", wurstAdapted)
            addProperty("active", wurstActive)
            add("events", JsonObject().apply {
                WurstEventTransmuter.stats.toSortedMap().forEach { (event, counts) ->
                    add(event, JsonArray().apply { counts.forEach { add(it) } })
                }
            })
        })

        add("addons", JsonObject().apply {
            fun list(entries: List<AddonInventory.Entry>) = JsonArray().apply {
                entries.forEach { entry ->
                    add(JsonObject().apply {
                        addProperty("id", entry.id)
                        addProperty("name", entry.name)
                        addProperty("detail", entry.detail)
                        addProperty("state", entry.state)
                    })
                }
            }
            add("liquidbounce", list(AddonInventory.liquidBounceAddons()))
            add("meteor", list(AddonInventory.meteorAddons()))
        })

        add("baritone", JsonObject().apply {
            val status = BaritoneService.status
            addProperty("available", status.available)
            addProperty("source", status.source.name)
            addProperty("version", BaritoneService.version)
            addProperty("headline", status.headline())
            addProperty("owner", status.owner)
        })

        add("ui", JsonObject().apply {
            addProperty("hudOverlayVisible", net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud.overlayVisible)
        })

        add("liquidbounce", JsonObject().apply {
            addProperty("totalModules", ModuleManager.size)
            addProperty("enabledModules", lbEnabled)
            addProperty("securityEnabled", ModuleSecurity.enabled)
        })

        add("smart", JsonObject().apply {
            addProperty("activity", SmartContext.activity.name)
            addProperty("danger", SmartContext.danger.name)
            add("dangerReasons", JsonArray().apply { SmartContext.dangerReasons.forEach(::add) })
            addProperty("nearbyThreats", SmartContext.nearbyThreats)
            add("conflicts", JsonArray().apply {
                for (conflict in ConflictMonitor.conflicts) {
                    add(JsonObject().apply {
                        addProperty("resource", conflict.resource.name)
                        addProperty("effect", conflict.resource.effect)
                        add("modules", JsonArray().apply { conflict.modules.forEach(::add) })
                    })
                }
            })
            add("keybindConflicts", JsonArray().apply {
                for (conflict in ConflictMonitor.keybindConflicts) {
                    add(JsonObject().apply {
                        addProperty("key", conflict.key)
                        addProperty("togglesTwice", conflict.togglesTwice)
                        add("bindings", JsonArray().apply { conflict.bindings.forEach(::add) })
                    })
                }
            })
            add("moduleCosts", JsonArray().apply {
                for (cost in ModuleCostTracker.snapshot()) {
                    add(JsonObject().apply {
                        addProperty("module", cost.module)
                        addProperty("msPerSecond", cost.msPerSecond)
                        addProperty("calls", cost.calls)
                    })
                }
            })
            add("quarantined", JsonObject().apply {
                EngineGuard.quarantined.forEach { (module, reason) -> addProperty(module, reason) }
            })
        })
    }
}

// GET /api/v1/client/bridge/cev
private fun Route.getCevStatus() = get("/cev") {
    val resp = JsonObject().apply {
        addProperty("altGuiMode", CevFeatures.preferredAltGui.name)
        val haxOnline = WurstBridge.sandboxState == WurstBridge.SandboxState.ONLINE
        addProperty("wurstOnline", haxOnline)
        if (haxOnline) {
            val hax = WurstClient.INSTANCE.hax
            addProperty("quickShulkerEnabled", hax.quickShulkerHack.isEnabled)
            addProperty("chestSearchEnabled", hax.chestSearchHack.isEnabled)
            addProperty("oppStatsEnabled", hax.oppStatsHack.isEnabled)
            addProperty("mapaEnabled", hax.mapaHack.isEnabled)
            addProperty("uiUtilsEnabled", hax.uiUtilsHack.isEnabled)
            addProperty("serverIntelEnabled", hax.serverIntelHack.isEnabled)
        }
        add("hudComponents", JsonObject().apply {
            addProperty("elytraTelemetry", ElytraTelemetryHudComponent.enabled)
            addProperty("gameStatsDashboard", GameStatsDashboardHudComponent.enabled)
            addProperty("durabilityStatus", DurabilityStatusHudComponent.enabled)
            addProperty("unifiedModules", net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.UnifiedModulesHudComponent.enabled)
            addProperty("antiCheatDiagnostics", net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.AntiCheatDiagnosticsHudComponent.enabled)
            addProperty("smart", SmartAutomationHudComponent.enabled)
        })
        add("nativeOptimizer", JsonObject().apply {
            addProperty("culledEntities", net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeGraphicsOptimizer.culledEntitiesCount.get())
            addProperty("savedMatrixOps", net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeGraphicsOptimizer.savedMatrixOpsCount.get())
            addProperty("cachedBoxHits", net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeGraphicsOptimizer.cachedBoxHitsCount.get())
            addProperty("nativeLibLoaded", net.ccbluex.liquidbounce.frankenstein.nativeopt.NativeGraphicsOptimizer.isNativeLoaded)
        })
    }
    call.respond(resp)
}

// POST /api/v1/client/bridge/cev/trigger
private fun Route.postCevTrigger() = post("/cev/trigger") {
    val body = runCatching { call.receive<JsonObject>() }.getOrDefault(JsonObject())
    val action = body.get("action")?.asString ?: "status"
    val result: Result<Any> = when (action.lowercase()) {
        "worldmap", "map" -> CevFeatures.openWorldMap()
        "oppstats", "inspect" -> CevFeatures.openOpponentInspector()
        "xpgui" -> CevFeatures.openXpGui()
        "altgui" -> CevFeatures.openAltGui()
        "keyboard", "keymap" -> CevFeatures.openKeyboardBinds()
        "cevui", "cevuielements" -> CevFeatures.openCevUiSettings()
        "uiutils" -> CevFeatures.openUiUtilsScanner()
        "toggleuiutils" -> CevFeatures.toggleUiUtils()
        "serverintel" -> CevFeatures.toggleServerIntel()
        "shulker" -> CevFeatures.openQuickShulker()
        "chestsearch" -> CevFeatures.toggleChestSearch()
        "guimode" -> {
            val mode = body.get("mode")?.asString?.lowercase()
            when (mode) {
                "xp" -> CevFeatures.preferredAltGui = CevFeatures.AltGuiMode.WINDOWS_XP
                "alt" -> CevFeatures.preferredAltGui = CevFeatures.AltGuiMode.ALT_GUI
                "liquid" -> CevFeatures.preferredAltGui = CevFeatures.AltGuiMode.DEFAULT_LIQUID
                else -> CevFeatures.cycleAltGuiMode()
            }
            Result.success(CevFeatures.preferredAltGui.name)
        }
        else -> Result.failure(IllegalArgumentException("Unknown action: $action"))
    }

    val resp = JsonObject().apply {
        addProperty("success", result.isSuccess)
        addProperty("action", action)
        if (result.isSuccess) {
            addProperty("result", result.getOrNull().toString())
        } else {
            addProperty("error", result.exceptionOrNull()?.message)
        }
    }
    call.respond(resp)
}

internal fun Route.bridgeRoutes() = route("/bridge") {
    getBridgeStatus()
    getCevStatus()
    postCevTrigger()
}
