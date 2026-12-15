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
package net.ccbluex.liquidbounce.injection.mixins.minecraft.server;

import com.mojang.authlib.GameProfile;
import net.ccbluex.liquidbounce.frankenstein.split.SplitLocalLanAuthorizer;
import net.ccbluex.liquidbounce.interfaces.ISplitLocalIntegratedServer;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.login.ServerboundHelloPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Allows an allowlisted cracked/offline Split Client Secondary process connecting over loopback
 * ({@code 127.0.0.1}/{@code ::1}) to join a Split-published singleplayer world while preserving
 * online Mojang authentication for all other connections.
 */
@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class MixinServerLoginPacketListenerImpl {

    @Shadow
    @Final
    private MinecraftServer server;

    @Shadow
    @Final
    private Connection connection;

    @Shadow
    private String requestedUsername;

    @Shadow
    protected abstract void startClientVerification(GameProfile profile);

    @Inject(
        method = "handleHello",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/server/MinecraftServer;usesAuthentication()Z"
        ),
        cancellable = true
    )
    private void liquidbounce$allowLoopbackSplitOfflineLogin(
        ServerboundHelloPacket packet,
        CallbackInfo ci
    ) {
        if (this.server instanceof ISplitLocalIntegratedServer splitServer &&
            SplitLocalLanAuthorizer.shouldAcceptOfflineLoopbackLogin(
                splitServer.liquidbounce$isLocalSplitPublished(),
                this.connection.getRemoteAddress(),
                this.requestedUsername,
                splitServer.liquidbounce$getAllowedOfflineSplitUsername()
            )) {
            this.startClientVerification(UUIDUtil.createOfflineProfile(this.requestedUsername));
            ci.cancel();
        }
    }
}
