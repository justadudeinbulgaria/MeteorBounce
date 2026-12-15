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

package net.ccbluex.liquidbounce.integration.screen

import com.google.common.base.Predicates
import com.mojang.realmsclient.RealmsMainScreen
import net.ccbluex.liquidbounce.frankenstein.companions.CompanionModIntegrations
import net.ccbluex.liquidbounce.integration.screen.impl.CustomSharedMinecraftScreen
import net.ccbluex.liquidbounce.integration.screen.impl.CustomStandaloneMinecraftScreen
import net.ccbluex.liquidbounce.integration.screen.impl.InternetExplorerScreen
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.client.openVfpProtocolSelection
import net.ccbluex.liquidbounce.utils.client.openVfpSettings
import net.minecraft.client.gui.screens.ConnectScreen
import net.minecraft.client.gui.screens.DisconnectedScreen
import net.minecraft.client.gui.screens.GenericMessageScreen
import net.minecraft.client.gui.screens.LevelLoadingScreen
import net.minecraft.client.gui.screens.PauseScreen
import net.minecraft.client.gui.screens.ProgressScreen
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.inventory.ContainerScreen
import net.minecraft.client.gui.screens.inventory.InventoryScreen
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen
import net.minecraft.client.gui.screens.multiplayer.SafetyScreen
import net.minecraft.client.gui.screens.options.OptionsScreen
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen
import java.util.function.Predicate

/**
 * Checks for Lunar client screens
 *
 * TODO: Do not simply replace any Lunar Screen with the title screen, if not in a world
 */
private val Screen.isLunar
    get() = javaClass.name.startsWith("com.moonsworth.lunar.") && mc.level == null

enum class CustomScreenType(
    val routeName: String,
    private val recognizer: Predicate<Screen> = Predicates.alwaysFalse(),
    val isInGame: Boolean = false,
    val hasBasicMenu: Boolean = false,
    private val open: Runnable = Runnable {
        mc.gui.setScreen(CustomSharedMinecraftScreen(byName(routeName)!!))
    }
) {

    HUD("hud", isInGame = true),
    CLICK_GUI("clickgui"),
    ALT_MANAGER("altmanager"),
    PROXY_MANAGER("proxymanager"),
    BASIC_MENU("basicmenu"),
    BARITONE("baritone"),

    /** Why MeteorBounce left the server (Baritone rules); stays until dismissed */
    BARITONE_LEFT("baritone-left"),

    TITLE(
        "title",
        recognizer = { it is TitleScreen || it.isLunar },
        hasBasicMenu = true,
        open = { mc.gui.setScreen(TitleScreen()) }
    ),

    MULTIPLAYER(
        "multiplayer",
        recognizer = { it is JoinMultiplayerScreen || it is SafetyScreen },
        hasBasicMenu = true,
        open = { mc.gui.setScreen(JoinMultiplayerScreen(ScreenManager.parent)) }
    ),

    MULTIPLAYER_REALMS(
        "multiplayer_realms",
        recognizer = { it is RealmsMainScreen },
        open = { mc.gui.setScreen(RealmsMainScreen(ScreenManager.parent)) }
    ),

    SINGLEPLAYER(
        "singleplayer",
        recognizer = { it is SelectWorldScreen },
        open = {
            mc.gui.setScreen(SelectWorldScreen(ScreenManager.parent))
        }
    ),

    CREATE_WORLD(
        "create_world",
        recognizer = { it is CreateWorldScreen },
        open = {
            // Store parent before opening CreateWorldScreen, since IntegrationListener.parent
            // will change to CreateWorldScreen once it's opened
            val parentScreen = ScreenManager.parent
            CreateWorldScreen.openFresh(mc) {
                // Return to SelectWorldScreen instead of the stored parent,
                // as this is the expected navigation flow from Create World
                mc.gui.setScreen(SelectWorldScreen(parentScreen))
            }
        }
    ),

    OPTIONS(
        "options",
        recognizer = { it is OptionsScreen },
        open = {
            mc.gui.setScreen(OptionsScreen(ScreenManager.parent, mc.options, mc.level != null))
        }
    ),

    GAME_MENU(
        "game_menu",
        recognizer = { it is PauseScreen }
    ),

    INVENTORY(
        "inventory",
        recognizer = { it is InventoryScreen }
    ),

    CONTAINER(
        "container",
        recognizer = { it is ContainerScreen }
    ),

    DISCONNECTED("disconnected",
        recognizer = { it is DisconnectedScreen }
    ),

    LOADING(
        "loading",
        recognizer = {
            it is LevelLoadingScreen ||
                it is ConnectScreen ||
                it is ProgressScreen ||
                it is GenericMessageScreen
        },
    ),

    VIAFABRICPLUS_PROTOCOL_SELECTION("viafabricplus_protocol_selection",
        recognizer = { CompanionModIntegrations.isViaFabricPlusProtocolScreenClassName(it::class.java.name) },
        open = ::openVfpProtocolSelection
    ),

    VIAFABRICPLUS_SETTINGS("viafabricplus_settings",
        recognizer = { CompanionModIntegrations.isViaFabricPlusSettingsScreenClassName(it::class.java.name) },
        open = ::openVfpSettings
    ),

    BROWSER("browser",
        recognizer = { it is InternetExplorerScreen }
    ),

    COMPANION_MODS("companion_mods"),

    SPLIT_CLIENT("splitclient"),

    GUIDE("guide",
        recognizer = { it is net.ccbluex.liquidbounce.frankenstein.screens.FrankensteinGuideScreen },
        open = { mc.gui.setScreen(net.ccbluex.liquidbounce.frankenstein.screens.FrankensteinGuideScreen(mc.gui.screen())) }
    );

    fun open() = mc.execute(open)

    companion {
        fun byName(name: String) = entries.find { it.routeName == name }
        fun recognize(screen: Screen): CustomScreenType? {
            if (screen is CustomSharedMinecraftScreen) return screen.screenType
            if (screen is CustomStandaloneMinecraftScreen) return screen.screenType
            return entries.find { it.recognizer.test(screen) }
        }
    }

}
