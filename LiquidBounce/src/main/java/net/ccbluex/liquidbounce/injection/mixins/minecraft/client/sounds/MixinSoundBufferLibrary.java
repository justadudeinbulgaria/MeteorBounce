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

import net.ccbluex.liquidbounce.integration.audio.MenuMusicManager;
import net.minecraft.client.sounds.AudioStream;
import net.minecraft.client.sounds.SoundBufferLibrary;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

/**
 * Feeds MeteorBounce's infinite real-time generative dark-cosmic ambient synthesizer directly
 * into Minecraft's streaming OpenAL audio pipeline with zero disk assets.
 */
@Mixin(SoundBufferLibrary.class)
public abstract class MixinSoundBufferLibrary {

    @Inject(method = "getStream", at = @At("HEAD"), cancellable = true)
    private void interceptCosmicMenuStream(
        Identifier resourceLocation,
        boolean isWrapper,
        CallbackInfoReturnable<CompletableFuture<AudioStream>> cir
    ) {
        if (MenuMusicManager.shouldInterceptStream(resourceLocation)) {
            cir.setReturnValue(CompletableFuture.completedFuture(MenuMusicManager.createLiveStream()));
        }
    }
}
