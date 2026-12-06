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
import net.ccbluex.liquidbounce.integration.interop.protocol.rest.v1.game.isTyping
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType
import net.ccbluex.liquidbounce.integration.screen.ScreenManager
import net.ccbluex.liquidbounce.integration.theme.Theme
import net.ccbluex.liquidbounce.integration.theme.ThemeManager
import net.ccbluex.liquidbounce.utils.text.asPlainText
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen

class CustomSharedMinecraftScreen(
    val screenType: CustomScreenType,
    private val theme: Theme = ThemeManager.getScreenLocation(screenType).theme,
    val originalScreen: Screen? = null,
    val parentScreen: Screen? = mc.gui.screen()
) : Screen("VS-${screenType.routeName.uppercase()}".asPlainText()) {

    override fun init() {
        ScreenManager.openScreen(theme, screenType)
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
        if (screenType == CustomScreenType.CLICK_GUI && !ModuleClickGui.isInSearchBar && ModuleClickGui.bind.matchesKey(input.key, input.scancode)) {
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
