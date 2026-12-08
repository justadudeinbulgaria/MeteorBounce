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

package net.ccbluex.liquidbounce.injection.mixins.minecraft.gui;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.VanillaTranslationSandbox;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(AnvilScreen.class)
public abstract class MixinAnvilScreen {

    @WrapMethod(method = "slotChanged")
    private void opsecSandboxSlotChanged(
        AbstractContainerMenu menu,
        int slot,
        ItemStack stack,
        Operation<Void> original
    ) {
        VanillaTranslationSandbox.INSTANCE.enterSandbox();
        try {
            original.call(menu, slot, stack);
        } finally {
            VanillaTranslationSandbox.INSTANCE.exitSandbox();
        }
    }

    @WrapMethod(method = "onNameChanged")
    private void opsecSandboxOnNameChanged(String name, Operation<Void> original) {
        VanillaTranslationSandbox.INSTANCE.enterSandbox();
        try {
            original.call(name);
        } finally {
            VanillaTranslationSandbox.INSTANCE.exitSandbox();
        }
    }

}
