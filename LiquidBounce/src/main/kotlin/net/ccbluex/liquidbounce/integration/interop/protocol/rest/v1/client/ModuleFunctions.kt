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
@file:Suppress("TooManyFunctions")

package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import io.ktor.http.HttpMethod
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.httpMethod
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.config.ConfigSystem
import net.ccbluex.liquidbounce.config.autoconfig.AutoConfig
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.features.module.ModuleManager.modulesConfig
import net.ccbluex.liquidbounce.config.ModulesConfigSaver
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.respondJsonWriter
import net.ccbluex.liquidbounce.integration.interop.ClientInteropServer
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.integration.interop.forbidden
import net.ccbluex.liquidbounce.utils.client.logger
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import org.apache.commons.io.input.CharSequenceReader

import net.ccbluex.liquidbounce.frankenstein.bridge.MeteorModuleAdapter
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstHackAdapter
import net.ccbluex.liquidbounce.features.module.ModuleEngine
import net.ccbluex.liquidbounce.frankenstein.modules.SmartModulesManager

private fun ClientModule.toJsonObject() = JsonObject().apply {
    addProperty("name", name)
    addProperty("category", category.tag)
    add("keyBind", interopGson.toJsonTree(bind))
    addProperty("enabled", enabled)
    addProperty("description", description.get())
    addProperty("tag", this@toJsonObject.tag)
    addProperty("hidden", hidden)
    add("aliases", interopGson.toJsonTree(aliases))
    val module = this@toJsonObject
    val isCev = module is WurstHackAdapter && module.isCev
    addProperty(
        "engine",
        ModuleEngine.of(
            isMeteor = module is MeteorModuleAdapter,
            isWurst = module is WurstHackAdapter,
            isCev = isCev,
            isThunder = module.isThunder,
            isAnubis = module.isAnubis,
        ).id,
    )
    if (isCev) {
        addProperty("isCev", true)
    }
    if (this@toJsonObject.isThunder) {
        addProperty("isThunder", true)
    }
    if (this@toJsonObject.isAnubis) {
        addProperty("isAnubis", true)
    }
    if (SmartModulesManager.isSmartActive(this@toJsonObject)) {
        addProperty("isSmart", true)
    }
    addProperty("hasSettings", inner.any { it.name != "Bind" && it.name != "Hidden" })
}

// GET /api/v1/client/modules
private fun Route.getModules() = get {
    val mods = JsonArray(ModuleManager.size)
    for (module in ModuleManager) {
        mods.add(module.toJsonObject())
    }
    call.respond(mods)
}

// GET /api/v1/client/modules/active
private fun Route.getActiveModules() = get("/active") {
    val mods = JsonArray()
    for (module in ModuleManager) {
        if (module.enabled && !module.hidden) {
            mods.add(module.toJsonObject())
        }
    }
    call.respond(mods)
}

// GET /api/v1/client/module/{name}
private fun Route.getModule() = get("/module/{name}") {
    val name = call.parameters["name"] ?: call.forbidden("Module not found")
    val module = ModuleManager[name] ?: call.forbidden("Module not found")

    call.respond(module.toJsonObject())
}

// POST /api/v1/client/modules/toggle
private fun Route.toggleModulePost() = post {
    call.receive<ModuleRequest>().handle(call)
}

// PUT /api/v1/client/modules/toggle
private fun Route.toggleModulePut() = put {
    call.receive<ModuleRequest>().handle(call)
}

// DELETE /api/v1/client/modules/toggle
private fun Route.toggleModuleDelete() = delete {
    call.receive<ModuleRequest>().handle(call)
}

// GET /api/v1/client/modules/settings
private fun Route.getSettings() = get {
    val name = call.queryParameters["name"] ?: call.badRequest("Missing parameter 'name'")
    val module = ModuleManager[name] ?: call.forbidden("Module '$name' not found")
    call.respond(ConfigSystem.serializeValueGroup(module, gson = interopGson))
}

// PUT /api/v1/client/modules/settings
private fun Route.putSettings() = put {
    val name = call.queryParameters["name"] ?: call.badRequest("Missing parameter 'name'")
    val module = ModuleManager[name] ?: call.forbidden("Module '$name' not found")
    withContext(Dispatchers.Minecraft) {
        // Values not saved to the file (mirrors of other systems' settings) are still set from the UI
        ConfigSystem.deserializeValueGroup(module, CharSequenceReader(call.receiveText()), includeTransient = true)
        // One write per burst: sliders and text fields send a change per step
        ModulesConfigSaver.requestSave()

        call.respond(io.ktor.http.HttpStatusCode.NoContent)
    }
}

// POST /api/v1/client/modules/panic
private fun Route.postPanic() = post("/panic") { withContext(Dispatchers.Minecraft) {
    AutoConfig.withLoading {
        runCatching {
            for (module in ModuleManager) {
                if (module.category == ModuleCategories.RENDER) {
                    continue
                }

                module.enabled = false
            }

            ConfigSystem.store(modulesConfig)
        }.onFailure {
            logger.error("Failed to panic disable modules", it)
        }
    }

    call.respond(io.ktor.http.HttpStatusCode.NoContent)
} }

@JvmRecord
private data class ModuleRequest(val name: String, val enabled: Boolean? = null) {
    suspend fun handle(call: ApplicationCall) {
        val module = ModuleManager[this.name] ?: call.forbidden("Module '${this.name}' not found")
        val supposedNew = enabled ?: when (call.request.httpMethod) {
            HttpMethod.Put -> true
            HttpMethod.Delete -> false
            else -> !module.enabled
        }
        val enabledAfter = withContext(Dispatchers.Minecraft) {
            if (module.enabled != supposedNew) {
                try {
                    module.enabled = supposedNew
                    net.ccbluex.liquidbounce.frankenstein.interconnect.InterconnectManager.onModuleToggled(module.name, supposedNew)
                    ModulesConfigSaver.requestSave()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    logger.error("Failed to toggle module ${this@ModuleRequest.name}", e)
                }
            }
            module.enabled
        }
        // The state after the request: a module can refuse (not in a world, opens a screen instead)
        call.respondJsonWriter {
            beginObject()
            name("name").value(module.name)
            name("enabled").value(enabledAfter)
            endObject()
        }
    }
}

// GET /api/v1/client/modules/categories
private fun Route.getCategories() = get("/categories") {
    call.respond(JsonArray().apply {
        ModuleCategories.entries.forEach { category ->
            add(JsonObject().apply {
                addProperty("name", category.tag)
                addProperty("icon", category.icon?.let { "${ClientInteropServer.url}/api/v1/client/resource?id=$it" })
            })
        }
    })
}

internal fun Route.moduleRoutes() {
    route("/modules") {
        getModules()
        getActiveModules()
        getCategories()
        route("/toggle") {
            toggleModulePut()
            toggleModuleDelete()
            toggleModulePost()
        }
        route("/settings") {
            getSettings()
            putSettings()
        }
        postPanic()
    }
    getModule()
}
