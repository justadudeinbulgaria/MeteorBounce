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

package net.ccbluex.liquidbounce.injection.mixins.minecraft.text;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.VanillaTranslationSandbox;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.KeybindContents;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(KeybindContents.class)
public abstract class MixinKeybindContents {

    @Shadow
    @Final
    private String name;

    @ModifyReturnValue(method = "getNestedComponent", at = @At("RETURN"))
    private Component opsecSandboxKeybind(Component original) {
        if (!VanillaTranslationSandbox.INSTANCE.isSandboxActive()) {
            return original;
        }
        if (VanillaTranslationSandbox.INSTANCE.isVanillaKeybind(this.name)) {
            return original;
        }
        String rawKey = VanillaTranslationSandbox.INSTANCE.resolveVanillaKeybind(this.name);
        return Component.literal(rawKey);
    }

}
