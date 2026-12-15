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
package net.ccbluex.liquidbounce.injection.mixins.minecraft.multiplayer;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.netty.bootstrap.AbstractBootstrap;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler;
import io.netty.resolver.NoopAddressResolverGroup;
import net.ccbluex.liquidbounce.features.misc.proxy.ProxyManager;
import net.minecraft.ChatFormatting;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.ServerStatusPinger;
import net.minecraft.client.multiplayer.resolver.ResolvedServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.multiplayer.resolver.ServerNameResolver;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.EventLoopGroupHolder;
import net.minecraft.util.debugchart.LocalSampleLogger;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Optional;

@Mixin(ServerStatusPinger.class)
public abstract class MixinServerStatusPinger {

    @Shadow
    private void onPingFailed(Component reason, ServerData data) {
    }

    @Inject(method = "pingServer", at = @At("HEAD"), cancellable = true)
    private void hookBedrockPingPolicy(
        ServerData data,
        Runnable onPersistentDataChange,
        Runnable onPongResponse,
        EventLoopGroupHolder groupHolder,
        CallbackInfo ci
    ) {
        if (ProxyManager.INSTANCE.evaluateBedrockPolicy(data)
            == ProxyManager.BedrockProxyPolicy.FAIL_CLOSED_BEDROCK) {
            this.onPingFailed(Component.literal(ProxyManager.BEDROCK_FAIL_CLOSED_MESSAGE), data);
            data.motd = Component.literal("Proxy blocks Bedrock UDP").withStyle(ChatFormatting.RED);
            data.setState(ServerData.State.UNREACHABLE);
            ci.cancel();
        }
    }

    @WrapOperation(
        method = "pingServer",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/multiplayer/resolver/ServerNameResolver;resolveAddress(Lnet/minecraft/client/multiplayer/resolver/ServerAddress;)Ljava/util/Optional;"
        )
    )
    private Optional<ResolvedServerAddress> hookRemoteDnsPingResolve(
        ServerNameResolver instance,
        ServerAddress address,
        Operation<Optional<ResolvedServerAddress>> original,
        @Local(argsOnly = true) ServerData data
    ) {
        if (!ProxyManager.isLoopbackTargetHost(address.getHost())
            && ProxyManager.INSTANCE.shouldProxyServerListPing(data)
            && ProxyManager.INSTANCE.shouldResolveDnsRemotely(data)) {
            return Optional.of(
                ProxyManager.INSTANCE.unresolvedServerAddress(address.getHost(), address.getPort())
            );
        }
        return original.call(instance, address);
    }

    @WrapOperation(
        method = "pingServer",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/Connection;connectToServer(Ljava/net/InetSocketAddress;Lnet/minecraft/server/network/EventLoopGroupHolder;Lnet/minecraft/util/debugchart/LocalSampleLogger;)Lnet/minecraft/network/Connection;"
        )
    )
    private Connection hookPingConnectProxyPolicy(
        InetSocketAddress address,
        EventLoopGroupHolder groupHolder,
        @Nullable LocalSampleLogger logger,
        Operation<Connection> original,
        @Local(argsOnly = true) ServerData data
    ) {
        if (!ProxyManager.isLoopbackSocketAddress(address)
            && ProxyManager.INSTANCE.shouldProxyServerListPing(data)) {
            return original.call(address, groupHolder, logger);
        }
        ProxyManager.INSTANCE.enterConnectBypass();
        try {
            return original.call(address, groupHolder, logger);
        } finally {
            ProxyManager.INSTANCE.exitConnectBypass();
        }
    }

    @WrapOperation(
        method = "pingLegacyServer",
        at = @At(
            value = "INVOKE",
            target = "Lio/netty/bootstrap/Bootstrap;handler(Lio/netty/channel/ChannelHandler;)Lio/netty/bootstrap/AbstractBootstrap;"
        ),
        require = 0
    )
    private AbstractBootstrap<Bootstrap, Channel> hookLegacyPingHandler(
        Bootstrap bootstrap,
        ChannelHandler handler,
        Operation<AbstractBootstrap<Bootstrap, Channel>> original,
        @Local(argsOnly = true) ServerData data
    ) {
        if (ProxyManager.INSTANCE.shouldProxyServerListPing(data)) {
            return original.call(bootstrap, ProxyManager.INSTANCE.wrapLegacyPingHandler(handler));
        }
        return original.call(bootstrap, handler);
    }

    @WrapOperation(
        method = "pingLegacyServer",
        at = @At(
            value = "INVOKE",
            target = "Lio/netty/bootstrap/Bootstrap;connect(Ljava/net/InetAddress;I)Lio/netty/channel/ChannelFuture;"
        ),
        require = 0
    )
    private ChannelFuture hookLegacyPingUnresolvedConnect(
        Bootstrap bootstrap,
        @Nullable InetAddress inetAddress,
        int port,
        Operation<ChannelFuture> original,
        @Local(argsOnly = true) InetSocketAddress address,
        @Local(argsOnly = true) ServerData data
    ) {
        if (address.isUnresolved()
            && !ProxyManager.isLoopbackSocketAddress(address)
            && ProxyManager.INSTANCE.shouldProxyServerListPing(data)) {
            bootstrap.resolver(NoopAddressResolverGroup.INSTANCE);
            return bootstrap.connect(address);
        }
        if (inetAddress == null || address.isUnresolved()) {
            var resolved = new InetSocketAddress(address.getHostString(), address.getPort());
            if (resolved.isUnresolved()) {
                return bootstrap.connect(resolved);
            }
            return original.call(bootstrap, resolved.getAddress(), resolved.getPort());
        }
        return original.call(bootstrap, inetAddress, port);
    }

}
