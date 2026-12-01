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
package net.ccbluex.liquidbounce.injection.mixins.baritone;

import baritone.utils.InputOverrideHandler;
import net.ccbluex.liquidbounce.frankenstein.boat.BoatBaritoneBridge;
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenBaritoneInterceptor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Yields Baritone's {@link InputOverrideHandler} back to vanilla {@code KeyboardInput} (and
 * therefore LiquidBounce's {@code MovementInputEvent}) while {@code BoatPilot} actively owns
 * player/boat movement, then seamlessly returns control to Baritone once {@code BoatPilot}
 * finishes.
 */
@Mixin(value = InputOverrideHandler.class, remap = false)
public abstract class MixinInputOverrideHandler {

    @Shadow
    public abstract void clearAllKeys();

    @Inject(method = "inControl", at = @At("HEAD"), cancellable = true, require = 0)
    private void liquidbounce$yieldToBoatPilot(CallbackInfoReturnable<Boolean> cir) {
        if (BoatBaritoneBridge.isPilotControllingInput() || TungstenBaritoneInterceptor.isInterceptingInput()) {
            this.clearAllKeys();
            cir.setReturnValue(false);
        }
    }
}
