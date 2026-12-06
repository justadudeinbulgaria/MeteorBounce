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
package net.ccbluex.liquidbounce.integration.interop.mcp

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.OverlayRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.integration.backend.isBrowserDisabled
import net.ccbluex.liquidbounce.integration.interop.ClientInteropServer
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.integration.screen.ScreenManager
import net.ccbluex.liquidbounce.integration.screen.impl.CustomSharedMinecraftScreen
import net.ccbluex.liquidbounce.integration.theme.ThemeManager
import net.ccbluex.liquidbounce.render.drawRoundedRect
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.roundToInt
import kotlin.math.sin

internal enum class McpFallbackSurface {
    HUD,
    TITLE,
}

internal enum class McpIndicatorTone {
    AMBER,
    RED,
    MUTED,
}

internal data class McpBadgeState(
    val label: String,
    val tone: McpIndicatorTone,
    val pulsing: Boolean,
)

/**
 * Native `GuiGraphicsExtractor` fallback indicator for active MCP sessions.
 * Renders on the in-world HUD (`OverlayRenderEvent`) and vanilla Title Screen (`MixinTitleScreen`)
 * whenever MCP is enabled by launch flag, `SelfDestruct` is inactive, and JCEF HUD/Title is not covering.
 */
internal object McpNativeIndicator : EventListener {

    private const val RECENT_CALL_PULSE_MS = 3_000L
    private const val MARGIN_X = 8f
    private const val MARGIN_Y = 8f
    private const val PAD_X = 8f
    private const val PAD_Y = 4f
    private const val DOT_SIZE = 5f
    private const val DOT_GAP = 6f
    private const val CORNER_RADIUS = 4f
    private const val PULSE_PERIOD_RAD_PER_MS = 0.008

    @Suppress("unused")
    private val overlayHandler = handler<OverlayRenderEvent> { event ->
        if (!shouldRenderRuntimeFallback(McpFallbackSurface.HUD)) return@handler
        renderPill(event.context)
    }

    @JvmStatic
    fun renderTitleFallback(context: GuiGraphicsExtractor) {
        if (!shouldRenderRuntimeFallback(McpFallbackSurface.TITLE)) return
        renderPill(context)
    }

    @Suppress("LongParameterList")
    internal fun shouldRenderFallback(
        enabledByLaunchFlag: Boolean,
        selfDestructed: Boolean,
        browserDisabled: Boolean,
        basicMode: Boolean,
        hudModuleEnabled: Boolean,
        jcefActive: Boolean,
        surface: McpFallbackSurface = McpFallbackSurface.HUD,
    ): Boolean {
        if (!enabledByLaunchFlag || selfDestructed) {
            return false
        }
        if (browserDisabled || basicMode) {
            return true
        }
        return when (surface) {
            McpFallbackSurface.HUD -> !hudModuleEnabled || !jcefActive
            McpFallbackSurface.TITLE -> !jcefActive
        }
    }

    internal fun shouldRenderRuntimeFallback(surface: McpFallbackSurface): Boolean {
        if (!McpAccessPolicy.enabledByLaunchFlag || SelfDestruct.isDestructed) {
            return false
        }
        val browserOff = runCatching { isBrowserDisabled || ClientInteropServer.isSkipping }.getOrDefault(true)
        val basic = runCatching { ThemeManager.isBasicMode }.getOrDefault(false)
        val hudEnabled = runCatching { ModuleHud.enabled }.getOrDefault(false)
        val jcefCovering = when (surface) {
            McpFallbackSurface.HUD -> runCatching { ModuleHud.overlayVisible }.getOrDefault(false)
            McpFallbackSurface.TITLE -> isJcefTitleCovering()
        }
        return shouldRenderFallback(
            enabledByLaunchFlag = true,
            selfDestructed = false,
            browserDisabled = browserOff,
            basicMode = basic,
            hudModuleEnabled = hudEnabled,
            jcefActive = jcefCovering,
            surface = surface,
        )
    }

