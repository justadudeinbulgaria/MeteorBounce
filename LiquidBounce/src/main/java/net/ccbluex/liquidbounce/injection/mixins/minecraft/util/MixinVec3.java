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

package net.ccbluex.liquidbounce.injection.mixins.minecraft.util;

import meteordevelopment.meteorclient.mixininterface.IVec3;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Makes Minecraft's Vec3 compatible with Meteor Client's mutation interface.
 * This is required for the headless Meteor sandbox so modules such as LongJump
 * can cast the movement Vec3 to IVec3 without crashing.
 */
@Mixin(Vec3.class)
public abstract class MixinVec3 implements IVec3 {

    @Override
    public Vec3 meteor$set(double x, double y, double z) {
        // Fields are made mutable by LiquidBounce's access widener.
        ((Vec3) (Object) this).x = x;
        ((Vec3) (Object) this).y = y;
        ((Vec3) (Object) this).z = z;
        return (Vec3) (Object) this;
    }

    @Override
    public Vec3 meteor$setXZ(double x, double z) {
        ((Vec3) (Object) this).x = x;
        ((Vec3) (Object) this).z = z;
        return (Vec3) (Object) this;
    }

    @Override
    public Vec3 meteor$setY(double y) {
        ((Vec3) (Object) this).y = y;
        return (Vec3) (Object) this;
    }

}
