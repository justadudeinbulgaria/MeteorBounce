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
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Wurst events about the local player that live on Player: fluid pushing (AntiWaterPush) and the
 * air strafing speed (Flight, Speed hacks).
 */
@Mixin(Player.class)
public abstract class MixinPlayerWurst {

    @Inject(method = "isPushedByFluid", at = @At("RETURN"), cancellable = true)
    private void wurst$isPushedByFluid(CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValueZ() && (Object) this == Minecraft.getInstance().player
            && WurstMixinHooks.cancelFluidPush()) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "getFlyingSpeed", at = @At("RETURN"), cancellable = true)
    private void wurst$getFlyingSpeed(CallbackInfoReturnable<Float> cir) {
        if ((Object) this == Minecraft.getInstance().player) {
            cir.setReturnValue(WurstMixinHooks.airStrafingSpeed(cir.getReturnValueF()));
        }
    }
}