    internal fun resolveBadgeState(
        snapshot: McpPolicySnapshot = McpAccessPolicy.snapshot(),
        nowMs: Long = System.currentTimeMillis(),
    ): McpBadgeState {
        val recentCall = snapshot.recentCalls.lastOrNull()?.let { entry ->
            (nowMs - entry.timestampMs) in 0L..RECENT_CALL_PULSE_MS
        } == true

        return when {
            snapshot.paused -> McpBadgeState(
                label = "MCP PAUSED",
                tone = McpIndicatorTone.MUTED,
                pulsing = false,
            )
            snapshot.sessionUnlockAll -> McpBadgeState(
                label = "MCP FULL AGENTIC · NO DENYLIST",
                tone = McpIndicatorTone.RED,
                pulsing = true,
            )
            snapshot.tier == McpTier.FULL -> McpBadgeState(
                label = "MCP FULL AGENTIC",
                tone = McpIndicatorTone.RED,
                pulsing = true,
            )
            else -> McpBadgeState(
                label = "MCP ACTIVE · ${snapshot.tier.name}",
                tone = McpIndicatorTone.AMBER,
                pulsing = recentCall,
            )
        }
    }

    private fun isJcefTitleCovering(): Boolean {
        val browser = runCatching { ScreenManager.mainBrowser }.getOrNull() ?: return false
        if (!browser.visible) return false
        val currentScreen = runCatching { mc.gui.screen() }.getOrNull()
        if (currentScreen is CustomSharedMinecraftScreen && currentScreen.screenType == CustomScreenType.TITLE) {
            return true
        }
        return ScreenManager.screen?.type == CustomScreenType.TITLE &&
            ScreenManager.screenAcknowledgement.confirmed
    }

    private fun renderPill(context: GuiGraphicsExtractor) {
        val nowMs = System.currentTimeMillis()
        val state = resolveBadgeState(McpAccessPolicy.snapshot(), nowMs)
        val palette = paletteFor(state.tone)
        val font = mc.font
        val screenW = context.guiWidth().toFloat()
        val textW = font.width(state.label).toFloat()
        val boxW = PAD_X * 2f + DOT_SIZE + DOT_GAP + textW
        val boxH = font.lineHeight + PAD_Y * 2f
        val x = (screenW - boxW - MARGIN_X).coerceAtLeast(MARGIN_X)
        val y = MARGIN_Y

        context.drawRoundedRect(
            x1 = x,
            y1 = y,
            x2 = x + boxW,
            y2 = y + boxH,
            radius = CORNER_RADIUS,
            fillColor = palette.fill,
            outlineColor = palette.outline,
            outlineWidth = 1f,
        )

        val dotAlpha = if (state.pulsing) {
            val wave = 0.55 + 0.45 * sin(nowMs * PULSE_PERIOD_RAD_PER_MS)
            (255.0 * wave).roundToInt().coerceIn(90, 255)
        } else {
            255
        }
        val dotX = x + PAD_X
        val dotY = y + (boxH - DOT_SIZE) * 0.5f
        context.drawRoundedRect(
            x1 = dotX,
            y1 = dotY,
            x2 = dotX + DOT_SIZE,
            y2 = dotY + DOT_SIZE,
            radius = DOT_SIZE * 0.5f,
            fillColor = palette.dot.with(a = dotAlpha),
        )

        val textX = (dotX + DOT_SIZE + DOT_GAP).roundToInt()
        val textY = (y + PAD_Y).roundToInt()
        context.text(font, state.label, textX, textY, palette.textArgb, true)
    }

    private fun paletteFor(tone: McpIndicatorTone): PillPalette = when (tone) {
        McpIndicatorTone.AMBER -> PillPalette(
            fill = Color4b(24, 18, 12, 224),
            outline = Color4b(245, 158, 11, 235),
            dot = Color4b(245, 158, 11, 255),
            textArgb = 0xFFFDE68A.toInt(),
        )
        McpIndicatorTone.RED -> PillPalette(
            fill = Color4b(28, 12, 16, 228),
            outline = Color4b(239, 68, 68, 240),
            dot = Color4b(239, 68, 68, 255),
            textArgb = 0xFFFCA5A5.toInt(),
        )
        McpIndicatorTone.MUTED -> PillPalette(
            fill = Color4b(18, 16, 26, 224),
            outline = Color4b(148, 163, 184, 210),
            dot = Color4b(148, 163, 184, 255),
            textArgb = 0xFFCBD5E1.toInt(),
        )
    }

    private data class PillPalette(
        val fill: Color4b,
        val outline: Color4b,
        val dot: Color4b,
        val textArgb: Int,
    )
}
