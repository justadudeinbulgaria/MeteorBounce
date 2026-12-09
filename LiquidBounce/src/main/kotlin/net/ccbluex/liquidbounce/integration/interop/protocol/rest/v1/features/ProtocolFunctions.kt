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

package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.features

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleProtocolAutoAdapter
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleProtocolCompatGuard
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.integration.interop.notFound
import net.ccbluex.liquidbounce.integration.interop.serviceUnavailable
import net.ccbluex.liquidbounce.utils.client.defaultProtocolVersion
import net.ccbluex.liquidbounce.utils.client.getProtocolEntries
import net.ccbluex.liquidbounce.utils.client.getVfpSettingsSnapshot
import net.ccbluex.liquidbounce.utils.client.protocolVersion
import net.ccbluex.liquidbounce.utils.client.selectProtocolVersion
import net.ccbluex.liquidbounce.utils.client.triggerVfpSettingButton
import net.ccbluex.liquidbounce.utils.client.updateVfpSetting
import net.ccbluex.liquidbounce.utils.client.usesViaFabricPlus
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

// GET /api/v1/client/protocols
private fun Route.getProtocols() = get {
    val includeLegacy = call.request.queryParameters["includeLegacy"]?.toBooleanStrictOrNull() ?: false
    call.respond(getProtocolEntries(includeLegacy))
}

// GET /api/v1/client/protocols/protocol
private fun Route.getProtocol() = get { call.respond(protocolVersion) }

// PUT /api/v1/client/protocols/protocol
private fun Route.putProtocol() = put {
    data class ProtocolRequest(val version: Int, val name: String? = null)

    if (!usesViaFabricPlus) {
        call.serviceUnavailable("ViaFabricPlus is not loaded")
    }

    val protocolRequest = call.receive<ProtocolRequest>()
    try {
        withContext(Dispatchers.Minecraft) {
            selectProtocolVersion(protocolRequest.version, protocolRequest.name)
        }
    } catch (ex: IllegalArgumentException) {
        call.badRequest(ex.message ?: "Invalid protocol version")
    }
    call.respond(HttpStatusCode.NoContent)
}

// DELETE /api/v1/client/protocols/protocol
private fun Route.deleteProtocol() = delete {
    if (!usesViaFabricPlus) {
        call.serviceUnavailable("ViaFabricPlus is not loaded")
    }

    withContext(Dispatchers.Minecraft) {
        selectProtocolVersion(defaultProtocolVersion.version, defaultProtocolVersion.name)
    }
    call.respond(HttpStatusCode.NoContent)
}

// GET /api/v1/client/protocols/active
private fun Route.getActiveProtocol() = get("/active") {
    call.respond(ModuleProtocolAutoAdapter.activeProtocolSnapshot())
}

// GET /api/v1/client/protocols/settings
private fun Route.getProtocolSettings() = get {
    call.respond(getVfpSettingsSnapshot())
}

// PUT /api/v1/client/protocols/settings
private fun Route.putProtocolSettings() = put {
    data class SettingUpdateRequest(
        val groupId: String,
        val key: String,
        val booleanValue: Boolean? = null,
        val indexValue: Int? = null,
    )

    if (!usesViaFabricPlus) {
        call.serviceUnavailable("ViaFabricPlus is not loaded")
    }

    val req = call.receive<SettingUpdateRequest>()
    val updated = try {
        withContext(Dispatchers.Minecraft) {
            updateVfpSetting(
                groupId = req.groupId,
                key = req.key,
                booleanValue = req.booleanValue,
                indexValue = req.indexValue,
            )
        }
    } catch (ex: IllegalArgumentException) {
        call.badRequest(ex.message ?: "Invalid ViaFabricPlus setting value")
    } ?: call.notFound("/protocols/settings", "Setting '${req.groupId}/${req.key}' not found")

    call.respond(updated)
}

// POST /api/v1/client/protocols/settings/button
private fun Route.postProtocolSettingButton() = post("/button") {
    data class SettingButtonRequest(
        val groupId: String,
        val key: String,
    )

    if (!usesViaFabricPlus) {
        call.serviceUnavailable("ViaFabricPlus is not loaded")
    }

    val req = call.receive<SettingButtonRequest>()
    val triggered = withContext(Dispatchers.Minecraft) {
        triggerVfpSettingButton(req.groupId, req.key)
    }
    if (!triggered) {
        call.notFound("/protocols/settings/button", "Button setting '${req.groupId}/${req.key}' not found")
    }
    call.respond(HttpStatusCode.NoContent)
}

// GET /api/v1/client/protocols/compat
private fun Route.getProtocolCompat() = get("/compat") {
    call.respond(ModuleProtocolCompatGuard.currentReport())
}

internal fun Route.protocolRoutes() = route("/protocols") {
    getProtocols()
    getActiveProtocol()
    getProtocolCompat()
    route("/protocol") {
        getProtocol()
        putProtocol()
        deleteProtocol()
    }
    route("/settings") {
        getProtocolSettings()
        putProtocolSettings()
        postProtocolSettingButton()
    }
}
