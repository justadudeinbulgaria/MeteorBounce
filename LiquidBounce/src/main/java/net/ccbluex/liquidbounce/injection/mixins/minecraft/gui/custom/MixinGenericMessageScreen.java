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

package net.ccbluex.liquidbounce.injection.mixins.minecraft.gui.custom;

import net.ccbluex.liquidbounce.injection.mixins.minecraft.gui.MixinScreen;
import net.ccbluex.liquidbounce.integration.loading.LoadingScreenBridge;
import net.ccbluex.liquidbounce.integration.loading.LoadingSnapshot;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(GenericMessageScreen.class)
public abstract class MixinGenericMessageScreen extends MixinScreen implements LoadingScreenBridge {

    @Unique
    @Override
    public @NotNull LoadingSnapshot liquidbounce$loadingSnapshot() {
        String titleText = this.title != null && !this.title.getString().isBlank()
            ? this.title.getString()
            : "Working...";

        return new LoadingSnapshot(
            true,
            "message",
            titleText,
            "",
            null,
            null,
            null,
            null
        );
    }

}
