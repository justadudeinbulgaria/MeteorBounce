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

import com.mojang.blaze3d.platform.InputConstants
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.KeyboardKeyEvent
import net.ccbluex.liquidbounce.event.events.MouseButtonEvent
import net.ccbluex.liquidbounce.event.events.MouseRotationEvent
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseController
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseInput
import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseKey
import net.ccbluex.liquidbounce.integration.interop.badRequest
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.kotlin.Minecraft
import net.minecraft.client.KeyMapping

private const val SOURCE_SCREEN = "screen"

/**
 * Input for the live test, sent as the window would send it. Every part is optional.
 *
 * @property key a movement key by name (FORWARD, BACK, LEFT, RIGHT, JUMP): whatever it is bound to.
 * @property keyCode a GLFW key code, for a key that is not a movement key (the Disengage bind).
 * @property action "press" or "release", for [key] or [keyCode].
 * @property perspective cycles the perspective as V does.
 */
private data class CruiseInputRequest(
    val mouseDx: Double? = null,
    val mouseDy: Double? = null,
    val key: String? = null,
    val keyCode: Int? = null,
    val action: String? = null,
    val perspective: Boolean = false,
)

/** The key of a request and whether it goes down; null when the request names no key. */
private fun keyOf(req: CruiseInputRequest): Pair<InputConstants.Key, Boolean>? {
    val pressed = when (req.action) {
        "press" -> true
        "release" -> false
        else -> return null
    }
    val movement = req.key?.let { name -> CruiseKey.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } }
    val key = movement?.let { CruiseInput.boundKeys()[it] }
        ?: req.keyCode?.let { InputConstants.Type.KEYSYM.getOrCreate(it) }
        ?: return null
    return key to pressed
}

/** Moves the mouse as `MouseHandler.turnPlayer` does: the event first, the body only if nobody took it. */
private fun injectMouse(dx: Double, dy: Double) {
    val event = EventManager.callEvent(MouseRotationEvent(dx, dy))
    if (!event.isCancelled) {
        mc.player?.turn(event.cursorDeltaX, event.cursorDeltaY)
    }
}

/** Presses or releases [key] as the window does: the client's event, then vanilla's key state. */
private fun injectKey(key: InputConstants.Key, pressed: Boolean) {
    val action = if (pressed) InputConstants.PRESS else InputConstants.RELEASE
    if (key.type == InputConstants.Type.MOUSE) {
        EventManager.callEvent(MouseButtonEvent(key, key.value, action, 0, null))
    } else {
        EventManager.callEvent(KeyboardKeyEvent(key, key.value, 0, action, 0, null))
    }
    KeyMapping.set(key, pressed)
}

// GET /api/v1/client/baritone/cruise
private fun Route.getCruise() = get("/cruise") {
    call.respond(withContext(Dispatchers.Minecraft) { CruiseController.view() })
}

// POST /api/v1/client/baritone/cruise/disengage: what the Disengage key does
private fun Route.postDisengage() = post("/cruise/disengage") {
    val view = withContext(Dispatchers.Minecraft) {
        CruiseController.requestDisengage(SOURCE_SCREEN)
        CruiseController.view()
    }
    call.respond(view)
}

// POST /api/v1/client/baritone/cruise/debug/input
// {"mouseDx": 0.0, "mouseDy": 0.0, "key": "FORWARD", "keyCode": 71, "action": "press|release", "perspective": false}
// A key sent as pressed stays down until a release is sent.
private fun Route.postDebugInput() = post("/cruise/debug/input") {
    val req = call.receive<CruiseInputRequest>()
    val key = keyOf(req)
    if (key == null && (req.key != null || req.keyCode != null)) {
        call.badRequest("A key needs a known name or a key code, and the action press or release")
    }
    val view = withContext(Dispatchers.Minecraft) {
        if (req.mouseDx != null || req.mouseDy != null) {
            injectMouse(req.mouseDx ?: 0.0, req.mouseDy ?: 0.0)
        }
        key?.let { (which, pressed) -> injectKey(which, pressed) }
        if (req.perspective) {
            mc.options.setCameraType(mc.options.cameraType.cycle())
        }
        CruiseController.view()
    }
    call.respond(view)
}

internal fun Route.baritoneCruiseRoutes() {
    getCruise()
    postDisengage()
    postDebugInput()
}
