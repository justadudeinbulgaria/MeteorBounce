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
package net.ccbluex.liquidbounce.injection.mixins.minecraft.network;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.netty.bootstrap.AbstractBootstrap;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;
import io.netty.resolver.NoopAddressResolverGroup;
import net.ccbluex.liquidbounce.event.EventManager;
import net.ccbluex.liquidbounce.event.events.PacketEvent;
import net.ccbluex.liquidbounce.event.events.PipelineEvent;
import net.ccbluex.liquidbounce.event.events.TransferOrigin;
import net.ccbluex.liquidbounce.features.misc.proxy.ProxyManager;
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecNetworkFilter;
import net.ccbluex.liquidbounce.utils.client.ServerObserver;
import net.minecraft.network.BandwidthDebugMonitor;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.server.RunningOnDifferentThreadException;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.net.InetAddress;
import java.net.InetSocketAddress;

@Mixin(Connection.class)
public abstract class MixinConnection {

    @Shadow
    private static <T extends PacketListener> void genericsFtw(Packet<T> packet, PacketListener listener) {
    }

    @Shadow
    public abstract boolean isMemoryConnection();

    @Shadow
    public abstract PacketFlow getSending();

    /**
     * Handle sending packets
     *
     * @param packet       packet to send
     * @param callbackInfo callback
     */
    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"), cancellable = true)
    private void hookSendingPacket(Packet<?> packet, final CallbackInfo callbackInfo) {
        final PacketEvent event = new PacketEvent(TransferOrigin.OUTGOING, packet, true);

        EventManager.INSTANCE.callEvent(event);

        if (event.isCancelled()) {
            callbackInfo.cancel();
        }
    }

    @WrapMethod(method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V")
    private void opsecFilterOutgoingPacket(
        Packet<?> packet,
        @Nullable ChannelFutureListener listener,
        boolean flush,
        Operation<Void> original
    ) {
        if (this.getSending() != PacketFlow.SERVERBOUND) {
            original.call(packet, listener, flush);
            return;
        }
        if (this.isMemoryConnection()) {
            ServerObserver.INSTANCE.markMemoryConnection();
            original.call(packet, listener, flush);
            return;
        }
        Packet<?> filtered = OpSecNetworkFilter.INSTANCE.filterOutgoingPacket(packet);
        if (filtered == null) {
            return;
        }
        original.call(filtered, listener, flush);
    }

    /**
     * Handle receiving packets
     */
    @Inject(method = "genericsFtw", at = @At("HEAD"), cancellable = true, require = 1)
    private static void hookReceivingPacket(Packet<?> packet, PacketListener listener, CallbackInfo ci) {
        if (packet instanceof ClientboundBundlePacket bundleS2CPacket) {
            // Cancel handling bundle packets since we take this in our own hands
            ci.cancel();

            // Handle each packet individually
            for (Packet<?> packetInBundle : bundleS2CPacket.subPackets()) {
                try {
                    // This will call this method again, but with a single packet instead of a bundle
                    genericsFtw(packetInBundle, listener);
                } catch (RunningOnDifferentThreadException ignored) {
                }
                // usually we also handle RejectedExecutionException and
                // ClassCastException, but both of them will disconnect the player
                // and therefore are handled by the upper layer
            }
            return;
        }

        final PacketEvent event = new PacketEvent(TransferOrigin.INCOMING, packet, true);
        EventManager.INSTANCE.callEvent(event);
        if (event.isCancelled()) {
            ci.cancel();
        }
    }

    /**
     * Hook proxy
     */
    @Inject(method = "configureSerialization", at = @At("HEAD"))
    private static void hookProxy(ChannelPipeline pipeline, PacketFlow side, boolean local, BandwidthDebugMonitor packetSizeLogger, CallbackInfo ci) {
        if (side == PacketFlow.CLIENTBOUND) {
            final PipelineEvent event = new PipelineEvent(pipeline, local);
            EventManager.INSTANCE.callEvent(event);
        }
    }

    /**
     * Propagate per-connect proxy bypass flag to the Netty channel before `initChannel` runs
     * on the Netty event-loop thread.
     */
    @WrapOperation(
        method = "connect",
        at = @At(
            value = "INVOKE",
            target = "Lio/netty/bootstrap/Bootstrap;handler(Lio/netty/channel/ChannelHandler;)Lio/netty/bootstrap/AbstractBootstrap;"
        )
    )
    private static AbstractBootstrap<Bootstrap, Channel> hookProxyBootstrapAttributes(
        Bootstrap bootstrap,
        ChannelHandler handler,
        Operation<AbstractBootstrap<Bootstrap, Channel>> original,
        @Local(argsOnly = true) InetSocketAddress remoteAddress
    ) {
        if (ProxyManager.INSTANCE.isCurrentConnectBypassed()
            || ProxyManager.isLoopbackSocketAddress(remoteAddress)) {
            bootstrap.attr(ProxyManager.SKIP_PROXY_ATTR, Boolean.TRUE);
        }
        return original.call(bootstrap, handler);
    }

    /**
     * Configures [NoopAddressResolverGroup] when connecting to an unresolved destination through
     * an active TCP proxy so hostnames are resolved remotely by the proxy (zero local DNS leak).
     */
    @WrapOperation(
        method = "connect",
        at = @At(
            value = "INVOKE",
            target = "Lio/netty/bootstrap/Bootstrap;connect(Ljava/net/InetAddress;I)Lio/netty/channel/ChannelFuture;"
        )
    )
    private static ChannelFuture hookUnresolvedProxyConnect(
        Bootstrap bootstrap,
        @Nullable InetAddress inetAddress,
        int port,
        Operation<ChannelFuture> original,
        @Local(argsOnly = true) InetSocketAddress remoteAddress
    ) {
        if (remoteAddress.isUnresolved() && ProxyManager.INSTANCE.shouldUseUnresolvedBootstrap(remoteAddress)) {
            bootstrap.resolver(NoopAddressResolverGroup.INSTANCE);
            return bootstrap.connect(remoteAddress);
        }
        if (inetAddress == null || remoteAddress.isUnresolved()) {
            var resolved = new InetSocketAddress(remoteAddress.getHostString(), remoteAddress.getPort());
            if (resolved.isUnresolved()) {
                return bootstrap.connect(resolved);
            }
            return original.call(bootstrap, resolved.getAddress(), resolved.getPort());
        }
        return original.call(bootstrap, inetAddress, port);
    }

}
