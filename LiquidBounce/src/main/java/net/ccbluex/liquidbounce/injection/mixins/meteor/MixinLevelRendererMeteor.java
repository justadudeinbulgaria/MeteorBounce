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

import com.mojang.blaze3d.pipeline.RenderTarget;
import meteordevelopment.meteorclient.mixininterface.ILevelRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Bridge for Meteor's ILevelRenderer: shader ESP modes temporarily swap the entity outline target.
 */
@Mixin(LevelRenderer.class)
public abstract class MixinLevelRendererMeteor implements ILevelRenderer {

    @Shadow
    @Final
    @Mutable
    private RenderTarget entityOutlineTarget;

    @Unique
    private final Deque<RenderTarget> meteor$outlineTargets = new ArrayDeque<>();

    @Override
    public void meteor$pushEntityOutlineFramebuffer(RenderTarget target) {
        meteor$outlineTargets.push(entityOutlineTarget);
        entityOutlineTarget = target;
    }

    @Override
    public void meteor$popEntityOutlineFramebuffer() {
        if (!meteor$outlineTargets.isEmpty()) {
            entityOutlineTarget = meteor$outlineTargets.pop();
        }
    }
}
