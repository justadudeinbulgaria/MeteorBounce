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
package net.ccbluex.liquidbounce.integration.theme.component.hud

import net.ccbluex.liquidbounce.render.engine.type.BoundingBox2f
import net.ccbluex.liquidbounce.utils.render.Alignment
import net.ccbluex.liquidbounce.utils.render.Alignment.ScreenAxisX
import net.ccbluex.liquidbounce.utils.render.Alignment.ScreenAxisY

/**
 * Default state, place and size of every built-in native card. Only the cards most players use
 * start enabled; every other card is one click away in the HUD editor and stacks with the rest.
 * Offsets are layout units (see [HudGeometry]); heights are each card's tallest content as
 * [HudCard] measures it (padding, title, rows, bars and graphs), so the defaults stay clear of each
 * other before the first frame measures the real size.
 */
object HudDefaults {

    @Suppress("LongParameterList")
    class Spec(
        val name: String,
        val enabled: Boolean,
        val horizontal: ScreenAxisX,
        val horizontalOffset: Int,
        val vertical: ScreenAxisY,
        val verticalOffset: Int,
        val width: Float,
        val height: Float,
    ) {
        val growsUp: Boolean get() = vertical == ScreenAxisY.BOTTOM
        val growsLeft: Boolean get() = horizontal == ScreenAxisX.RIGHT

        fun alignment() = Alignment(horizontal, horizontalOffset, vertical, verticalOffset)

        /** Default bounds on a [screenW]×[screenH] GUI-pixel screen, kept inside it */
        fun bounds(screenW: Float, screenH: Float): BoundingBox2f = HudGeometry.clamp(
            HudGeometry.bounds(horizontal, horizontalOffset, vertical, verticalOffset, width, height, screenW, screenH),
            screenW, screenH,
        )
    }

    private fun topLeft(name: String, enabled: Boolean, order: Int, width: Float, height: Float) =
        Spec(name, enabled, ScreenAxisX.LEFT, 16, ScreenAxisY.TOP, 84 + order * 2, width, height)

    // Left column, below the web watermark; listed in stacking order
    val PERFORMANCE = topLeft("Performance", true, 0, 120f, 73f)
    val MEMORY = topLeft("Consumed Memory", false, 1, 150f, 79f)
    val FRAME_TIME = topLeft("Frame Time & 1% Low", false, 2, 150f, 73f)
    val SERVER = topLeft("Server TPS & Network", false, 3, 150f, 62f)
    val FPS_GRAPH = topLeft("Network & FPS Graph", false, 4, 130f, 51f)
    val STATUS = topLeft("MeteorBounce Status", false, 5, 120f, 56f)
    val ANTI_CHEAT = topLeft("Anti-Cheat Diagnostics", false, 6, 130f, 56f)
    val WORLD = topLeft("Game Stats Dashboard", false, 7, 120f, 45f)
    val DIAGNOSTICS = topLeft("Dear ImGui Debug Overlay", false, 8, 210f, 100f)
    val MINIMAP = topLeft("Minimap", false, 9, 96f, 96f)
    // Off by default: no spot is clear of the default cards, the hotbar and the chat on small screens
    val SMART = topLeft("Smart", false, 10, 150f, 89f)

    // Right of the hotbar, stacking upwards: durability at the bottom, flight above it
    val DURABILITY = Spec(
        "Equipment Durability Status", true, ScreenAxisX.CENTER_TRANSLATED, 320, ScreenAxisY.BOTTOM, 8, 120f, 78f,
    )
    val ELYTRA = Spec(
        "Elytra Flight Telemetry", true, ScreenAxisX.CENTER_TRANSLATED, 320, ScreenAxisY.BOTTOM, 168, 120f, 52f,
    )

    // Top centre below boss bars; narrow enough to clear the left column on small screens. 84 px is its
    // tallest: title, task, detail, rule-hold row, progress bar, profile and safety rating
    val BARITONE = Spec("Baritone", true, ScreenAxisX.CENTER_TRANSLATED, 0, ScreenAxisY.TOP, 80, 160f, 84f)

    // Below the crosshair; the web TargetHud is the default target card
    val TARGET = Spec(
        "Target HUD", false, ScreenAxisX.CENTER_TRANSLATED, 0, ScreenAxisY.CENTER_TRANSLATED, 60, 140f, 41f,
    )

    // Top-right automation telemetry card (hidden when idle unless AlwaysShowWhenIdle is enabled)
    val AUTOMATION = Spec(
        "Automation Simulation", true, ScreenAxisX.RIGHT, 16, ScreenAxisY.TOP, 8, 124f, 98f,
    )

    // Left column, under the Performance card. Off by default; switching Cruise on switches it on, so it is
    // placed for the default cards. It starts 126 px down, below the Baritone card at its tallest: on a
    // screen less than 536 px wide the two share columns, and a card right under the Performance card
    // (117 px down) would be pushed 9 px down whenever the Baritone card grows. The height is
    // CruiseCardRows.TALLEST (pinned in CruiseCardRowsTest); on a screen lower than 258 px the card draws
    // its compact form of 61 px instead (CruiseCardRows.tallest), so that it ends above the armour row,
    // hearts, food, XP bar and hotbar down to 427×240 (GUI scale 6 at 1440p). Pinned in CruiseCardPlaceTest:
    // clear of that strip and of every default card from 427×240 to 960×540; the chat is covered only at
    // 480×270 and below.
    val CRUISE = Spec("Cruise", false, ScreenAxisX.LEFT, 16, ScreenAxisY.TOP, 252, 180f, 83f)

    // Under the web module list's corner; compact placeholder height until first frame measures active rows
    val ACTIVE_MODULES = Spec(
        "Unified Active Modules", false, ScreenAxisX.RIGHT, 16, ScreenAxisY.TOP, 64, 140f, 24f,
    )

    // Right column below Automation Simulation; compact idle height keeps crowded 640x360 packing overlap-free
    val GOALS = Spec(
        "Goal Progress", false, ScreenAxisX.RIGHT, 16, ScreenAxisY.TOP, 224, 160f, 24f,
    )

    // Right column below Goal Progress; compact pre-frame height keeps crowded 640x360 packing overlap-free
    val SERVER_CONTEXT = Spec(
        "Server Context", false, ScreenAxisX.RIGHT, 16, ScreenAxisY.TOP, 280, 160f, 56f,
    )

    // Right column below Server Context; compact pre-frame height keeps crowded 640x360 packing overlap-free
    val PROTOCOL_DIAGNOSTICS = Spec(
        "Protocol Diagnostics", false, ScreenAxisX.RIGHT, 16, ScreenAxisY.TOP, 344, 160f, 36f,
    )

    // Top center above Baritone; compact pre-frame height keeps 640x360 packing overlap-free
    val SPLIT_CLIENT = Spec(
        "SplitClient", true, ScreenAxisX.CENTER_TRANSLATED, 0, ScreenAxisY.TOP, 8, 140f, 24f,
    )

    val all: Map<String, Spec> = listOf(
        PERFORMANCE, MEMORY, FRAME_TIME, SERVER, FPS_GRAPH, STATUS, ANTI_CHEAT, WORLD, DIAGNOSTICS, MINIMAP,
        SMART,
        DURABILITY, ELYTRA, BARITONE, TARGET, AUTOMATION, ACTIVE_MODULES, CRUISE, GOALS, SERVER_CONTEXT,
        PROTOCOL_DIAGNOSTICS, SPLIT_CLIENT,
    ).associateBy { it.name }
}
