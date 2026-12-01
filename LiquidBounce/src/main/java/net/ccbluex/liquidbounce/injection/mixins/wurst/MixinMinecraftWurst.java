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

import net.minecraft.client.Minecraft;
import net.minecraft.client.User;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstEventTransmuter;
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstMixinHooks;
import net.wurstclient.mixinterface.ILocalPlayer;
import net.wurstclient.mixinterface.IMinecraftClient;
import net.wurstclient.mixinterface.IMultiPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Bridge for Wurst Client's IMinecraftClient interface, required for the
 * headless Wurst sandbox (WurstClient.IMC). Unlike upstream, the Wurst session
 * override does not create ProfileKeyPairManagers - alt switching UI is not
 * part of the sandbox, so a plain field store is sufficient.
 */
@Mixin(Minecraft.class)
public abstract class MixinMinecraftWurst implements IMinecraftClient {

    @Shadow
    public MultiPlayerGameMode gameMode;

    @Shadow
    public LocalPlayer player;

    @Unique
    private User wurstSession;

    @Override
    public ILocalPlayer getPlayer() {
        return (ILocalPlayer) player;
    }

    @Override
    public IMultiPlayerGameMode getInteractionManager() {
        return (IMultiPlayerGameMode) gameMode;
    }

    @Override
    public User getWurstSession() {
        return wurstSession;
    }

    @Override
    public void setWurstSession(User session) {
        this.wurstSession = session;
    }


    /**
     * Fires Wurst's RightClickEvent, as upstream Wurst's MinecraftClientMixin does
     * (used by FastPlace, AutoFish, BuildRandom and other hacks).
     */
    @Inject(method = "startUseItem", at = @At("HEAD"), cancellable = true)
    private void wurst$onRightClick(CallbackInfo ci) {
        if (WurstEventTransmuter.INSTANCE.onRightClick()) {
            ci.cancel();
        }
    }

    /**
     * Fires Wurst's HandleBlockBreakingEvent, as upstream Wurst's MinecraftClientMixin does.
     */
    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void wurst$onContinueAttack(boolean leftClick, CallbackInfo ci) {
        if (WurstMixinHooks.cancelBlockBreaking()) {
            ci.cancel();
        }
    }

    /**
     * Fires Wurst's LeftClickEvent, as upstream Wurst's MinecraftClientMixin does.
     */
    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void wurst$onLeftClick(CallbackInfoReturnable<Boolean> cir) {
        if (WurstEventTransmuter.INSTANCE.onLeftClick()) {
            cir.setReturnValue(false);
        }
    }
}
