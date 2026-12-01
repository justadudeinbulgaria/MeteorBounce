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

package net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game

import com.google.gson.JsonObject
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.client.Screenshot

private data class ScreenshotRequest(val name: String = "bridge")

private val SCREENSHOT_NAME = Regex("[A-Za-z0-9_-]{1,64}")

/**
 * POST /api/v1/client/game/screenshot {"name": "hud"}: saves the game frame (and only the game,
 * not the desktop) to screenshots/<name>.png in the game directory and returns its path.
 */
private fun Route.postScreenshot() = post("/screenshot") {
    val name = call.receive<ScreenshotRequest>().name
    if (!SCREENSHOT_NAME.matches(name)) call.badRequest("name must be 1-64 letters, digits, '_' or '-'")

    val file = mc.gameDirectory.resolve(Screenshot.SCREENSHOT_DIR).resolve("$name.png")
    val written = CompletableDeferred<String?>()
    withContext(Dispatchers.Minecraft) {
        Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget()) { image ->
            val error = image.use { runCatching { file.parentFile.mkdirs(); it.writeToFile(file) }.exceptionOrNull() }
            written.complete(error?.let { it.message ?: it.javaClass.simpleName })
        }
    }
    val error = written.await()
    call.respond(JsonObject().apply {
        addProperty("success", error == null)
        addProperty("path", file.absolutePath)
        error?.let { addProperty("error", it) }
    })
}

internal fun Route.screenshotRoutes() = route("/game") {
    postScreenshot()
}
