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

package net.ccbluex.liquidbounce.injection.mixins.wurst;

import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.wurstclient.mixinterface.ISimpleOption;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Bridge for Wurst Client's ISimpleOption interface, required for the headless
 * Wurst sandbox (e.g. FullBright forcing gamma). Mirrors upstream Wurst's
 * OptionInstanceMixin.
 */
@Mixin(OptionInstance.class)
public abstract class MixinOptionInstanceWurst<T> implements ISimpleOption<T> {

    @Shadow
    private T value;

    @Shadow
    @Final
    private OptionInstance.ValueUpdateListener<? super T> onValueUpdate;

    @Override
    public void forceSetValue(T newValue) {
        if (!Minecraft.getInstance().isRunning()) {
            value = newValue;
            return;
        }

        if (!Objects.equals(value, newValue)) {
            value = newValue;
            onValueUpdate.valueChanged(value);
        }
    }

}
