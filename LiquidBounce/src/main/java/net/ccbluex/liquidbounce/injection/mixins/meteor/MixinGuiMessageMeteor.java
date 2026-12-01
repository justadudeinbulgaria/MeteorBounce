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

package net.ccbluex.liquidbounce.injection.mixins.meteor;

import com.mojang.authlib.GameProfile;
import meteordevelopment.meteorclient.mixininterface.IGuiMessage;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Bridge for Meteor's IGuiMessage: a chat line's id (Meteor replaces earlier messages that share an
 * id, e.g. repeated toggle feedback) and sender (BetterChat player heads).
 */
@Mixin(GuiMessage.class)
public abstract class MixinGuiMessageMeteor implements IGuiMessage {

    @Unique
    private int meteor$id;

    @Unique
    private GameProfile meteor$sender;

    @Shadow
    public abstract Component content();

    @Override
    public String meteor$getText() {
        return content().getString();
    }

    @Override
    public int meteor$getId() {
        return meteor$id;
    }

    @Override
    public void meteor$setId(int id) {
        this.meteor$id = id;
    }

    @Override
    public GameProfile meteor$getSender() {
        return meteor$sender;
    }

    @Override
    public void meteor$setSender(GameProfile sender) {
        this.meteor$sender = sender;
    }
}
