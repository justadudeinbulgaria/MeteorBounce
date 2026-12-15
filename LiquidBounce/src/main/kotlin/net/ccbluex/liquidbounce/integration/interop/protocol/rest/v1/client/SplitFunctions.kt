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

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.request.receiveText
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.coroutines.CancellationException
import net.ccbluex.liquidbounce.config.gson.fileGson
import net.ccbluex.liquidbounce.config.gson.interopGson
import net.ccbluex.liquidbounce.frankenstein.split.SplitClientManager
import net.ccbluex.liquidbounce.frankenstein.split.SplitLayout
import net.ccbluex.liquidbounce.frankenstein.split.SplitLaunchRequest
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerAuth
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerCommand
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerPairRequest
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerRegisterRequest
import net.ccbluex.liquidbounce.frankenstein.split.SplitPeerTelemetry
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.integration.interop.forbidden

internal data class SplitLayoutUpdateRequest(
    val layout: SplitLayout = SplitLayout.SIDE_BY_SIDE_50_50,
    val swapSides: Boolean = false,
    val borderless: Boolean = false,
    val focusFollowsAudio: Boolean = true,
    val focusSwapKey: String? = null,
)

internal data class SplitJoinCurrentRequest(
    val openLocalLanIfSingleplayer: Boolean = false,
)

internal data class SplitPairRedeemRequest(
    val primaryPort: Int,
    val code: String,
)

internal data class SplitCloseRequest(
    val killProcess: Boolean = true,
)

/**
 * Browser / UI REST endpoints mounted under `/api/v1/client/split` and protected by standard
 * `ClientInteropServer` `lb_code` auth.
 */
internal fun Route.splitUiRoutes() = route("/split") {
    getSplitStatus()
    postSplitLaunch()
    putSplitLayout()
    postSplitSwapFocus()
    postSplitJoinCurrent()
    postSplitVaultLogin()
    postSplitCommand()
    postSplitPairCreate()
    postSplitPairRedeem()
    postSplitClose()
}

private fun Route.getSplitStatus() = get("/status") {
    call.respond(SplitClientManager.statusSnapshot())
}

private fun Route.postSplitLaunch() = post("/launch") {
    val req = receiveOrBadRequest<SplitLaunchRequest>(call, "Invalid split launch request")
    val snapshot = try {
        SplitClientManager.launchSecondary(req)
    } catch (e: IllegalArgumentException) {
        call.badRequest(e.message ?: "Invalid split launch parameters")
    } catch (e: IllegalStateException) {
        call.forbidden(e.message ?: "Cannot launch split client")
    }
    call.respond(snapshot)
}

private fun Route.putSplitLayout() = put("/layout") {
    val req = receiveOrBadRequest<SplitLayoutUpdateRequest>(call, "Invalid split layout request")
    val snapshot = try {
        SplitClientManager.updateLayout(
            layout = req.layout,
            swapSides = req.swapSides,
            borderless = req.borderless,
            focusFollowsAudio = req.focusFollowsAudio,
            focusSwapKey = req.focusSwapKey,
        )
    } catch (e: IllegalArgumentException) {
        call.badRequest(e.message ?: "Invalid split layout parameters")
    }
    call.respond(snapshot)
}

private fun Route.postSplitSwapFocus() = post("/swap-focus") {
    call.respond(SplitClientManager.swapFocus())
}

private fun Route.postSplitJoinCurrent() = post("/join-current") {
    val req = receiveOptionalJson(call) { SplitJoinCurrentRequest() }
    call.respond(SplitClientManager.joinCurrentWorldOnSecondary(req.openLocalLanIfSingleplayer))
}

private fun Route.postSplitVaultLogin() = post("/vault-login") {
    call.respond(SplitClientManager.triggerVaultLoginOnSecondary())
}

private fun Route.postSplitCommand() = post("/command") {
    val cmd = receiveOrBadRequest<SplitPeerCommand>(call, "Invalid split peer command")
    call.respond(SplitClientManager.sendCommandToPeer(cmd))
}

private fun Route.postSplitPairCreate() = post("/pair/create") {
    val snapshot = try {
        SplitClientManager.createManualPairingCode()
    } catch (e: IllegalStateException) {
        call.forbidden(e.message ?: "Cannot create pairing code")
    }
    call.respond(snapshot)
}

private fun Route.postSplitPairRedeem() = post("/pair/redeem") {
    val req = receiveOrBadRequest<SplitPairRedeemRequest>(call, "Invalid pairing request")
    val res = try {
        SplitClientManager.redeemManualPairingCode(req.primaryPort, req.code)
    } catch (e: IllegalArgumentException) {
        call.badRequest(e.message ?: "Invalid pairing parameters")
    } catch (e: IllegalStateException) {
        call.forbidden(e.message ?: "Cannot redeem pairing code")
    }
    call.respond(res)
}

