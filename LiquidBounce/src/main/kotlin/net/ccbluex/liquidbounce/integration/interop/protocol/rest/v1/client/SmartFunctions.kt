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

import com.google.gson.JsonObject
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.config.ModulesConfigSaver
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartAutomation
import net.ccbluex.liquidbounce.frankenstein.smart.automation.SmartSwitches
import net.ccbluex.liquidbounce.frankenstein.smart.automation.nonBooleanFields
import net.ccbluex.liquidbounce.frankenstein.smart.automation.smartUpdateFrom
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

// GET /api/v1/client/smart/automation
private fun Route.getAutomation() = get("/automation") {
    call.respond(withContext(Dispatchers.Minecraft) { SmartAutomation.view() })
}

// PUT /api/v1/client/smart/automation
// The update is applied whole or not at all: a value that is not true or false is refused before
// anything is applied, and SmartSwitches.apply decides the rest on the game thread, where it also
// refuses switching on an unsafe feature while the master is off. Each refusal answers 400.
private fun Route.putAutomation() = put("/automation") {
    val body = call.receive<JsonObject>()
    val update = smartUpdateFrom(body)
        ?: call.badRequest("Smart automation needs true or false: ${nonBooleanFields(body).joinToString(", ")}")
    val (refusal, view) = withContext(Dispatchers.Minecraft) {
        val refusal = SmartSwitches.apply(update)
        refusal to SmartAutomation.view()
    }
    if (refusal != null) call.badRequest(refusal)
    ModulesConfigSaver.requestSave()
    call.respond(view)
}

internal fun Route.smartRoutes() = route("/smart") {
    getAutomation()
    putAutomation()
}
