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

@file:Suppress("MatchingDeclarationName")

package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.client

import com.google.gson.JsonParser
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.frankenstein.scripts.ScriptManager
import net.ccbluex.liquidbounce.frankenstein.scripts.ScriptRuntimeEngine
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.integration.interop.internalServerError
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import java.io.IOException
import java.nio.file.InvalidPathException

internal data class ScriptToggleRequest(
    val name: String? = null,
    val enabled: Boolean? = null,
)

@Suppress("CognitiveComplexMethod")
internal fun Route.scriptRoutes() = route("/scripts") {
    get {
        call.respond(ScriptManager.snapshot())
    }

    post("/reload") {
        val updated = runOnClientThreadIfPresent {
            ScriptManager.reloadAll()
        }
        call.respond(updated)
    }

    post("/toggle") {
        val body = receiveToggleRequestOrBadRequest(call)
        val name = body.name?.trim()?.takeIf(String::isNotEmpty)
            ?: call.badRequest("Field 'name' must be a non-empty string")
        val enabled = body.enabled
            ?: call.badRequest("Field 'enabled' must be a boolean")

        val updated = try {
            runOnClientThreadIfPresent {
                ScriptManager.setScriptEnabled(name, enabled)
            }
        } catch (ex: IllegalArgumentException) {
            call.badRequest(ex.message ?: "Unknown script '$name'")
        } catch (ex: InvalidPathException) {
            call.badRequest(ex.message ?: "Invalid script name '$name'")
        } catch (ex: IOException) {
            call.internalServerError("Failed to toggle script '$name': ${ex.message ?: ex.javaClass.simpleName}")
        }
        call.respond(updated)
    }

    post("/example") {
        val requestedName = parseOptionalStarterName(call)
        val updated = try {
            runOnClientThreadIfPresent {
                ScriptManager.createStarterScript(requestedName ?: ScriptRuntimeEngine.DEFAULT_STARTER_SCRIPT_NAME)
            }
        } catch (ex: IllegalArgumentException) {
            call.badRequest(ex.message ?: "Invalid starter script name")
        } catch (ex: InvalidPathException) {
            call.badRequest(ex.message ?: "Invalid starter script path")
        } catch (ex: IOException) {
            call.internalServerError(
                "Failed to create starter script: ${ex.message ?: ex.javaClass.simpleName}",
            )
        }
        call.respond(updated)
    }
}

private suspend fun <T> runOnClientThreadIfPresent(block: () -> T): T =
    if (NullableBypass.mc() != null) {
        withContext(Dispatchers.Minecraft) { block() }
    } else {
        block()
    }

private suspend fun receiveToggleRequestOrBadRequest(call: ApplicationCall): ScriptToggleRequest =
    try {
        call.receive<ScriptToggleRequest>()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        call.badRequest("Invalid script toggle request body")
    }

private suspend fun parseOptionalStarterName(call: ApplicationCall): String? {
    val raw = try {
        call.receiveText().trim()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        ""
    }
    if (raw.isEmpty()) return null
    val parsed = runCatching { JsonParser.parseString(raw) }.getOrNull()
    val nameEl = parsed?.takeIf { it.isJsonObject }?.asJsonObject?.get("name")
    return nameEl
        ?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }
        ?.asString
        ?.trim()
        ?.takeIf(String::isNotEmpty)
}
