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
package net.ccbluex.liquidbounce.injection.mixins.minecraft.client.sounds;

import net.ccbluex.liquidbounce.frankenstein.split.SplitWindowController;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Applies transient Focus-Follows-Audio muting across all {@link SoundSource} categories while
 * {@link SplitWindowController#isMutedBySplit()} is active, without mutating {@code mc.options}.
 */
@Mixin(SoundEngine.class)
public abstract class MixinSoundEngine {

    @Inject(
        method = "calculateVolume(FLnet/minecraft/sounds/SoundSource;)F",
        at = @At("HEAD"),
        cancellable = true
    )
    private void liquidbounce$muteWhenUnfocusedInSplit(
        float volume,
        SoundSource source,
        CallbackInfoReturnable<Float> cir
    ) {
        if (SplitWindowController.isMutedBySplit()) {
            cir.setReturnValue(0.0f);
        }
    }
}