private fun Route.postSplitClose() = post("/close") {
    val req = receiveOptionalJson(call) { SplitCloseRequest() }
    call.respond(SplitClientManager.closeSecondary(req.killProcess))
}

/**
 * Loopback-only peer-to-peer REST endpoints mounted at `/split-peer/` outside browser `lb_code`
 * auth, strictly enforcing loopback remote address and constant-time `X-MB-Split-Secret` verification.
 */
internal fun Route.splitPeerRoutes() = route("/split-peer") {
    postPeerRegister()
    postPeerPair()
    postPeerTelemetry()
    postPeerCommand()
    postPeerFocus()
    postPeerDetach()
}

private fun Route.postPeerRegister() = post("/register") {
    enforceLoopbackAndSecret(call)
    val req = receiveOrBadRequest<SplitPeerRegisterRequest>(call, "Invalid peer register payload")
    val bootstrap = try {
        SplitClientManager.handleIncomingPeerRegister(req)
    } catch (e: IllegalArgumentException) {
        call.badRequest(e.message ?: "Invalid peer register parameters")
    } catch (e: IllegalStateException) {
        call.forbidden(e.message ?: "Primary not awaiting peer registration")
    }
    // Serialize via fileGson rather than interopGson so @ProtocolExclude proxy credentials
    // survive the authenticated loopback-only register handshake to Secondary.
    call.respondText(fileGson.toJson(bootstrap), ContentType.Application.Json)
}

private fun Route.postPeerPair() = post("/pair") {
    enforceLoopbackOnly(call)
    val req = receiveOrBadRequest<SplitPeerPairRequest>(call, "Invalid peer pair payload")
    val response = try {
        SplitClientManager.handleIncomingPeerPair(req)
    } catch (e: IllegalArgumentException) {
        call.badRequest(e.message ?: "Invalid peer pair parameters")
    } catch (e: SecurityException) {
        call.forbidden(e.message ?: "Invalid or expired pairing code")
    } catch (e: IllegalStateException) {
        call.forbidden(e.message ?: "Split session is already active")
    }
    call.respond(response)
}

private fun Route.postPeerTelemetry() = post("/telemetry") {
    enforceLoopbackAndSecret(call)
    val telemetry = receiveOrBadRequest<SplitPeerTelemetry>(call, "Invalid peer telemetry payload")
    SplitClientManager.handleIncomingPeerTelemetry(telemetry)
    call.respond(HttpStatusCode.NoContent)
}

private fun Route.postPeerCommand() = post("/command") {
    enforceLoopbackAndSecret(call)
    val cmd = receiveOrBadRequest<SplitPeerCommand>(call, "Invalid peer command payload")
    call.respond(SplitClientManager.handleIncomingPeerCommand(cmd))
}

private fun Route.postPeerFocus() = post("/focus") {
    enforceLoopbackAndSecret(call)
    call.respond(SplitClientManager.handleIncomingPeerFocus())
}

private fun Route.postPeerDetach() = post("/detach") {
    enforceLoopbackAndSecret(call)
    call.respond(SplitClientManager.handleIncomingPeerDetach())
}

private suspend fun enforceLoopbackOnly(call: ApplicationCall) {
    val remote = call.request.local.remoteAddress
    if (!SplitPeerAuth.isLoopbackHost(remote)) {
        call.forbidden("Split peer routes accept loopback connections only")
    }
}

private suspend fun enforceLoopbackAndSecret(call: ApplicationCall) {
    enforceLoopbackOnly(call)
    val secret = call.request.headers[SplitPeerAuth.HEADER_SPLIT_SECRET]
    if (!SplitClientManager.verifyIncomingPeerSecret(secret)) {
        call.forbidden("Invalid or missing ${SplitPeerAuth.HEADER_SPLIT_SECRET}")
    }
}

private suspend inline fun <reified T : Any> receiveOrBadRequest(call: ApplicationCall, reason: String): T =
    try {
        call.receive<T>()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        call.badRequest(reason)
    }

private suspend inline fun <reified T : Any> receiveOptionalJson(
    call: ApplicationCall,
    defaultValue: () -> T,
): T {
    val raw = try {
        call.receiveText()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        return defaultValue()
    }
    if (raw.isBlank()) {
        return defaultValue()
    }
    return try {
        interopGson.fromJson(raw, T::class.java) ?: defaultValue()
    } catch (_: Exception) {
        call.badRequest("Invalid JSON request body")
    }
}
