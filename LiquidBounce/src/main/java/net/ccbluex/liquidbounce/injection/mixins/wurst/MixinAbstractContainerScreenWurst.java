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

import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.world.inventory.Slot;
import net.wurstclient.mixin.HandledScreenAccessor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Bridge for Wurst's HandledScreenAccessor (used by InventorySorter, EnchantmentHandler and
 * NbtSizeCounter).
 */
@Mixin(AbstractContainerScreen.class)
public abstract class MixinAbstractContainerScreenWurst implements HandledScreenAccessor {

    @Shadow
    protected Slot hoveredSlot;

    @Shadow
    protected int leftPos;

    @Shadow
    protected int topPos;

    @Shadow
    @Final
    protected int imageWidth;

    @Shadow
    @Final
    protected int imageHeight;

    @Override
    public Slot getHoveredSlot() {
        return hoveredSlot;
    }

    @Override
    public int getX() {
        return leftPos;
    }

    @Override
    public int getY() {
        return topPos;
    }

    @Override
    public int getBackgroundWidth() {
        return imageWidth;
    }

    @Override
    public int getBackgroundHeight() {
        return imageHeight;
    }
}
