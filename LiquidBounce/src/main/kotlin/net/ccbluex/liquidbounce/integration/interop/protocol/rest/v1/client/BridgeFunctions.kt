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
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.GoalProgressHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.ServerContextHudComponent
import net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.SmartAutomationHudComponent
import net.ccbluex.liquidbounce.frankenstein.bridge.EngineGuard
import net.ccbluex.liquidbounce.frankenstein.AddonInventory
import net.ccbluex.liquidbounce.frankenstein.scripts.ScriptManager
import net.ccbluex.liquidbounce.frankenstein.baritone.BaritoneService
import net.ccbluex.liquidbounce.frankenstein.goals.GoalTaskManager
import net.ccbluex.liquidbounce.frankenstein.goals.model.GoalStatusSnapshot
import net.ccbluex.liquidbounce.frankenstein.goals.planner.ChestMemoryStore
import net.ccbluex.liquidbounce.frankenstein.opsec.OpSecHardenedLock
import net.ccbluex.liquidbounce.frankenstein.opsec.context.OpSecCountersSnapshot
import net.ccbluex.liquidbounce.frankenstein.opsec.context.ServerContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContextSnapshot
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalStatusSnapshot
import net.ccbluex.liquidbounce.frankenstein.smart.survival.SurvivalSupervisor
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenEngine
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenSafeguardSnapshot
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstEventTransmuter
import net.ccbluex.liquidbounce.frankenstein.bridge.ModuleCostTracker
import net.ccbluex.liquidbounce.utils.client.ServerObserver
import net.minecraft.world.phys.Vec3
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
            add("wurst", list(AddonInventory.wurstAddons()))
            add("failed", JsonArray().apply {
                AddonInventory.failedAddons().forEach { failure ->
                    add(JsonObject().apply {
                        addProperty("ecosystem", failure.ecosystem)
                        addProperty("id", failure.id)
                        addProperty("name", failure.name)
                        addProperty("source", failure.source)
                        addProperty("stage", failure.stage)
                        addProperty("error", failure.error)
                    })
                }
            })
        })

        add("scripts", JsonObject().apply {
            val snap = ScriptManager.snapshot()
            addProperty("scriptsDir", snap.scriptsDir)
            addProperty("watchActive", snap.watchActive)
            addProperty("total", snap.scripts.size)
            addProperty("loaded", snap.scripts.count { it.state.name == "LOADED" })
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
            val snap = SmartContext.snapshot
            addProperty("activity", snap.activity.name)
            addProperty("danger", snap.danger.name)
            add("dangerReasons", JsonArray().apply { snap.dangerReasons.forEach(::add) })
            addProperty("nearbyThreats", snap.nearbyHostilePlayers)
            add("snapshot", buildSmartSnapshotJson(snap))
            add("survival", buildSurvivalStatusJson(SurvivalSupervisor.statusSnapshot()))
            add("goalPlanner", buildGoalPlannerStatusJson(GoalTaskManager.statusSnapshot()))
            addProperty("chestMemoryCount", ChestMemoryStore.count())
            add("resourceLeases", buildResourceLeasesJson())
            addProperty("leasePreemptions", ConflictMonitor.leases.totalPreemptions)
            add("tungstenSafeguard", buildTungstenSafeguardJson(
                runCatching { TungstenEngine.safeguardSnapshot() }.getOrElse {
                    TungstenSafeguardSnapshot(
                        tripped = false,
                        consecutiveFailures = 0,
                        totalTrips = 0,
                        lastFailureReason = null,
                        lastFailureAtMs = 0L,
                        circuitRemainingTicks = 0,
                    )
                },
            ))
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
                        addFiniteDouble("msPerSecond", cost.msPerSecond)
                        addProperty("calls", cost.calls)
                    })
                }
            })
            add("quarantined", JsonObject().apply {
                EngineGuard.quarantined.forEach { (module, reason) -> addProperty(module, reason) }
            })
        })

        add("serverContext", buildServerContextJson(ServerObserver.serverContext))
        add("hudComponents", buildHudComponentsJson())
    }
}

private fun JsonObject.addFiniteFloat(key: String, value: Float) {
    if (value.isFinite()) addProperty(key, value)
}

private fun JsonObject.addFiniteDouble(key: String, value: Double) {
    if (value.isFinite()) addProperty(key, value)
}

private fun vec3ToJson(v: Vec3): JsonObject = JsonObject().apply {
    addFiniteDouble("x", v.x)
    addFiniteDouble("y", v.y)
    addFiniteDouble("z", v.z)
}

