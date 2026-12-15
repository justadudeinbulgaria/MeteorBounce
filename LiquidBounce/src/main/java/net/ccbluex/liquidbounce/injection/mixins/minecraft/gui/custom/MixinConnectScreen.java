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

package net.ccbluex.liquidbounce.injection.mixins.minecraft.gui.custom;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.netty.channel.ChannelFuture;
import net.ccbluex.liquidbounce.api.thirdparty.IpInfoApi;
import net.ccbluex.liquidbounce.event.EventManager;
import net.ccbluex.liquidbounce.event.events.ServerConnectEvent;
import net.ccbluex.liquidbounce.features.misc.SelfDestruct;
import net.ccbluex.liquidbounce.features.misc.proxy.ProxyManager;
import net.ccbluex.liquidbounce.injection.mixins.minecraft.gui.MixinScreen;
import net.ccbluex.liquidbounce.integration.loading.LoadingScreenBridge;
import net.ccbluex.liquidbounce.integration.loading.LoadingScreenTracker;
import net.ccbluex.liquidbounce.integration.loading.LoadingSnapshot;
import net.ccbluex.liquidbounce.utils.text.PlainText;
import net.ccbluex.liquidbounce.utils.text.TextList;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.TransferState;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerNameResolver;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.EventLoopGroupHolder;
import org.jetbrains.annotations.NotNull;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyConstant;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Optional;

import static net.ccbluex.liquidbounce.utils.text.TextExtensionsKt.hideSensitiveAddress;

@Mixin(ConnectScreen.class)
public abstract class MixinConnectScreen extends MixinScreen implements LoadingScreenBridge {

    @Shadow
    private volatile @Nullable Connection connection;

    @Shadow
    private @Nullable ChannelFuture channelFuture;

    @Shadow
    private volatile boolean aborted;

    @Shadow
    @Final
    private Screen parent;

    @Shadow
    private Component status;

    @Shadow
    @Final
    private Component connectFailedTitle;

    @Shadow
    public abstract void connect(
        Minecraft client, ServerAddress address, ServerData info, @Nullable TransferState cookieStorage);

    @Unique
    private ServerAddress serverAddress = null;

    @Inject(method = "updateStatus", at = @At("TAIL"))
    private void onStatusUpdated(Component status, CallbackInfo ci) {
        LoadingScreenTracker.notifyStatusChanged();
    }

    @Unique
    @Override
    public @NotNull LoadingSnapshot liquidbounce$loadingSnapshot() {
        String statusText = this.status != null && !this.status.getString().isBlank()
            ? this.status.getString()
            : "Connecting...";

        String substatus = null;
        var clientConnection = this.connection;
        var addr = this.serverAddress;
        if (clientConnection != null && addr != null && !SelfDestruct.INSTANCE.isDestructed()) {
            substatus = getConnectionDetails(clientConnection, addr).getString();
        } else if (addr != null) {
            substatus = String.format("%s:%s", hideSensitiveAddress(addr.getHost()), addr.getPort());
        }

        return new LoadingSnapshot(
            true,
            "connect",
            "Connecting to Server",
            statusText,
            substatus,
            null,
            "cancel",
            CommonComponents.GUI_CANCEL.getString()
        );
    }

    @Unique
    @Override
    public boolean liquidbounce$performLoadingAction(@NotNull String action) {
        if (!"cancel".equals(action)) {
            return false;
        }

        ProxyManager.INSTANCE.clearSessionBypass();
        synchronized (this) {
            this.aborted = true;
            if (this.channelFuture != null) {
                this.channelFuture.cancel(true);
                this.channelFuture = null;
            }
            if (this.connection != null) {
                this.connection.disconnect(ConnectScreen.ABORT_CONNECTION);
            }
        }
        if (this.minecraft != null) {
            this.minecraft.gui.setScreen(this.parent);
        }
        return true;
    }

