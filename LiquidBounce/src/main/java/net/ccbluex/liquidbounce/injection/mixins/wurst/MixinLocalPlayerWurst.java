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

import net.ccbluex.liquidbounce.frankenstein.bridge.WurstMixinHooks;
import net.minecraft.client.player.LocalPlayer;
import net.wurstclient.mixinterface.ILocalPlayer;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Bridge for Wurst Client's ILocalPlayer interface. Upstream implements the
 * bypass via its own mixin chain; the sandbox simply reports the vanilla
 * in-water state.
 */
@Mixin(LocalPlayer.class)
public abstract class MixinLocalPlayerWurst implements ILocalPlayer {

    @Override
    public boolean isTouchingWaterBypass() {
        // The real state, without the IsPlayerInWater event that hacks use to fake it
        WurstMixinHooks.bypassWaterEvent = true;
        try {
            return ((LocalPlayer) (Object) this).isInWater();
        } finally {
            WurstMixinHooks.bypassWaterEvent = false;
        }
    }

}
