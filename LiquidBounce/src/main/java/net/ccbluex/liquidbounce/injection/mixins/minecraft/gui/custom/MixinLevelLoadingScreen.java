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

import net.ccbluex.liquidbounce.features.misc.SelfDestruct;
import net.ccbluex.liquidbounce.injection.mixins.minecraft.gui.MixinScreen;
import net.ccbluex.liquidbounce.integration.loading.LoadingScreenBridge;
import net.ccbluex.liquidbounce.integration.loading.LoadingSnapshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelLoadingScreen.class)
public abstract class MixinLevelLoadingScreen extends MixinScreen implements LoadingScreenBridge {

    @Shadow
    private LevelLoadTracker loadTracker;

    @Shadow
    private float smoothedProgress;

    @Shadow
    private LevelLoadingScreen.Reason reason;

    @Override
    protected void init(CallbackInfo ci) {
        super.init(ci);

        if (SelfDestruct.INSTANCE.isDestructed()) {
            return;
        }

        Button quitButton = Button.builder(CommonComponents.GUI_PROCEED, _ -> this.minecraft.gui.setScreen(null))
            .pos(this.width / 2 - 100, this.height / 2 + 50)
            .size(200, 20)
            .build();

        addRenderableWidget(quitButton);
    }

    @Unique
    @Override
    public @NotNull LoadingSnapshot liquidbounce$loadingSnapshot() {
        String title = switch (this.reason) {
            case NETHER_PORTAL -> {
                boolean inNether = this.minecraft != null
                    && this.minecraft.level != null
                    && this.minecraft.level.dimension().equals(Level.NETHER);
                yield inNether ? "Leaving The Nether" : "Entering The Nether";
            }
            case END_PORTAL -> "Entering The End";
            case null, default -> "Loading World";
        };

        Float progress = null;
        String status = "Downloading terrain...";
        if (this.loadTracker != null) {
            if (this.loadTracker.isLevelReady()) {
                progress = 1.0f;
                status = "Ready to play";
            } else if (this.loadTracker.hasProgress()) {
                float raw = Math.max(this.smoothedProgress, this.loadTracker.serverProgress());
                float clamped = Math.max(0.0f, Math.min(1.0f, raw));
                progress = clamped;
                status = "Preparing chunks (" + Math.round(clamped * 100.0f) + "%)";
            }
        }

        return new LoadingSnapshot(
            true,
            "level",
            title,
            status,
            null,
            progress,
            "proceed",
            CommonComponents.GUI_PROCEED.getString()
        );
    }

    @Unique
    @Override
    public boolean liquidbounce$performLoadingAction(@NotNull String action) {
        if ("proceed".equals(action) && this.minecraft != null) {
            this.minecraft.gui.setScreen(null);
            return true;
        }
        return false;
    }

}
