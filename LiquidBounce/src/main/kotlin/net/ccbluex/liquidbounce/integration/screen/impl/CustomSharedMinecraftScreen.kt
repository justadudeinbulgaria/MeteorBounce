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

package net.ccbluex.liquidbounce.integration.screen.impl

import net.ccbluex.liquidbounce.features.module.modules.render.ModuleClickGui
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleHud
import net.ccbluex.liquidbounce.integration.backend.browser.GlobalBrowserSettings
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game.isTyping
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.integration.screen.ScreenManager
import net.ccbluex.liquidbounce.integration.screen.ScreenRecoveryCoordinator
import net.ccbluex.liquidbounce.integration.theme.Theme
import net.ccbluex.liquidbounce.integration.theme.ThemeManager
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.text.asPlainText
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.Button
import net.minecraft.client.gui.screens.Screen
import net.minecraft.network.chat.Component
import net.minecraft.util.ARGB

private const val FALLBACK_CARD_WIDTH = 340
private const val FALLBACK_CARD_HEIGHT = 138
private const val FALLBACK_BUTTON_WIDTH = 148
private const val FALLBACK_BUTTON_HEIGHT = 20
private const val FALLBACK_BUTTON_GAP = 8
private const val FALLBACK_BG_COLOR = 0xD8140C24.toInt()
private const val FALLBACK_BORDER_COLOR = 0xFF8641D9.toInt()
private const val FALLBACK_TITLE_COLOR = 0xFFF5F0FF.toInt()
private const val FALLBACK_SUBTITLE_COLOR = 0xFFD0C2E8.toInt()
private const val FALLBACK_HINT_COLOR = 0xFF9F8FC0.toInt()

