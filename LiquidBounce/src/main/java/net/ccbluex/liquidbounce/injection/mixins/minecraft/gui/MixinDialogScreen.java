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
import net.minecraft.client.gui.screens.dialog.DialogScreen;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.server.dialog.DialogAction;
import org.spongepowered.asm.mixin.Mixin;

import java.util.Optional;

@Mixin(DialogScreen.class)
public abstract class MixinDialogScreen {

    @WrapMethod(method = "init")
    private void opsecSandboxInit(Operation<Void> original) {
        VanillaTranslationSandbox.INSTANCE.enterSandbox();
        try {
            original.call();
        } finally {
            VanillaTranslationSandbox.INSTANCE.exitSandbox();
        }
    }

    @WrapMethod(method = "runAction(Ljava/util/Optional;Lnet/minecraft/server/dialog/DialogAction;)V")
    private void opsecSandboxRunAction(
        Optional<ClickEvent> clickEvent,
        DialogAction afterAction,
        Operation<Void> original
    ) {
        VanillaTranslationSandbox.INSTANCE.enterSandbox();
        try {
            original.call(clickEvent, afterAction);
        } finally {
            VanillaTranslationSandbox.INSTANCE.exitSandbox();
        }
    }

}
