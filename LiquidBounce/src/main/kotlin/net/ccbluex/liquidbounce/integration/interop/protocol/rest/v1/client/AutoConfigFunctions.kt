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
package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.frankenstein.autoconfig.AutoConfigProfileId
import net.ccbluex.liquidbounce.frankenstein.autoconfig.AutoConfigurator
import net.ccbluex.liquidbounce.frankenstein.autoconfig.ConflictResolutionEngine
import net.ccbluex.liquidbounce.frankenstein.smart.ConflictMonitor
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

private data class ApplyAutoConfigRequest(val profileId: String? = null)

private data class ResolveConflictRequest(
    val resource: String? = null,
    val keepModule: String? = null,
    val all: Boolean = false,
)

private fun buildAutoConfigPayload(): JsonObject {
    val rec = AutoConfigurator.recommend()
    return JsonObject().apply {
        addProperty("contextSummary", AutoConfigurator.currentContextSummary())
        addProperty("activeProfileId", AutoConfigurator.activeProfileId?.slug)
        addProperty("canUndo", AutoConfigurator.canUndo)
        add("recommendation", JsonObject().apply {
            addProperty("profileId", rec.profileId.slug)
            addProperty("title", rec.profileId.title)
            addProperty("badge", rec.profileId.badge)
            addProperty("reason", rec.reason)
            addProperty("honestyNote", rec.honestyNote)
            add("advisories", JsonArray().apply { rec.advisories.forEach(::add) })
        })
        add("profiles", JsonArray().apply {
            for (profile in AutoConfigProfileId.entries) {
                add(JsonObject().apply {
                    addProperty("id", profile.slug)
                    addProperty("title", profile.title)
                    addProperty("badge", profile.badge)
                    addProperty("summary", profile.summary)
                    addProperty("bestFor", profile.bestFor)
                    addProperty("honestyNote", profile.honestyNote)
                    addProperty("humanRotations", profile.humanRotations)
                    add("modulesToEnable", JsonArray().apply { profile.modulesToEnable.forEach(::add) })
                    add("modulesToDisable", JsonArray().apply { profile.modulesToDisable.forEach(::add) })
                })
            }
        })
        add("conflicts", JsonArray().apply {
            for (conflict in ConflictMonitor.conflicts) {
                val plan = ConflictResolutionEngine.planResolution(conflict, keepModule = null)
                add(JsonObject().apply {
                    addProperty("resource", conflict.resource.name)
                    addProperty("resourceLabel", conflict.resource.displayName)
                    addProperty("effect", conflict.resource.effect)
                    addProperty("suggestedKeep", plan.keptModule)
                    add("modules", JsonArray().apply { conflict.modules.forEach(::add) })
                })
            }
        })
        add("keybindConflicts", JsonArray().apply {
            for (kc in ConflictMonitor.keybindConflicts) {
                add(JsonObject().apply {
                    addProperty("key", kc.key)
                    addProperty("togglesTwice", kc.togglesTwice)
                    add("bindings", JsonArray().apply { kc.bindings.forEach(::add) })
                })
            }
        })
    }
}

// GET /api/v1/client/autoconfig
private fun Route.getAutoConfig() = get {
    call.respond(buildAutoConfigPayload())
}

// POST /api/v1/client/autoconfig/apply
private fun Route.postApplyAutoConfig() = post("/apply") {
    val req = runCatching { call.receive<ApplyAutoConfigRequest>() }.getOrDefault(ApplyAutoConfigRequest())
    val target = when {
        req.profileId.isNullOrBlank() || req.profileId.equals("recommended", ignoreCase = true) ->
            AutoConfigurator.recommend().profileId
        else -> AutoConfigProfileId.bySlug(req.profileId)
            ?: call.badRequest("Unknown setup profile '${req.profileId}'")
    }

    val result = withContext(Dispatchers.Minecraft) {
        AutoConfigurator.applyProfile(target)
    }

    call.respond(JsonObject().apply {
        addProperty("applied", result.applied)
        addProperty("profileId", result.profileId.slug)
        addProperty("enabledCount", result.enabledCount)
        addProperty("disabledCount", result.disabledCount)
        addProperty("canUndo", result.canUndo)
        addProperty("message", result.message)
        add("state", buildAutoConfigPayload())
    })
}

// POST /api/v1/client/autoconfig/undo
private fun Route.postUndoAutoConfig() = post("/undo") {
    val result = withContext(Dispatchers.Minecraft) {
        AutoConfigurator.undo()
    }
    call.respond(JsonObject().apply {
        addProperty("restored", result.restored)
        addProperty("restoredModuleCount", result.restoredModuleCount)
        addProperty("message", result.message)
        add("state", buildAutoConfigPayload())
    })
}

// POST /api/v1/client/autoconfig/resolve-conflict
private fun Route.postResolveConflict() = post("/resolve-conflict") {
    val req = runCatching { call.receive<ResolveConflictRequest>() }.getOrDefault(ResolveConflictRequest())
    val result = withContext(Dispatchers.Minecraft) {
        if (req.all || req.resource.isNullOrBlank()) {
            ConflictResolutionEngine.applyAllResolutions()
        } else {
            val resource = ConflictMonitor.Resource.entries.firstOrNull {
                it.name.equals(req.resource, ignoreCase = true) ||
                    it.displayName.equals(req.resource, ignoreCase = true)
            } ?: call.badRequest("Unknown conflict resource '${req.resource}'")
            ConflictResolutionEngine.applyResolution(resource, req.keepModule)
        }
    }
    call.respond(JsonObject().apply {
        addProperty("resolved", result.resolved)
        addProperty("clearedMeteorKeybinds", result.clearedMeteorKeybinds)
        addProperty("message", result.message)
        add("keptModules", JsonArray().apply { result.keptModules.forEach(::add) })
        add("disabledModules", JsonArray().apply { result.disabledModules.forEach(::add) })
        add("state", buildAutoConfigPayload())
    })
}

internal fun Route.autoConfigRoutes() = route("/autoconfig") {
    getAutoConfig()
    postApplyAutoConfig()
    postUndoAutoConfig()
    postResolveConflict()
}
