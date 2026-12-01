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

import baritone.api.utils.BlockOptionalMetaLookup;
import baritone.cache.FasterWorldScanner;
import net.ccbluex.liquidbounce.frankenstein.baritone.accel.NativeSectionScanner;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * Baritone's block scan (mining, StashFinder, LootRunner) through the native library, and its
 * palette read without serialising the palette through a network buffer. With NativeBaritone off
 * or the library missing, Baritone's own code runs unchanged.
 */
@Mixin(value = FasterWorldScanner.class, remap = false)
public abstract class MixinFasterWorldScanner {

    @Inject(method = "visitSection", at = @At("HEAD"), cancellable = true, require = 0)
    private void baritone$visitNatively(BlockOptionalMetaLookup lookup, LevelChunkSection section, List<BlockPos> blocks,
                                        long chunkX, int sectionY, long chunkZ, CallbackInfo ci) {
        if (NativeSectionScanner.visit(lookup, section, blocks, chunkX, sectionY, chunkZ)) ci.cancel();
    }

    @Inject(method = "getPalette", at = @At("HEAD"), cancellable = true, require = 0)
    private static void baritone$readPaletteDirectly(Palette<BlockState> palette,
                                                     CallbackInfoReturnable<BlockState[]> cir) {
        BlockState[] states = NativeSectionScanner.paletteStates(palette);
        if (states != null) cir.setReturnValue(states);
    }
}
