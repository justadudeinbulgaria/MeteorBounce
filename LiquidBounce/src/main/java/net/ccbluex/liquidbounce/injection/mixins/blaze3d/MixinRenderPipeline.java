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

package net.ccbluex.liquidbounce.injection.mixins.blaze3d;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import meteordevelopment.meteorclient.mixininterface.IRenderPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Applies Meteor Client's IRenderPipeline interface to RenderPipeline.
 * This is required for the headless Meteor sandbox: ExtendedRenderPipelineBuilder
 * casts every built pipeline to IRenderPipeline, which normally comes from
 * Meteor's own RenderPipelineMixin (not loaded in this Frankenstein setup).
 */
@Mixin(RenderPipeline.class)
public abstract class MixinRenderPipeline implements IRenderPipeline {

    @Unique
    private boolean meteor$lineSmooth;

    @Override
    public void meteor$setLineSmooth(boolean lineSmooth) {
        this.meteor$lineSmooth = lineSmooth;
    }

    @Override
    public boolean meteor$getLineSmooth() {
        return meteor$lineSmooth;
    }

}
