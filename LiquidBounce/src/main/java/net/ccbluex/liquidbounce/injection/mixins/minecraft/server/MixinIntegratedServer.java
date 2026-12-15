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

import net.ccbluex.liquidbounce.interfaces.ISplitLocalIntegratedServer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.HttpUtil;
import net.minecraft.world.level.GameType;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.io.IOException;
import java.net.InetAddress;

/**
 * Publishes an {@link IntegratedServer} exclusively on {@code 127.0.0.1} without spawning a
 * {@link net.minecraft.client.server.LanServerPinger} multicast announcer.
 */
@Mixin(IntegratedServer.class)
public abstract class MixinIntegratedServer implements ISplitLocalIntegratedServer {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    private int publishedPort;

    @Shadow
    protected abstract void setMultiplayerScope(MinecraftServer.MultiplayerScope scope);

    @Shadow
    protected abstract void updateCommandsAllowedForOtherPlayers();

    @Shadow
    public abstract void setGameTypeForOtherPlayers(GameType gameType);

    @Shadow
    public abstract void setCommandsAllowedForOtherPlayers(boolean allowCommands);

    @Shadow
    public abstract boolean isPublished();

    @Unique
    private volatile boolean liquidbounce$localSplitPublished;

    @Unique
    private volatile @Nullable String liquidbounce$allowedOfflineUsername;

    @Override
    public int liquidbounce$publishLocalSplit(
        GameType gameType,
        boolean allowCommands,
        @Nullable String allowedOfflineUsername
    ) throws IOException {
        if (this.isPublished()) {
            if (this.liquidbounce$localSplitPublished && this.publishedPort > 0) {
                if (gameType != null) {
                    this.setGameTypeForOtherPlayers(gameType);
                }
                this.setCommandsAllowedForOtherPlayers(allowCommands);
                this.updateCommandsAllowedForOtherPlayers();
                this.liquidbounce$allowedOfflineUsername = allowedOfflineUsername;
                return this.publishedPort;
            }
            throw new IOException(
                "Integrated server is already published outside Split Client on port " + this.publishedPort
            );
        }

        if (gameType != null) {
            this.setGameTypeForOtherPlayers(gameType);
        }
        this.setCommandsAllowedForOtherPlayers(allowCommands);

        this.minecraft.prepareForMultiplayer();
        var clientConnection = this.minecraft.getConnection();
        if (clientConnection != null) {
            clientConnection.prepareKeyPair();
        }

        int port = HttpUtil.getAvailablePort();
        ((MinecraftServer) (Object) this)
            .getConnection()
            .startTcpServerListener(InetAddress.getLoopbackAddress(), port);

        this.publishedPort = port;
        this.setMultiplayerScope(MinecraftServer.MultiplayerScope.LAN);
        this.updateCommandsAllowedForOtherPlayers();
        this.liquidbounce$localSplitPublished = true;
        this.liquidbounce$allowedOfflineUsername = allowedOfflineUsername;
        return port;
    }

    @Override
    public boolean liquidbounce$isLocalSplitPublished() {
        return this.liquidbounce$localSplitPublished && this.isPublished();
    }

    @Override
    public @Nullable String liquidbounce$getAllowedOfflineSplitUsername() {
        return this.liquidbounce$allowedOfflineUsername;
    }

    @Override
    public void liquidbounce$setAllowedOfflineSplitUsername(@Nullable String username) {
        this.liquidbounce$allowedOfflineUsername = username;
    }

    @Inject(method = "teardownPublishedState", at = @At("RETURN"))
    private void liquidbounce$resetSplitPublishedState(CallbackInfo ci) {
        this.liquidbounce$localSplitPublished = false;
        this.liquidbounce$allowedOfflineUsername = null;
    }
}
