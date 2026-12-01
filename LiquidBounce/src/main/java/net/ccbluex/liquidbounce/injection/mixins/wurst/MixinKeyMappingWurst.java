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

package net.ccbluex.liquidbounce.injection.mixins.wurst;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonInfo;
import net.wurstclient.mixinterface.IKeyMapping;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Bridge for Wurst Client's IKeyMapping interface, required for the headless
 * Wurst sandbox (keybind processing and input-faking hacks). Implementations
 * mirror upstream Wurst's KeyMappingMixin.
 */
@Mixin(KeyMapping.class)
public abstract class MixinKeyMappingWurst implements IKeyMapping {

    @Shadow
    private InputConstants.Key key;

    @Shadow
    public abstract void setDown(boolean pressed);

    @Override
    public boolean wurst_isActuallyDown() {
        Window window = Minecraft.getInstance().getWindow();
        int code = key.getValue();

        if (key.getType() == InputConstants.Type.MOUSE) {
            return GLFW.glfwGetMouseButton(window.handle(), code) == 1;
        }

        return InputConstants.isKeyDown(window, code);
    }

    @Override
    public void wurst_resetPressedState() {
        setDown(wurst_isActuallyDown());
    }

    @Override
    public void wurst_simulatePress(boolean pressed) {
        Minecraft mc = Minecraft.getInstance();
        Window window = mc.getWindow();
        int action = pressed ? 1 : 0;

        switch (key.getType()) {
            case KEYSYM:
                ((MixinKeyboardHandlerWurst) mc.keyboardHandler).wurst$keyPress(window.handle(), action,
                    new KeyEvent(key.getValue(), 0, 0));
                break;

            case SCANCODE:
                ((MixinKeyboardHandlerWurst) mc.keyboardHandler).wurst$keyPress(window.handle(), action,
                    new KeyEvent(GLFW.GLFW_KEY_UNKNOWN, key.getValue(), 0));
                break;

            case MOUSE:
                ((MixinMouseHandlerWurst) mc.mouseHandler).wurst$onButton(window.handle(),
                    new MouseButtonInfo(key.getValue(), 0), action);
                break;

            default:
                break;
        }
    }

    @Override
    public InputConstants.Key wurst_getBoundKey() {
        return key;
    }
}
