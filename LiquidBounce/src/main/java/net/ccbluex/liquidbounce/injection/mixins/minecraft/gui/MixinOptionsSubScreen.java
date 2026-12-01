/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.injection.mixins.minecraft.gui;

import net.ccbluex.liquidbounce.LiquidBounce;
import net.ccbluex.liquidbounce.frankenstein.CevFeatures;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.gui.screens.options.controls.KeyBindsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(OptionsSubScreen.class)
public abstract class MixinOptionsSubScreen extends Screen {

    protected MixinOptionsSubScreen(Component title) {
        super(title);
    }

    @Inject(method = "init", at = @At("TAIL"))
    private void injectCevAndVideoSettingsButtons(CallbackInfo ci) {
        if (!LiquidBounce.INSTANCE.isInitialized()) {
            return;
        }

        Screen current = (Screen) (Object) this;

        // In VideoSettingsScreen: provide XP Style toggle, Cev UI Elements, and Visual Keymap buttons
        if (current instanceof VideoSettingsScreen) {
            int topY = 6;
            int btnH = 20;

            // 1. XP Style Configuration Toggle
            this.addRenderableWidget(Button.builder(
                Component.literal("XP Style: " + CevFeatures.INSTANCE.getPreferredAltGui().name()),
                btn -> {
                    CevFeatures.AltGuiMode next = CevFeatures.INSTANCE.cycleAltGuiMode();
                    btn.setMessage(Component.literal("XP Style: " + next.name()));
                }
            ).bounds(8, topY, 118, btnH).build());

            // 2. Cev UI Elements & HUD Settings
            this.addRenderableWidget(Button.builder(
                Component.literal("Cev UI Elements..."),
                btn -> CevFeatures.openCevUiSettingsScreen(current)
            ).bounds(this.width - 128, topY, 120, btnH).build());

            // 3. Visual Keymap Assignment UI
            this.addRenderableWidget(Button.builder(
                Component.literal("Visual Keymap..."),
                btn -> CevFeatures.openKeyboardBindsScreen(current)
            ).bounds(this.width - 245, topY, 112, btnH).build());
        }

        // In KeyBindsScreen: provide direct button for Visual Keyboard Assignment UI
        if (current instanceof KeyBindsScreen) {
            int topY = 6;
            this.addRenderableWidget(Button.builder(
                Component.literal("Visual Keymap UI..."),
                btn -> CevFeatures.openKeyboardBindsScreen(current)
            ).bounds(this.width - 135, topY, 128, 20).build());
        }
    }
}
