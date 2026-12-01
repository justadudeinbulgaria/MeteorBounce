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

import net.ccbluex.liquidbounce.frankenstein.bridge.WurstMixinHooks;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.multiplayer.chat.GuiMessageSource;
import net.minecraft.client.multiplayer.chat.GuiMessageTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MessageSignature;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

/**
 * Fires Wurst's ChatInputEvent for every line added to the chat (used by AntiSpam, chat filters and
 * translators). A hack can drop the line or replace it; a replacement is re-added through the same
 * method with the event suppressed.
 */
@Mixin(ChatComponent.class)
public abstract class MixinChatComponentWurst {

    @Shadow
    @Final
    public List<GuiMessage.Line> trimmedMessages;

    @Unique
    private boolean wurst$reposting;

    @Shadow
    private void addMessage(Component message, MessageSignature signature, GuiMessageSource source, GuiMessageTag tag) {
        throw new AssertionError();
    }

    @Inject(method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/multiplayer/chat/GuiMessageSource;Lnet/minecraft/client/multiplayer/chat/GuiMessageTag;)V",
        at = @At("HEAD"), cancellable = true)
    private void wurst$onAddMessage(Component message, MessageSignature signature, GuiMessageSource source,
                                     GuiMessageTag tag, CallbackInfo ci) {
        if (wurst$reposting) {
            return;
        }

        Component result = WurstMixinHooks.onChatInput(message, trimmedMessages);
        if (result == null) {
            ci.cancel();
        } else if (result != message) {
            ci.cancel();
            wurst$reposting = true;
            try {
                addMessage(result, signature, source, tag);
            } finally {
                wurst$reposting = false;
            }
        }
    }
}
