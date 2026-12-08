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

package net.ccbluex.liquidbounce.injection.mixins.minecraft.client;

import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCookieDialogGuard;
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCounterKind;
import net.ccbluex.liquidbounce.frankenstein.opsec.defense.OpSecCounters;
import net.minecraft.client.telemetry.ClientTelemetryManager;
import net.minecraft.client.telemetry.TelemetryEventSender;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ClientTelemetryManager.class)
public abstract class MixinClientTelemetryManager {

    @Inject(method = "createEventSender", at = @At("HEAD"), cancellable = true)
    private void opsecDisableTelemetry(CallbackInfoReturnable<TelemetryEventSender> cir) {
        if (OpSecCookieDialogGuard.INSTANCE.shouldBlockMojangTelemetry()) {
            OpSecCounters.INSTANCE.increment(OpSecCounterKind.BLOCKED_TELEMETRY_EVENTS);
            cir.setReturnValue(TelemetryEventSender.DISABLED);
        }
    }

}