    @Inject(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;centeredText(Lnet/minecraft/client/gui/Font;Lnet/minecraft/network/chat/Component;III)V"))
    private void injectRender(GuiGraphicsExtractor context, int mouseX, int mouseY, float delta, final CallbackInfo callback) {
        /*
         * Make a text demonstration of the connection status
         * This is useful for debugging the connection trace
         *
         * Looks like this: Client <> Proxy <> Server
         *
         * For Client, it should show the actual client IP
         * For Proxy, it should show the proxy IP
         * For Server, it should show the server IP
         */

        var clientConnection = this.connection;
        var serverAddress = this.serverAddress;

        if (clientConnection == null || this.serverAddress == null || SelfDestruct.INSTANCE.isDestructed()) {
            return;
        }

        var connectionDetails = getConnectionDetails(clientConnection, serverAddress);
        context.centeredText(this.font, connectionDetails, this.width / 2,
            this.height / 2 - 60, -1);
    }


    @Inject(method = "connect(Lnet/minecraft/client/Minecraft;Lnet/minecraft/client/multiplayer/resolver/ServerAddress;Lnet/minecraft/client/multiplayer/ServerData;Lnet/minecraft/client/multiplayer/TransferState;)V", at = @At("HEAD"), cancellable = true)
    private void injectConnect(Minecraft client, ServerAddress address, ServerData info, TransferState cookieStorage, CallbackInfo ci) {
        this.serverAddress = address;
        var event = EventManager.INSTANCE.callEvent(new ServerConnectEvent((ConnectScreen) (Object) this, address, info, cookieStorage));

        if (event.isCancelled()) {
            ci.cancel();
            return;
        }

        var bedrockPolicy = ProxyManager.INSTANCE.evaluateBedrockPolicy(info);
        if (bedrockPolicy == ProxyManager.BedrockProxyPolicy.FAIL_CLOSED_BEDROCK) {
            ProxyManager.INSTANCE.clearSessionBypass();
            this.aborted = true;
            client.gui.setScreen(new DisconnectedScreen(
                this.parent,
                this.connectFailedTitle,
                Component.literal(ProxyManager.BEDROCK_FAIL_CLOSED_MESSAGE)
            ));
            ci.cancel();
            return;
        }

        if (ProxyManager.INSTANCE.shouldBlockAutoDetectWithProxy(info)) {
            ProxyManager.INSTANCE.clearSessionBypass();
            this.aborted = true;
            client.gui.setScreen(new DisconnectedScreen(
                this.parent,
                this.connectFailedTitle,
                Component.literal(ProxyManager.AUTO_DETECT_PROXY_BLOCK_MESSAGE)
            ));
            ci.cancel();
            return;
        }

        if (bedrockPolicy == ProxyManager.BedrockProxyPolicy.BYPASS_BEDROCK) {
            ProxyManager.INSTANCE.markSessionBypass("Bedrock UDP");
        } else if (ProxyManager.INSTANCE.getCurrentProxy() != null
            && ProxyManager.isLoopbackTargetHost(address.getHost())) {
            ProxyManager.INSTANCE.markSessionBypass("Loopback");
        } else {
            ProxyManager.INSTANCE.clearSessionBypass();
        }
    }

    @ModifyConstant(method = "extractRenderState", constant = @Constant(intValue = 50))
    private int modifyStatusY(int original) {
        return original + 30;
    }

    @Unique
    private Component getConnectionDetails(Connection clientConnection, ServerAddress serverAddress) {
        // This will either be the socket address or the server address
        var socketAddr = getSocketAddress(clientConnection, serverAddress);
        var serverAddr = String.format(
                "%s:%s",
                hideSensitiveAddress(serverAddress.getHost()),
                serverAddress.getPort()
        );
        var ipInfo = IpInfoApi.INSTANCE.getCurrent();

        var spacer = PlainText.of(" ⟺ ", ChatFormatting.DARK_GRAY);

        var textParts = new ArrayList<Component>();

        var client = PlainText.of("Client", ChatFormatting.BLUE);
        textParts.add(client);

        if (ipInfo != null) {
            var country = ipInfo.getCountry();

            if (country != null) {
                textParts.add(PlainText.of(" (", ChatFormatting.DARK_GRAY));
                textParts.add(PlainText.of(country, ChatFormatting.BLUE));
                textParts.add(PlainText.of(")", ChatFormatting.DARK_GRAY));
            }
        }
        textParts.add(spacer);

        var proxySnapshot = ProxyManager.INSTANCE.sessionSnapshot();
        if (proxySnapshot.getActive() && proxySnapshot.getHost() != null) {
            var proxyText = new StringBuilder();
            proxyText.append(proxySnapshot.getType() != null ? proxySnapshot.getType() : "PROXY");
            proxyText.append(' ');
            proxyText.append(hideSensitiveAddress(proxySnapshot.getHost()));
            proxyText.append(':');
            proxyText.append(proxySnapshot.getPort());
            if (proxySnapshot.getCountry() != null && !proxySnapshot.getCountry().isBlank()) {
                proxyText.append(" (").append(proxySnapshot.getCountry()).append(')');
            }
            if (proxySnapshot.getRemoteDns()) {
                proxyText.append(" · Remote DNS");
            }
            textParts.add(PlainText.of(proxyText.toString(), ChatFormatting.AQUA));
            textParts.add(spacer);
        } else if (proxySnapshot.getBypassed()) {
            var reason = proxySnapshot.getBypassReason() != null ? proxySnapshot.getBypassReason() : "Direct";
            textParts.add(PlainText.of("Bypassed (" + reason + ")", ChatFormatting.GOLD));
            textParts.add(spacer);
        } else {
            var socket = PlainText.of(socketAddr, ChatFormatting.RED);
            textParts.add(socket);
            textParts.add(spacer);
        }

        var server = PlainText.of(serverAddr, ChatFormatting.GREEN);
        textParts.add(server);

        return TextList.of(textParts);
    }

    @Unique
    private static String getSocketAddress(Connection clientConnection, ServerAddress serverAddress) {
        String socketAddr;
        if (clientConnection.getRemoteAddress() instanceof InetSocketAddress address) {
            // In this we do not redact the host string - it is usually not sensitive
            var hostString = address.getHostString();
            var hostAddress = address.isUnresolved() ?
                    "<unresolved>" :
                    address.getAddress().getHostAddress();

            if (hostString.equals(serverAddress.getHost())) {
                socketAddr = String.format("%s:%s", hostAddress, address.getPort());
            } else {
                socketAddr = String.format("%s/%s:%s", hostString, hostAddress, address.getPort());
            }
        } else {
            socketAddr = "<unknown>";
        }
        return socketAddr;
    }

}

@Mixin(targets = "net.minecraft.client.gui.screens.ConnectScreen$1")
abstract class MixinConnectScreenThread {

