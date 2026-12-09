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
package net.ccbluex.liquidbounce.injection.mixins.authlib;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.authlib.minecraft.client.MinecraftClient;
import net.ccbluex.liquidbounce.features.misc.proxy.ProxiedHttpBridge;
import net.ccbluex.liquidbounce.features.misc.proxy.ProxyManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;

import java.io.IOException;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;

/**
 * Routes Yggdrasil server-join authentication (`/session/minecraft/join` during [ConnectScreen])
 * through the active proxy ONLY when `forwardAuthentication` is explicitly enabled.
 *
 * Uses [ProxiedHttpBridge] so HTTP proxy `Proxy-Authorization` credentials are sent ONLY on
 * proxy `CONNECT`/407 hops and never forwarded to origin servers or redirects, without mutating
 * global [java.net.Authenticator]. Microsoft JCEF OAuth logins are intentionally unaffected.
 */
@Mixin(value = MinecraftClient.class, remap = false)
public abstract class MixinMinecraftClient {

    @WrapOperation(
        method = "createUrlConnection",
        at = @At(
            value = "INVOKE",
            target = "Ljava/net/URL;openConnection(Ljava/net/Proxy;)Ljava/net/URLConnection;",
            remap = false
        )
    )
    private URLConnection hookServerJoinAuthProxy(
        URL url,
        Proxy originalProxy,
        Operation<URLConnection> original
    ) throws IOException {
        if (!liquidbounce$isServerJoinAuthRequest(url)) {
            return original.call(url, originalProxy);
        }

        if (ProxyManager.INSTANCE.isSessionBypassed()) {
            return original.call(url, originalProxy);
        }

        var activeProxy = ProxyManager.INSTANCE.getCurrentProxy();
        if (activeProxy == null || !activeProxy.getForwardAuthentication()) {
            return original.call(url, originalProxy);
        }

        if (activeProxy.toJavaProxyForHttp() == null) {
            ProxyManager.INSTANCE.warnUnsupportedHttpProxy("server-join auth", activeProxy);
            return original.call(url, originalProxy);
        }

        return ProxiedHttpBridge.openProxiedUrlConnection(url, activeProxy);
    }

    @Unique
    private static boolean liquidbounce$isServerJoinAuthRequest(URL url) {
        if (url == null) {
            return false;
        }
        var path = url.getPath();
        if (path == null || !path.endsWith("/session/minecraft/join")) {
            return false;
        }
        var mc = Minecraft.getInstance();
        return mc != null && mc.gui != null && mc.gui.screen() instanceof ConnectScreen;
    }

}
