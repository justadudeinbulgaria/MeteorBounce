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
package net.ccbluex.liquidbounce.injection.mixins.minecraft.gui;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.ccbluex.liquidbounce.frankenstein.enchant.EnchantScreenOverlay;
import net.ccbluex.liquidbounce.frankenstein.enchant.PanelRect;
import net.ccbluex.liquidbounce.frankenstein.modules.ModuleEnchantPredictor;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.client.gui.screens.inventory.tooltip.DefaultTooltipPositioner;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.EnchantmentMenu;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

@Mixin(EnchantmentScreen.class)
public abstract class MixinEnchantmentScreen extends AbstractContainerScreen<EnchantmentMenu> {

    protected MixinEnchantmentScreen(EnchantmentMenu menu, Inventory inventory, Component title) {
        super(menu, inventory, title);
    }

    @WrapOperation(
        method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;setComponentTooltipForNextFrame(Lnet/minecraft/client/gui/Font;Ljava/util/List;II)V"
        )
    )
    private void enhanceEnchantSlotTooltip(
        GuiGraphicsExtractor graphics,
        Font font,
        List<Component> texts,
        int mouseX,
        int mouseY,
        Operation<Void> original,
        @Local(name = "i") int slotIndex
    ) {
        List<Component> enhanced = EnchantScreenOverlay.enhanceSlotTooltip(texts, slotIndex);
        original.call(graphics, font, enhanced, mouseX, mouseY);
    }

    @Inject(
        method = "extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IIF)V",
        at = @At("TAIL")
    )
    private void renderEnchantPredictorOverlay(
        GuiGraphicsExtractor graphics,
        int mouseX,
        int mouseY,
        float ignored,
        CallbackInfo ci
    ) {
        if (!ModuleEnchantPredictor.INSTANCE.getRunning()) {
            return;
        }

        if (ModuleEnchantPredictor.INSTANCE.getShowSidePanel()) {
            EnchantScreenOverlay.renderSidePanel(
                graphics,
                this.font,
                this.width,
                this.height,
                new PanelRect(this.leftPos, this.topPos, this.imageWidth, this.imageHeight)
            );
        }

        if (!ModuleEnchantPredictor.INSTANCE.getInTableInventoryHover()
            || this.hoveredSlot == null
            || !(this.hoveredSlot.container instanceof Inventory)
            || !this.hoveredSlot.hasItem()
            || !this.menu.getCarried().isEmpty()
            || this.minecraft == null
            || this.minecraft.level == null
        ) {
            return;
        }

        ItemStack stack = this.hoveredSlot.getItem();
        List<Component> additions = EnchantScreenOverlay.buildInventoryHoverPreview(this.minecraft.level, stack);
        if (additions.isEmpty()) {
            return;
        }

        List<Component> baseLines = this.getTooltipFromContainerItem(stack);
        List<FormattedCharSequence> visualLines = new ArrayList<>(baseLines.size() + additions.size());
        for (Component line : baseLines) {
            visualLines.add(line.getVisualOrderText());
        }
        for (Component line : additions) {
            visualLines.add(line.getVisualOrderText());
        }

        graphics.setTooltipForNextFrame(
            this.font,
            visualLines,
            stack.getTooltipImage(),
            DefaultTooltipPositioner.INSTANCE,
            mouseX,
            mouseY,
            true,
            stack.get(DataComponents.TOOLTIP_STYLE)
        );
    }
}