    @Shadow
    @Final
    ServerData val$server;

    @WrapOperation(
        method = "run",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/resolver/ServerNameResolver;resolveAddress(Lnet/minecraft/client/multiplayer/resolver/ServerAddress;)Ljava/util/Optional;"
        )
    )
    private Optional<ResolvedServerAddress> hookRemoteDnsResolve(
        ServerNameResolver instance,
        ServerAddress address,
        Operation<Optional<ResolvedServerAddress>> original
    ) {
        if (!ProxyManager.isLoopbackTargetHost(address.getHost())
            && ProxyManager.INSTANCE.shouldResolveDnsRemotely(this.val$server)) {
            return Optional.of(
                ProxyManager.INSTANCE.unresolvedServerAddress(address.getHost(), address.getPort())
            );
        }
        return original.call(instance, address);
    }

    @WrapOperation(
        method = "run",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/Connection;connect(Ljava/net/InetSocketAddress;Lnet/minecraft/server/network/EventLoopGroupHolder;Lnet/minecraft/network/Connection;)Lio/netty/channel/ChannelFuture;"
        )
    )
    private ChannelFuture hookBedrockBypassConnect(
        InetSocketAddress address,
        EventLoopGroupHolder groupHolder,
        Connection connection,
        Operation<ChannelFuture> original
    ) {
        if (ProxyManager.INSTANCE.evaluateBedrockPolicy(this.val$server)
            != ProxyManager.BedrockProxyPolicy.BYPASS_BEDROCK
            && !ProxyManager.isLoopbackSocketAddress(address)) {
            return original.call(address, groupHolder, connection);
        }

        ProxyManager.INSTANCE.enterConnectBypass();
        try {
            return original.call(address, groupHolder, connection);
        } finally {
            ProxyManager.INSTANCE.exitConnectBypass();
        }
    }

}