private fun buildSmartSnapshotJson(snap: SmartContextSnapshot): JsonObject = JsonObject().apply {
    addProperty("tick", snap.tick)
    addProperty("timestampMs", snap.timestampMs)
    addProperty("inWorld", snap.inWorld)
    addProperty("creativeOrSpectator", snap.creativeOrSpectator)
    addFiniteFloat("health", snap.health)
    addFiniteFloat("maxHealth", snap.maxHealth)
    addFiniteFloat("absorption", snap.absorption)
    addFiniteFloat("effectiveHealth", snap.effectiveHealth)
    addProperty("foodLevel", snap.foodLevel)
    addFiniteFloat("saturation", snap.saturation)
    addProperty("airSupply", snap.airSupply)
    addProperty("maxAirSupply", snap.maxAirSupply)
    addProperty("isUnderWater", snap.isUnderWater)
    addProperty("isInWater", snap.isInWater)
    addProperty("isInLava", snap.isInLava)
    addProperty("isOnFire", snap.isOnFire)
    addProperty("hasFireResistance", snap.hasFireResistance)
    addProperty("isInWall", snap.isInWall)
    addFiniteFloat("freezingFraction", snap.freezingFraction)
    addProperty("hasPoison", snap.hasPoison)
    addProperty("hasWither", snap.hasWither)
    addProperty("isFallFlying", snap.isFallFlying)
    addProperty("fallHeight", snap.fallHeight)
    addProperty("waterBelow", snap.waterBelow)
    addProperty("fallVoidImminent", snap.fallVoidImminent)
    snap.lowestArmorDurabilityPct?.let { addProperty("lowestArmorDurabilityPct", it) }
    snap.elytraDurabilityRemaining?.let { addProperty("elytraDurabilityRemaining", it) }
    addProperty("nearbyHostilePlayers", snap.nearbyHostilePlayers)
    addProperty("nearbyHostileMobs", snap.nearbyHostileMobs)
    snap.nearestCreeperFuseDist?.let { addFiniteDouble("nearestCreeperFuseDist", it) }
    snap.nearestCreeperPos?.let { add("nearestCreeperPos", vec3ToJson(it)) }
    snap.nearestArmedExplosiveDist?.let { addFiniteDouble("nearestArmedExplosiveDist", it) }
    snap.nearestExplosivePos?.let { add("nearestExplosivePos", vec3ToJson(it)) }
    addProperty("predictedLethal", snap.predictedLethal)
    addFiniteDouble("predictedDamage", snap.predictedDamage)
    add("predictedReasons", JsonArray().apply { snap.predictedReasons.forEach(::add) })
}

private fun buildSurvivalStatusJson(status: SurvivalStatusSnapshot): JsonObject = JsonObject().apply {
    addProperty("enabled", status.enabled)
    status.activeAction?.let { addProperty("activeAction", it) }
    status.reason?.let { addProperty("reason", it) }
    addProperty("tungstenSynced", status.tungstenSynced)
    addProperty("rescueFeasible", status.rescueFeasible)
    addProperty("rescuesCompleted", status.rescuesCompleted)
    status.lastAction?.let { addProperty("lastAction", it) }
    addProperty("lastActionAtMs", status.lastActionAtMs)
}

private fun buildResourceLeasesJson(): JsonArray = JsonArray().apply {
    for (lease in ConflictMonitor.leases.activeLeases()) {
        add(JsonObject().apply {
            addProperty("resource", lease.resource.name)
            addProperty("owner", lease.owner)
            addProperty("priority", lease.priority.name)
            addProperty("priorityRank", lease.priority.rank)
            addProperty("reason", lease.reason)
            addProperty("acquiredTick", lease.acquiredTick)
            addProperty("expiresAtTick", lease.expiresAtTick)
        })
    }
}

private fun buildTungstenSafeguardJson(guard: TungstenSafeguardSnapshot): JsonObject = JsonObject().apply {
    addProperty("tripped", guard.tripped)
    addProperty("consecutiveFailures", guard.consecutiveFailures)
    addProperty("totalTrips", guard.totalTrips)
    guard.lastFailureReason?.let { addProperty("lastFailureReason", it) }
    addProperty("lastFailureAtMs", guard.lastFailureAtMs)
    addProperty("circuitRemainingTicks", guard.circuitRemainingTicks)
}

