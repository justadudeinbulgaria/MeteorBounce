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

import meteordevelopment.meteorclient.mixininterface.IGuiMessageVisible;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Bridge for Meteor's IGuiMessageVisible (BetterChat draws player heads on the first line of an entry).
 */
@Mixin(GuiMessage.Line.class)
public abstract class MixinGuiMessageLineMeteor implements IGuiMessageVisible {

    @Unique
    private boolean meteor$startOfEntry;

    @Override
    public boolean meteor$isStartOfEntry() {
        return meteor$startOfEntry;
    }

    @Override
    public void meteor$setStartOfEntry(boolean startOfEntry) {
        this.meteor$startOfEntry = startOfEntry;
    }
}
