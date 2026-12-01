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

import meteordevelopment.meteorclient.mixininterface.IMinecraft;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Bridge for Meteor's IMinecraft interface (used by AutoClicker and other modules through
 * Utils.rightClick). Meteor's own MinecraftClientMixin is not applied in the sandbox, so the cast
 * failed with a ClassCastException.
 */
@Mixin(Minecraft.class)
public abstract class MixinMinecraftMeteor implements IMinecraft {

    @Shadow
    protected abstract void startUseItem();

    @Override
    public void meteor$rightClick() {
        // Meteor calls this from its tick handlers, which run on the game thread
        startUseItem();
    }
}
