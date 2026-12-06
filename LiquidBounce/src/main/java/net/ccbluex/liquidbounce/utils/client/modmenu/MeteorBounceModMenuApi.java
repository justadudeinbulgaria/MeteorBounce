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

package net.ccbluex.liquidbounce.utils.client.modmenu;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import net.ccbluex.liquidbounce.features.misc.SelfDestruct;
import net.ccbluex.liquidbounce.frankenstein.screens.FrankensteinGuideScreen;
import net.ccbluex.liquidbounce.integration.backend.BrowserBackendManagerKt;
import net.ccbluex.liquidbounce.integration.interop.ClientInteropServer;
import net.ccbluex.liquidbounce.integration.screen.CustomScreenType;
import net.ccbluex.liquidbounce.integration.screen.impl.CustomSharedMinecraftScreen;
import net.ccbluex.liquidbounce.integration.theme.ThemeManager;
import net.ccbluex.liquidbounce.utils.client.ClientUtilsKt;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.Nullable;

import java.util.function.BooleanSupplier;

/**
 * Mod Menu entrypoint for MeteorBounce.
 *
 * Only loaded by Fabric Loader when Mod Menu itself discovers the {@code "modmenu"} entrypoint,
 * preserving zero runtime coupling when Mod Menu is absent.
 */
public final class MeteorBounceModMenuApi implements ModMenuApi {

    public enum ConfigScreenAction {
        RETURN_PARENT,
        OPEN_FALLBACK_GUIDE,
        OPEN_CLICK_GUI
    }

    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return MeteorBounceModMenuApi::createConfigScreen;
    }

    public static ConfigScreenAction resolveConfigScreenAction(
        BooleanSupplier hasMinecraft,
        BooleanSupplier isBasicMode
    ) {
        if (SelfDestruct.INSTANCE.isDestructed()) {
            return ConfigScreenAction.RETURN_PARENT;
        }
        if (!hasMinecraft.getAsBoolean()
            || ClientInteropServer.INSTANCE.isSkipping()
            || BrowserBackendManagerKt.isBrowserDisabled()
            || isBasicMode.getAsBoolean()) {
            return ConfigScreenAction.OPEN_FALLBACK_GUIDE;
        }
        return ConfigScreenAction.OPEN_CLICK_GUI;
    }

    private static @Nullable Screen createConfigScreen(@Nullable Screen parent) {
        return switch (resolveConfigScreenAction(
            () -> Minecraft.getInstance() != null,
            () -> ThemeManager.INSTANCE.isBasicMode()
        )) {
            case RETURN_PARENT -> parent;
            case OPEN_FALLBACK_GUIDE -> createFallbackScreen(parent);
            case OPEN_CLICK_GUI -> createClickGuiScreen(parent);
        };
    }

    private static @Nullable Screen createClickGuiScreen(@Nullable Screen parent) {
        try {
            var location = ThemeManager.INSTANCE.getScreenLocation(CustomScreenType.CLICK_GUI, false);
            return new CustomSharedMinecraftScreen(
                CustomScreenType.CLICK_GUI,
                location.getTheme(),
                null,
                parent
            );
        } catch (Throwable throwable) {
            ClientUtilsKt.getLogger().warn(
                "Unable to open ClickGUI from Mod Menu; falling back to guide screen",
                throwable
            );
            return createFallbackScreen(parent);
        }
    }

    private static @Nullable Screen createFallbackScreen(@Nullable Screen parent) {
        try {
            return new FrankensteinGuideScreen(parent);
        } catch (Throwable ignored) {
            return parent;
        }
    }
}
