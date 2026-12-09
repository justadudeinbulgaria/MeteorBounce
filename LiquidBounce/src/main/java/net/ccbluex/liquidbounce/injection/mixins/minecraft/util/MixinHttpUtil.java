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

package net.ccbluex.liquidbounce.injection.mixins.minecraft.util;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.ccbluex.liquidbounce.features.misc.proxy.ProxiedHttpBridge;
import net.ccbluex.liquidbounce.features.misc.proxy.ProxyManager;
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecResourcePackGuard;
import net.minecraft.util.HttpUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.util.Map;

@Mixin(HttpUtil.class)
public abstract class MixinHttpUtil {

    @ModifyVariable(method = "downloadFile", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private static Map<String, String> opsecSanitizeDownloadHeaders(Map<String, String> headers) {
        if (headers == null) {
            return null;
        }
        return OpSecResourcePackGuard.INSTANCE.sanitizeHeaders(headers);
    }

    @WrapOperation(
        method = "downloadFile",
        at = @At(value = "INVOKE", target = "Ljava/net/URL;openConnection(Ljava/net/Proxy;)Ljava/net/URLConnection;")
    )
    private static URLConnection opsecOpenSafeConnection(
        URL url,
        Proxy proxy,
        Operation<URLConnection> original,
        @Local(argsOnly = true) Map<String, String> headers
    ) throws IOException {
        Proxy effectiveProxy = proxy;
        net.ccbluex.liquidbounce.features.misc.proxy.Proxy bridgedProxy = null;

        if (effectiveProxy == null || effectiveProxy == Proxy.NO_PROXY) {
            if (!ProxyManager.INSTANCE.isSessionBypassed()) {
                var activeProxy = ProxyManager.INSTANCE.getCurrentProxy();
                if (activeProxy != null) {
                    var httpJavaProxy = activeProxy.toJavaProxyForHttp();
                    if (httpJavaProxy != null) {
                        effectiveProxy = httpJavaProxy;
                        bridgedProxy = activeProxy;
                    } else {
                        ProxyManager.INSTANCE.warnUnsupportedHttpProxy("HTTP download", activeProxy);
                    }
                }
            }
        }

        if (!OpSecResourcePackGuard.INSTANCE.shouldGuardDownloads()) {
            if (bridgedProxy != null) {
                return ProxiedHttpBridge.openProxiedUrlConnection(url, bridgedProxy);
            }
            return original.call(url, effectiveProxy);
        }

        final var activeBridgedProxy = bridgedProxy;
        return OpSecResourcePackGuard.INSTANCE.openSafeConnection(
            url,
            effectiveProxy != null ? effectiveProxy : Proxy.NO_PROXY,
            headers,
            (target, activeProxyArg) -> activeBridgedProxy != null
                ? ProxiedHttpBridge.openProxiedUrlConnection(target, activeBridgedProxy)
                : (HttpURLConnection) original.call(target, activeProxyArg)
        );
    }

}