class CustomSharedMinecraftScreen(
    val screenType: CustomScreenType,
    private val theme: Theme = ThemeManager.getScreenLocation(screenType).theme,
    val originalScreen: Screen? = null,
    val parentScreen: Screen? = mc.gui.screen()
) : Screen("VS-${screenType.routeName.uppercase()}".asPlainText()) {

    private var vanillaMenuButton: Button? = null
    private var retryUiButton: Button? = null
    private var disableGpuPaintButton: Button? = null

    override fun init() {
        ScreenManager.openScreen(theme, screenType)
        val centerX = width / 2
        val cardTop = (height - FALLBACK_CARD_HEIGHT) / 2
        val row1Y = cardTop + 74
        val row2Y = row1Y + FALLBACK_BUTTON_HEIGHT + FALLBACK_BUTTON_GAP
        val leftX = centerX - FALLBACK_BUTTON_WIDTH - FALLBACK_BUTTON_GAP / 2
        val rightX = centerX + FALLBACK_BUTTON_GAP / 2

        vanillaMenuButton = addRenderableWidget(
            Button.builder(Component.literal("Use Vanilla Menu")) {
                ScreenRecoveryCoordinator.switchToVanillaMenu(originalScreen)
            }.bounds(leftX, row1Y, FALLBACK_BUTTON_WIDTH, FALLBACK_BUTTON_HEIGHT).build(),
        )
        retryUiButton = addRenderableWidget(
            Button.builder(Component.literal("Retry WebUI")) {
                ScreenRecoveryCoordinator.retryWebUi()
            }.bounds(rightX, row1Y, FALLBACK_BUTTON_WIDTH, FALLBACK_BUTTON_HEIGHT).build(),
        )
        disableGpuPaintButton = addRenderableWidget(
            Button.builder(Component.literal("Disable GPU Paint (F12)")) {
                ScreenRecoveryCoordinator.disableAcceleratedPaint()
            }.bounds(
                centerX - FALLBACK_BUTTON_WIDTH / 2,
                row2Y,
                FALLBACK_BUTTON_WIDTH,
                FALLBACK_BUTTON_HEIGHT,
            ).build(),
        )
        syncFallbackWidgetVisibility(false)
    }

    private fun syncFallbackWidgetVisibility(showFallback: Boolean) {
        vanillaMenuButton?.apply {
            visible = showFallback
            active = showFallback
        }
        retryUiButton?.apply {
            visible = showFallback
            active = showFallback
        }
        val showGpuToggle = showFallback && GlobalBrowserSettings.accelerated?.get() == true
        disableGpuPaintButton?.apply {
            visible = showGpuToggle
            active = showGpuToggle
        }
    }

    override fun extractRenderState(
        context: GuiGraphicsExtractor,
        mouseX: Int,
        mouseY: Int,
        partialTick: Float,
    ) {
        val showFallback = ScreenRecoveryCoordinator.isNativeFallbackVisible()
        syncFallbackWidgetVisibility(showFallback)

        if (showFallback) {
            renderFallbackCard(context, font, width, height)
        } else if (ScreenRecoveryCoordinator.isLoadingHintVisible()) {
            renderLoadingHint(context, font, width, height)
        }

        super.extractRenderState(context, mouseX, mouseY, partialTick)
    }

    override fun onClose() {
        isTyping = false
        handleClose(
            parentScreen = parentScreen,
            closeVirtualScreen = ScreenManager::closeScreen,
            setScreen = { mc.gui.setScreen(it) },
            grabMouse = { mc.mouseHandler.grabMouse() },
            superClose = { super.onClose() },
        )
    }

    override fun keyPressed(input: net.minecraft.client.input.KeyEvent): Boolean {
        if (screenType == CustomScreenType.CLICK_GUI &&
            !ModuleClickGui.isInSearchBar &&
            ModuleClickGui.bind.matchesKey(input.key, input.scancode)
        ) {
            onClose()
            return true
        }
        return super.keyPressed(input)
    }

    /**
     * Disable [Screen.extractBlurredBackground]
     */
    override fun isInGameUi(): Boolean {
        return screenType == CustomScreenType.CLICK_GUI && ModuleHud.hudEditorSelected
    }

    override fun extractTransparentBackground(graphics: GuiGraphicsExtractor) {
        // NOOP because we want no background for HUD editor
    }

    override fun isPauseScreen() = false

    override fun shouldCloseOnEsc(): Boolean = allowsEscapeClose(screenType)

    companion object {
        fun allowsEscapeClose(screenType: CustomScreenType): Boolean = screenType != CustomScreenType.TITLE

        internal fun <T : Any> handleClose(
            parentScreen: T?,
            closeVirtualScreen: () -> Unit,
            setScreen: (T?) -> Unit,
            grabMouse: () -> Unit,
            superClose: () -> Unit,
            isClientParent: (T?) -> Boolean = { it is CustomSharedMinecraftScreen },
        ) {
            when {
                isClientParent(parentScreen) -> setScreen(parentScreen)
                parentScreen != null -> {
                    closeVirtualScreen()
                    setScreen(parentScreen)
                }
                else -> {
                    closeVirtualScreen()
                    grabMouse()
                    superClose()
                }
            }
        }
    }

}

private fun renderLoadingHint(context: GuiGraphicsExtractor, font: Font, width: Int, height: Int) {
    val centerX = width / 2
    val y = height / 2
    context.centeredText(font, "Loading MeteorBounce UI...", centerX, y - 10, FALLBACK_TITLE_COLOR)
    context.centeredText(font, "Press Ctrl + 2x Shift for Vanilla Menu", centerX, y + 6, FALLBACK_HINT_COLOR)
}

private fun renderFallbackCard(context: GuiGraphicsExtractor, font: Font, width: Int, height: Int) {
    val left = (width - FALLBACK_CARD_WIDTH) / 2
    val top = (height - FALLBACK_CARD_HEIGHT) / 2
    val right = left + FALLBACK_CARD_WIDTH
    val bottom = top + FALLBACK_CARD_HEIGHT
    val centerX = width / 2

    context.fill(left - 1, top - 1, right + 1, bottom + 1, FALLBACK_BORDER_COLOR)
    context.fill(left, top, right, bottom, FALLBACK_BG_COLOR)
    context.centeredText(font, "MeteorBounce WebUI did not render", centerX, top + 14, FALLBACK_TITLE_COLOR)
    context.centeredText(font, ScreenRecoveryCoordinator.statusSummary(), centerX, top + 32, FALLBACK_SUBTITLE_COLOR)
    context.centeredText(
        font,
        "Shortcut: Ctrl + 2x Shift switches to Vanilla Menu anytime",
        centerX,
        top + 48,
        ARGB.color(220, 176, 158, 212),
    )
}
