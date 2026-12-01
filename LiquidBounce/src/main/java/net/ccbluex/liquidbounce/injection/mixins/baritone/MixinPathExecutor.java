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

import baritone.api.pathing.calc.IPath;
import baritone.pathing.path.PathExecutor;
import net.ccbluex.liquidbounce.frankenstein.boat.BoatBaritoneBridge;
import net.ccbluex.liquidbounce.frankenstein.tungsten.TungstenBaritoneInterceptor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Synchronizes Baritone's {@link PathExecutor} cursor ({@code pathPosition}) and resets
 * {@code ticksAway} while {@code BoatPilot} is actively piloting a boat or breaking/collecting
 * it, so Baritone neither times out its movement nor cancels the path before resuming walking.
 */
@Mixin(value = PathExecutor.class, remap = false)
public abstract class MixinPathExecutor {

    @Shadow
    @Final
    private IPath path;

    @Shadow
    private int pathPosition;

    @Shadow
    private int ticksAway;

    @Shadow
    protected abstract void onChangeInPathPosition();

    @Inject(method = "onTick", at = @At("HEAD"), cancellable = true, require = 0)
    private void liquidbounce$onTickBoatOverride(CallbackInfoReturnable<Boolean> cir) {
        if (this.path == null) {
            return;
        }
        int nextPos = BoatBaritoneBridge.overridePathExecutorTick(this.path.positions(), this.pathPosition);
        if (nextPos < 0) {
            nextPos = TungstenBaritoneInterceptor.overridePathExecutorTick(this.path.positions(), this.pathPosition);
        }
        if (nextPos >= 0) {
            if (this.pathPosition != nextPos) {
                this.pathPosition = nextPos;
                this.onChangeInPathPosition();
            }
            this.ticksAway = 0;
            cir.setReturnValue(false);
        }
    }
}
