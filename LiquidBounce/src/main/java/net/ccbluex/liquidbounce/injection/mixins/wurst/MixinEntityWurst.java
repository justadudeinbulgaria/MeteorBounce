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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Wurst events about the local player that live on Entity: water/lava state (Jesus, NoSlowdown),
 * server-set velocity (AntiKnockback) and being pushed by other entities (AntiEntityPush).
 */
@Mixin(Entity.class)
public abstract class MixinEntityWurst {

    @Inject(method = "isInWater", at = @At("RETURN"), cancellable = true)
    private void wurst$isInWater(CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this == Minecraft.getInstance().player) {
            cir.setReturnValue(WurstMixinHooks.isPlayerInWater(cir.getReturnValueZ()));
        }
    }

    @Inject(method = "isInLava", at = @At("RETURN"), cancellable = true)
    private void wurst$isInLava(CallbackInfoReturnable<Boolean> cir) {
        if ((Object) this == Minecraft.getInstance().player) {
            cir.setReturnValue(WurstMixinHooks.isPlayerInLava(cir.getReturnValueZ()));
        }
    }

    @ModifyVariable(method = "lerpMotion", at = @At("HEAD"), argsOnly = true)
    private Vec3 wurst$onLerpMotion(Vec3 motion) {
        if ((Object) this == Minecraft.getInstance().player) {
            return WurstMixinHooks.onKnockback(motion);
        }
        return motion;
    }

    /**
     * push(Entity) moves both entities apart, so the local player is affected whether it is the
     * receiver or the argument.
     */
    @Inject(method = "push(Lnet/minecraft/world/entity/Entity;)V", at = @At("HEAD"), cancellable = true)
    private void wurst$onPush(Entity other, CallbackInfo ci) {
        var player = Minecraft.getInstance().player;
        if (player != null && ((Object) this == player || other == player) && WurstMixinHooks.cancelEntityPush()) {
            ci.cancel();
        }
    }
}
