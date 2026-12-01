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

import net.ccbluex.liquidbounce.injection.mixins.minecraft.gui.MixinScreen;
import net.ccbluex.liquidbounce.integration.loading.LoadingScreenBridge;
import net.ccbluex.liquidbounce.integration.loading.LoadingScreenTracker;
import net.ccbluex.liquidbounce.integration.loading.LoadingSnapshot;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.NotNull;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ProgressScreen.class)
public abstract class MixinProgressScreen extends MixinScreen implements LoadingScreenBridge {

    @Shadow
    private @Nullable Component header;

    @Shadow
    private @Nullable Component stage;

    @Shadow
    private int progress;

    @Shadow
    private boolean stop;

    @Shadow
    @Final
    private boolean clearScreenAfterStop;

    @Inject(
        method = {"progressStartNoAbort", "progressStart", "progressStage"},
        at = @At("TAIL")
    )
    private void onProgressTextUpdated(Component component, CallbackInfo ci) {
        LoadingScreenTracker.notifyStatusChanged();
    }

    @Inject(method = "progressStagePercentage", at = @At("TAIL"))
    private void onProgressPercentUpdated(int progress, CallbackInfo ci) {
        LoadingScreenTracker.notifyStatusChanged();
    }

    @Inject(method = "stop", at = @At("TAIL"))
    private void onProgressStopped(CallbackInfo ci) {
        if (this.stop && this.clearScreenAfterStop && this.minecraft != null) {
            this.minecraft.execute(() -> {
                if (this.minecraft.gui.screen() == (Object) this) {
                    this.minecraft.gui.setScreen(null);
                }
            });
        }
    }

    @Unique
    @Override
    public @NotNull LoadingSnapshot liquidbounce$loadingSnapshot() {
        String title = this.header != null && !this.header.getString().isBlank()
            ? this.header.getString()
            : "Loading";
        String status = this.stage != null ? this.stage.getString() : "";
        Float progressValue = this.progress > 0
            ? Math.min(1.0f, this.progress / 100.0f)
            : null;

        return new LoadingSnapshot(
            true,
            "progress",
            title,
            status,
            null,
            progressValue,
            null,
            null
        );
    }

}
