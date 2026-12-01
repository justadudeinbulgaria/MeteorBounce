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

import meteordevelopment.meteorclient.mixininterface.IChatHud;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import java.util.List;
import org.spongepowered.asm.mixin.Final;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import meteordevelopment.meteorclient.mixininterface.IGuiMessage;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Bridge for Meteor Client's IChatHud interface, required for the headless
 * Meteor sandbox (ChatUtils.sendMsg(), used for module chat feedback).
 * Meteor's message-id replacement needs its chat queue injections, which are
 * not loaded; here we simply display the message.
 */
@Mixin(ChatComponent.class)
public abstract class MixinChatComponentMeteor implements IChatHud {

    @Shadow
    public abstract void addClientSystemMessage(Component message);

    @Shadow
    @Final
    public List<GuiMessage> allMessages;

    @Shadow
    protected abstract void refreshTrimmedMessages();

    /**
     * Meteor passes an id to replace its earlier message with the same id (toggle feedback, progress
     * lines) instead of stacking copies. id 0 means "no id".
     */
    @Override
    public void meteor$add(Component message, int id) {
        if (id != 0 && allMessages.removeIf(m -> ((IGuiMessage) (Object) m).meteor$getId() == id)) {
            refreshTrimmedMessages();
        }

        addClientSystemMessage(message);

        if (id != 0 && !allMessages.isEmpty()) {
            ((IGuiMessage) (Object) allMessages.getFirst()).meteor$setId(id);
        }
    }

}
