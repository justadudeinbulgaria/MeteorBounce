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

package net.ccbluex.liquidbounce.injection.mixins.wurst;

import net.minecraft.client.gui.Hud;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.wurstclient.mixin.GuiAccessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Bridge for Wurst's GuiAccessor (used by the durability HUD).
 */
@Mixin(Hud.class)
public abstract class MixinHudWurst implements GuiAccessor {

    @Shadow
    private Component overlayMessageString;

    @Shadow
    private int overlayMessageTime;

    @Shadow
    private int toolHighlightTimer;

    @Shadow
    private ItemStack lastToolHighlight;

    @Override
    public Component getOverlayMessageString() {
        return overlayMessageString;
    }

    @Override
    public int getOverlayMessageTime() {
        return overlayMessageTime;
    }

    @Override
    public int getToolHighlightTimer() {
        return toolHighlightTimer;
    }

    @Override
    public ItemStack getLastToolHighlight() {
        return lastToolHighlight;
    }
}
