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
package net.ccbluex.liquidbounce.injection.mixins.minecraft.client.network;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.ccbluex.liquidbounce.features.module.modules.player.ModuleAntiExploit;
import net.ccbluex.liquidbounce.features.spoofer.SpooferResourcePack;
import net.ccbluex.liquidbounce.frankenstein.opsec.context.PassiveFingerprintAnalyzer;
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCookieDialogGuard;
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCounterKind;
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCounters;
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.VanillaTranslationSandbox;
import net.ccbluex.liquidbounce.utils.client.ServerObserver;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.dialog.DialogConnectionAccess;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.client.multiplayer.CommonListenerCookie;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.Holder;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.common.ClientboundShowDialogPacket;
import net.minecraft.network.protocol.common.ClientboundStoreCookiePacket;
import net.minecraft.network.protocol.common.ClientboundTransferPacket;
import net.minecraft.network.protocol.cookie.ClientboundCookieRequestPacket;
import net.minecraft.network.protocol.cookie.ServerboundCookieResponsePacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.dialog.Dialog;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

@Mixin(ClientCommonPacketListenerImpl.class)
public abstract class MixinCommonNetworkHandler {

    @Shadow
    @Final
    protected Connection connection;

    @Shadow
    @Final
    protected @Nullable ServerData serverData;

    @Shadow
    @Final
    protected Map<Identifier, byte[]> serverCookies;

    @Unique
    private String opsec$originEndpoint = "";

    @Inject(method = "<init>", at = @At("RETURN"))
    private void opsecCaptureOriginEndpoint(
        Minecraft minecraft,
        Connection connection,
        CommonListenerCookie cookie,
        CallbackInfo ci
    ) {
        if (connection.isMemoryConnection()) {
            ServerObserver.INSTANCE.markMemoryConnection();
            this.opsec$originEndpoint = "singleplayer";
            return;
        }
        String active = ServerObserver.INSTANCE.getActiveEndpointKey();
        if (active != null && !active.isBlank()) {
            this.opsec$originEndpoint = active;
        } else if (this.serverData != null) {
            this.opsec$originEndpoint = PassiveFingerprintAnalyzer.INSTANCE.normalizeEndpointKey(this.serverData.ip);
        } else {
            this.opsec$originEndpoint = "";
        }
    }

    @Inject(method = "onPacketError", at = @At(value = "HEAD"), cancellable = true)
    private void packetExceptionCancel(Packet<?> packet, Exception cause, CallbackInfo ci) {
        var antiExploit = ModuleAntiExploit.INSTANCE;
        if (antiExploit.getRunning() && antiExploit.getIgnoreProtocol()) {
            ci.cancel();
        }
    }

    @Inject(
        method = "handleResourcePackPush",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
            shift = At.Shift.AFTER
        ),
        cancellable = true
    )
    private void opsecSpoofResourcePackPush(ClientboundResourcePackPushPacket packet, CallbackInfo ci) {
        if (SpooferResourcePack.INSTANCE.getRunning() && SpooferResourcePack.INSTANCE.spoof(this.connection, packet)) {
            ci.cancel();
        }
    }

    @Inject(
        method = "handleStoreCookie",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
            shift = At.Shift.AFTER
        ),
        cancellable = true
    )
    private void opsecGuardStoreCookie(ClientboundStoreCookiePacket packet, CallbackInfo ci) {
        if (OpSecCookieDialogGuard.INSTANCE.shouldDropStoreCookie()) {
            OpSecCounters.INSTANCE.increment(OpSecCounterKind.BLOCKED_COOKIES);
            ci.cancel();
        }
    }

    @Inject(
        method = "handleRequestCookie",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
            shift = At.Shift.AFTER
        ),
        cancellable = true
    )
    private void opsecGuardRequestCookie(ClientboundCookieRequestPacket packet, CallbackInfo ci) {
        if (OpSecCookieDialogGuard.INSTANCE.shouldReturnNullCookie()) {
            OpSecCounters.INSTANCE.increment(OpSecCounterKind.BLOCKED_COOKIES);
            this.connection.send(new ServerboundCookieResponsePacket(packet.key(), null));
            ci.cancel();
        }
    }

    @Inject(
        method = "handleTransfer",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
            shift = At.Shift.AFTER
        )
    )
    private void opsecIsolateCookiesOnTransfer(ClientboundTransferPacket packet, CallbackInfo ci) {
        String origin = (this.opsec$originEndpoint != null && !this.opsec$originEndpoint.isBlank())
            ? this.opsec$originEndpoint
            : ServerObserver.INSTANCE.getActiveEndpointKey();
        boolean clearCookies = OpSecCookieDialogGuard.INSTANCE.shouldClearCookiesOnTransfer(
            origin,
            packet.host(),
            packet.port()
        );
        boolean hadCookies = !this.serverCookies.isEmpty();
        if (clearCookies) {
            this.serverCookies.clear();
        }
        ServerObserver.INSTANCE.recordTransferReset(packet.host(), packet.port());
        if (clearCookies && hadCookies) {
            OpSecCounters.INSTANCE.increment(OpSecCounterKind.ISOLATED_COOKIES);
        }
    }

    @Inject(
        method = "handleShowDialog",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V",
            shift = At.Shift.AFTER
        ),
        cancellable = true
    )
    private void opsecGuardShowDialog(ClientboundShowDialogPacket packet, CallbackInfo ci) {
        if (!OpSecCookieDialogGuard.INSTANCE.allowShowDialog()) {
            ci.cancel();
        }
    }

    @WrapMethod(method = "showDialog(Lnet/minecraft/core/Holder;Lnet/minecraft/client/gui/screens/dialog/DialogConnectionAccess;Lnet/minecraft/client/gui/screens/Screen;)V")
    private void opsecSandboxShowDialog(
        Holder<Dialog> dialog,
        DialogConnectionAccess connectionAccess,
        Screen previousScreen,
        Operation<Void> original
    ) {
        VanillaTranslationSandbox.INSTANCE.enterSandbox();
        try {
            original.call(dialog, connectionAccess, previousScreen);
        } finally {
            VanillaTranslationSandbox.INSTANCE.exitSandbox();
        }
    }

}
