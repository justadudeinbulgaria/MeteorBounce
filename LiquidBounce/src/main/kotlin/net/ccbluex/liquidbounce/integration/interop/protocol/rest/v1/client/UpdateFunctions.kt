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
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import net.ccbluex.liquidbounce.LiquidBounce
import net.ccbluex.liquidbounce.api.services.client.ClientUpdate
import net.ccbluex.liquidbounce.api.services.client.UpdateInstallResult

// GET /api/v1/client/update
private fun Route.getUpdateInfo() = get("/update") {
    call.respond(JsonObject().apply {
        addProperty("development", LiquidBounce.IN_DEVELOPMENT)
        addProperty("commit", LiquidBounce.clientCommit)

        ClientUpdate.lastInstallResult?.let { installResult ->
            add("installState", installResult.toJson())
        }

        val verified = ClientUpdate.awaitVerifiedUpdateSafely() ?: return@apply
        val manifest = verified.manifest
        add("update", JsonObject().apply {
            addProperty("clientVersion", manifest.version)
            addProperty("minecraftVersion", manifest.minecraftVersion)
            addProperty("release", true)
            addProperty("verified", true)
            addProperty("keyFingerprint", verified.keyFingerprint)
            addProperty("jarName", manifest.jarArtifact.name)
            addProperty("jarSizeBytes", manifest.jarArtifact.sizeBytes)
            addProperty("date", manifest.releasedAt)
            addProperty("message", manifest.notes)
            addProperty("url", manifest.releaseUrl)
        })
    })
}

// POST /api/v1/client/update/install
private fun Route.postInstallUpdate() = post("/update/install") {
    val result = ClientUpdate.installVerifiedUpdate()
    call.respond(result.toJson())
}

private fun UpdateInstallResult.toJson(): JsonObject = JsonObject().apply {
    addProperty("status", status)
    addProperty("message", message)
    when (this@toJson) {
        is UpdateInstallResult.Installed -> {
            addProperty("requiresManualSwap", false)
            addProperty("stagedPath", installedPath.toString())
        }

        is UpdateInstallResult.ManualSwapRequired -> {
            addProperty("requiresManualSwap", true)
            addProperty("stagedPath", stagedPath.toString())
        }

        is UpdateInstallResult.Failed -> {
            addProperty("requiresManualSwap", false)
        }
    }
}

internal fun Route.updateRoutes() {
    getUpdateInfo()
    postInstallUpdate()
}
