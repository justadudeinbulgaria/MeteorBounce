/*
 * This file is part of MeteorBounce / Frankenstein.
 *
 * Adds the Frankenstein Client Guide & Help button to the main title screen.
 */
package net.ccbluex.liquidbounce.injection.mixins.minecraft.gui.custom;

import net.ccbluex.liquidbounce.LiquidBounce;
import net.ccbluex.liquidbounce.features.misc.SelfDestruct;
import net.ccbluex.liquidbounce.frankenstein.auth.AuthVaultScreen;
import net.ccbluex.liquidbounce.frankenstein.screens.FrankensteinGuideScreen;
import net.ccbluex.liquidbounce.injection.mixins.minecraft.gui.MixinScreen;
import net.ccbluex.liquidbounce.integration.interop.mcp.McpNativeIndicator;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.events.GuiEventListener;
import org.spongepowered.asm.mixin.Shadow;

import java.util.List;

@Mixin(TitleScreen.class)
public abstract class MixinTitleScreen extends MixinScreen {

    @Unique
    private Button frankensteinGuideButton;

    @Unique
    private Button authVaultButton;

    @Inject(method = "init()V", at = @At("TAIL"))
    private void injectFrankensteinGuideButton(CallbackInfo ci) {
        if (SelfDestruct.INSTANCE.isDestructed()) {
            return;
        }

        // Prevent overlap with Minecraft logo on high GUI scale factors or narrow screen widths
        int logoLeft = (this.width - 256) / 2;
        int maxSafeWidth = logoLeft > 30 ? (logoLeft - 16) : Math.max(68, this.width / 4);
        int btnWidth = Math.min(150, Math.max(76, maxSafeWidth));
        int btnHeight = 20;
        int x = 8;
        int y = 8;

        // Dynamic collision avoidance: Push y down if another mod (e.g. ModMenu icon) occupies top-left
        for (GuiEventListener child : ((Screen) (Object) this).children()) {
            if (child instanceof AbstractWidget widget && widget != frankensteinGuideButton) {
                if (widget.getX() < x + btnWidth && widget.getX() + widget.getWidth() > x
                    && widget.getY() < y + btnHeight && widget.getY() + widget.getHeight() > y) {
                    y = Math.max(y, widget.getY() + widget.getHeight() + 4);
                }
            }
        }

        Component label = btnWidth < 115
            ? Component.literal("§d✦ §fGuide")
            : Component.literal("§d✦ §fMeteorBounce Guide");

        frankensteinGuideButton = Button.builder(
            label,
            button -> {
                if (this.minecraft != null) {
                    this.minecraft.gui.setScreen(new FrankensteinGuideScreen((Screen) (Object) this));
                }
            }
        )
        .bounds(x, y, btnWidth, btnHeight)
        .tooltip(Tooltip.create(Component.literal("MeteorBounce Guide:\nKeybinds, Module Encyclopedia, Multi-Deploy & Presets\n(Navigate with 1-5 keys or arrows)")))
        .build();

        addRenderableWidget(frankensteinGuideButton);

        Component vaultLabel = btnWidth < 115
            ? Component.literal("§d✦ §fVault")
            : Component.literal("§d✦ §fAuth Vault");

        authVaultButton = Button.builder(
            vaultLabel,
            button -> {
                if (this.minecraft != null) {
                    this.minecraft.gui.setScreen(new AuthVaultScreen((Screen) (Object) this));
                }
            }
        )
        .bounds(x, y + btnHeight + 4, btnWidth, btnHeight)
        .tooltip(Tooltip.create(Component.literal("Encrypted Server Auth Vault (Pre-Join Unlock / Lock)")))
        .build();

        addRenderableWidget(authVaultButton);
    }

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void renderMcpTitleFallback(
        GuiGraphicsExtractor context,
        int mouseX,
        int mouseY,
        float delta,
        CallbackInfo ci
    ) {
        if (SelfDestruct.INSTANCE.isDestructed() || !LiquidBounce.INSTANCE.isInitialized()) {
            return;
        }
        McpNativeIndicator.renderTitleFallback(context);
    }
}
