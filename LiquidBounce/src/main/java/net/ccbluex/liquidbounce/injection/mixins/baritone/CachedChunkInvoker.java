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
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.util.BitSet;
import java.util.List;
import java.util.Map;

/**
 * Baritone's CachedChunk constructor is package-private; the native packer builds chunks through it.
 * The data accessor lets the comparison endpoint check native against Java packing.
 */
@Mixin(value = CachedChunk.class, remap = false)
public interface CachedChunkInvoker {

    @Invoker("<init>")
    static CachedChunk create(int x, int z, int height, BitSet data, BlockState[] overview,
                              Map<String, List<BlockPos>> specialBlockLocations, long cacheTimestamp) {
        throw new AssertionError();
    }

    @Accessor("data")
    BitSet liquid_bounce$getData();
}
