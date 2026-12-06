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

import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.frankenstein.anticheat.AdaptStrictness
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatProfile
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatService
import net.ccbluex.liquidbounce.frankenstein.anticheat.AntiCheatStatusDto
import net.ccbluex.liquidbounce.frankenstein.anticheat.HygienePatch
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.utils.client.NullableBypass
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft

internal data class AntiCheatHygienePatchRequest(
    val dedupSlot: Boolean? = null,
    val rotationSanitizer: Boolean? = null,
    val actionOrderGuard: Boolean? = null,
    val setbackSettle: Boolean? = null,
    val timerBudgetGuard: Boolean? = null,
)

internal data class AntiCheatConfigRequest(
    val adaptEnabled: Boolean? = null,
    val manualProfile: String? = null,
    val strictness: String? = null,
    val hygiene: AntiCheatHygienePatchRequest? = null,
    val autoResumeCooldownSec: Int? = null,
)

internal data class AntiCheatExemptRequest(
    val module: String? = null,
    val exempt: Boolean? = null,
)

internal fun applyAntiCheatConfigRequest(request: AntiCheatConfigRequest): AntiCheatStatusDto {
    val parsedProfile = request.manualProfile?.let { raw ->
        val parsed = AntiCheatProfile.fromCliName(raw)
        require(parsed != null && parsed != AntiCheatProfile.UNKNOWN) {
            "Unknown anti-cheat profile '$raw'."
        }
        parsed
    }
    val parsedStrictness = request.strictness?.let { raw ->
        AdaptStrictness.fromCliName(raw)
            ?: throw IllegalArgumentException(
                "Unknown strictness '$raw'. Expected: conservative, balanced, loose",
            )
    }
    val hygienePatch = request.hygiene?.let { patch ->
        HygienePatch(
            dedupSlot = patch.dedupSlot,
            rotationSanitizer = patch.rotationSanitizer,
            actionOrderGuard = patch.actionOrderGuard,
            setbackSettle = patch.setbackSettle,
            timerBudgetGuard = patch.timerBudgetGuard,
        )
    }
    return AntiCheatService.updateConfig(
        adaptEnabled = request.adaptEnabled,
        manualProfile = parsedProfile,
        strictness = parsedStrictness,
        hygienePatch = hygienePatch,
        autoResumeCooldownSec = request.autoResumeCooldownSec,
    )
}

internal fun Route.antiCheatRoutes() = route("/anticheat") {
    get("/status") {
        val status = runOnRenderIfLive { AntiCheatService.statusPayload() }
        call.respond(status)
    }

    post("/config") {
        val body = receiveJsonOrBadRequest<AntiCheatConfigRequest>(
            call = call,
            reason = "Invalid anti-cheat config request body",
        )
        val updated = try {
            runOnRenderIfLive { applyAntiCheatConfigRequest(body) }
        } catch (e: IllegalArgumentException) {
            call.badRequest(e.message ?: "Invalid anti-cheat configuration")
        }
        call.respond(updated)
    }

    post("/restore") {
        val restored = runOnRenderIfLive { AntiCheatService.restoreAll() }
        call.respond(restored)
    }

    post("/exempt") {
        val body = receiveJsonOrBadRequest<AntiCheatExemptRequest>(
            call = call,
            reason = "Invalid anti-cheat exempt request body",
        )
        val moduleName = body.module?.trim()?.takeIf(String::isNotEmpty)
            ?: call.badRequest("Missing non-empty 'module' field")
        val exemptFlag = body.exempt
            ?: call.badRequest("Missing boolean 'exempt' field")
        val updated = try {
            runOnRenderIfLive { AntiCheatService.setExempt(moduleName, exemptFlag) }
        } catch (e: IllegalArgumentException) {
            call.badRequest(e.message ?: "Invalid exempt request")
        }
        call.respond(updated)
    }

    post("/probe") {
        AntiCheatService.probePlugins()
        val status = runOnRenderIfLive { AntiCheatService.statusPayload() }
        call.respond(status)
    }
}

private suspend inline fun <T> runOnRenderIfLive(crossinline block: () -> T): T =
    if (NullableBypass.mc() != null) {
        withContext(Dispatchers.Minecraft) { block() }
    } else {
        block()
    }

private suspend inline fun <reified T : Any> receiveJsonOrBadRequest(
    call: ApplicationCall,
    reason: String,
): T = try {
    call.receive<T>()
} catch (ce: CancellationException) {
    throw ce
} catch (_: Exception) {
    call.badRequest(reason)
}
