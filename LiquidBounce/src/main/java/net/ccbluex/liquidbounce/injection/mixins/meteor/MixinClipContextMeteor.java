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

import meteordevelopment.meteorclient.mixininterface.IClipContext;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Bridge for Meteor's IClipContext: CrystalAura reuses one raycast context for its exposure checks.
 */
@Mixin(ClipContext.class)
public abstract class MixinClipContextMeteor implements IClipContext {

    @Shadow @Final @Mutable private Vec3 from;
    @Shadow @Final @Mutable private Vec3 to;
    @Shadow @Final @Mutable private ClipContext.Block block;
    @Shadow @Final @Mutable private ClipContext.Fluid fluid;
    @Shadow @Final @Mutable private CollisionContext collisionContext;

    @Override
    public void meteor$set(Vec3 from, Vec3 to, ClipContext.Block block, ClipContext.Fluid fluid, Entity entity) {
        this.from = from;
        this.to = to;
        this.block = block;
        this.fluid = fluid;
        this.collisionContext = entity == null ? CollisionContext.empty() : CollisionContext.of(entity);
    }
}