private fun buildGoalPlannerStatusJson(status: GoalStatusSnapshot): JsonObject = JsonObject().apply {
    status.sessionId?.let { addProperty("sessionId", it) }
    status.source?.let { addProperty("source", it.name) }
    addProperty("state", status.state.name)
    addProperty("running", GoalTaskManager.isRunning())
    addProperty("goalLabel", status.goalLabel)
    status.activeStepLabel?.let { addProperty("activeStepLabel", it) }
    status.activeStepDetail?.let { addProperty("activeStepDetail", it) }
    addProperty("completedSteps", status.completedSteps)
    addProperty("totalSteps", status.totalSteps)
    addProperty("survivalPauseCount", status.survivalPauseCount)
    addProperty("replanCount", status.replanCount)
    addProperty("temporaryWorkstationCount", status.temporaryWorkstations.size)
    status.lastError?.let { addProperty("lastError", it) }
    addProperty("startedAtMs", status.startedAtMs)
    addProperty("updatedAtMs", status.updatedAtMs)
}

internal fun buildServerContextJson(ctx: ServerContextSnapshot = ServerObserver.serverContext): JsonObject =
    JsonObject().apply {
        val liveLocked = OpSecHardenedLock.isLocked
        val liveOverridden = OpSecHardenedLock.isSessionOverridden
        val lockActive = !liveOverridden && (liveLocked || ctx.hardenedLockActive)
        val lockOverridden = liveOverridden || (!liveLocked && ctx.hardenedLockOverridden)
        val lockReason = if (lockActive) {
            OpSecHardenedLock.lockReason()
                ?: "Client is locked to passive overlays due to Hardened Anti-Cheat posture; " +
                "human must run .mb opsec override on to unlock"
        } else {
            null
        }
        addProperty("endpointKey", ctx.endpointKey)
        addProperty("sessionTransferEpoch", ctx.sessionTransferEpoch)
        addProperty("isSingleplayer", ctx.isSingleplayer)
        addProperty("inferredSoftware", ctx.inferredSoftware.name)
        addProperty("rawBrand", ctx.rawBrand)
        addProperty("brandSpoofSuspected", ctx.brandSpoofSuspected)
        addProperty("serverVersion", ctx.serverVersion)
        addProperty("onlineMode", ctx.onlineMode)
        addProperty("enforcesSecureChat", ctx.enforcesSecureChat)
        addProperty("posture", ctx.posture.name)
        addProperty("hardenedLockActive", lockActive)
        addProperty("hardenedLockOverridden", lockOverridden)
        addProperty("lockReason", lockReason)
        addProperty("officialAccount", ctx.officialAccount)
        addProperty("accountProfile", ctx.accountProfile.name)
        addFiniteDouble("pingsPerSecond", ctx.pingAnalysis.pingsPerSecond)
        addProperty("hasInterleavedDualStream", ctx.pingAnalysis.hasInterleavedDualStream)
        addProperty("activeTransactionAcDetected", ctx.pingAnalysis.activeTransactionAcDetected)
        addProperty("detectedAntiCheat", ctx.detectedAntiCheat)
        addProperty("enchantMode", ctx.enchantMode)
        add("opSecCounters", buildOpSecCountersJson(ctx.blockedProbes))
        addProperty("capturedAtMs", ctx.capturedAtMs)
    }

private fun buildOpSecCountersJson(counters: OpSecCountersSnapshot): JsonObject = JsonObject().apply {
    addProperty("strippedKnownPacks", counters.strippedKnownPacks)
    addProperty("blockedChannels", counters.blockedChannels)
    addProperty("rewrittenChannelPayloads", counters.rewrittenChannelPayloads)
    addProperty("blockedSsrfUrls", counters.blockedSsrfUrls)
    addProperty("isolatedCachePaths", counters.isolatedCachePaths)
    addProperty("isolatedCookies", counters.isolatedCookies)
    addProperty("blockedCookies", counters.blockedCookies)
    addProperty("sandboxedTranslations", counters.sandboxedTranslations)
    addProperty("suppressedChatSessions", counters.suppressedChatSessions)
    addProperty("blockedTelemetryEvents", counters.blockedTelemetryEvents)
    addProperty("guardedDialogs", counters.guardedDialogs)
}

private fun buildHudComponentsJson(): JsonObject = JsonObject().apply {
    addProperty("elytraTelemetry", ElytraTelemetryHudComponent.enabled)
    addProperty("gameStatsDashboard", GameStatsDashboardHudComponent.enabled)
    addProperty("durabilityStatus", DurabilityStatusHudComponent.enabled)
    addProperty("unifiedModules", net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.UnifiedModulesHudComponent.enabled)
    addProperty("antiCheatDiagnostics", net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein.AntiCheatDiagnosticsHudComponent.enabled)
    addProperty("smart", SmartAutomationHudComponent.enabled)
    addProperty("goalProgress", GoalProgressHudComponent.enabled)
    addProperty("serverContext", ServerContextHudComponent.enabled)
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
        add("hudComponents", buildHudComponentsJson())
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
