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

import baritone.cache.CachedChunk;
import baritone.cache.ChunkPacker;
import net.ccbluex.liquidbounce.frankenstein.baritone.accel.NativeChunkPacker;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Packs chunks into Baritone's navigation cache with the native library. When it is off, missing or
 * returns nothing, Baritone's own Java packing runs unchanged.
 */
@Mixin(value = ChunkPacker.class, remap = false)
public abstract class MixinChunkPacker {

    @Inject(method = "pack", at = @At("HEAD"), cancellable = true, require = 0)
    private static void baritone$packNatively(LevelChunk chunk, CallbackInfoReturnable<CachedChunk> cir) {
        if (!NativeChunkPacker.shouldRun()) return;
        CachedChunk packed = NativeChunkPacker.pack(chunk);
        if (packed != null) {
            NativeChunkPacker.countLivePack();
            cir.setReturnValue(packed);
        }
    }
}
