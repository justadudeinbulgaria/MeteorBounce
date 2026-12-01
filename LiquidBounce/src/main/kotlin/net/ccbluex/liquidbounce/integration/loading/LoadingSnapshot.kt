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
package net.ccbluex.liquidbounce.integration.loading

import net.ccbluex.liquidbounce.annotations.Tag
import net.ccbluex.liquidbounce.event.Event
import net.ccbluex.liquidbounce.integration.interop.protocol.event.WebSocketEvent

/**
 * Immutable snapshot of the active Minecraft loading screen state, pushed to
 * the CEF `/loading` overlay and used by the native splash renderer before the
 * overlay acknowledges readiness.
 */
@Suppress("LongParameterList")
internal data class LoadingSnapshot(
    val active: Boolean,
    val kind: String,
    val title: String,
    val status: String,
    val substatus: String? = null,
    val progress: Float? = null,
    val action: String? = null,
    val actionLabel: String? = null,
) {
    companion object {
        @JvmField
        val INACTIVE = LoadingSnapshot(
            active = false,
            kind = "none",
            title = "",
            status = "",
        )
    }
}

/**
 * WebSocket event broadcast whenever [LoadingScreenTracker] observes a
 * meaningful change in the current loading screen snapshot.
 */
@Tag("loadingState")
internal class LoadingStateEvent(val state: LoadingSnapshot) : Event(), WebSocketEvent

/**
 * Pure decision result for whether the CEF `/loading` overlay should be active
 * and whether it has confirmed readiness with a painted texture.
 */
internal data class OverlayGateState(
    val active: Boolean,
    val ready: Boolean,
)
