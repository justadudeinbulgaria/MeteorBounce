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

package net.ccbluex.liquidbounce.injection.mixins.baritone;

import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Applies MeteorBounce's Baritone mixins only to the bundled Baritone: not when Baritone is missing
 * (the client still starts), and not when the user installed standalone Baritone, whose release
 * builds are obfuscated so the hooks' targets would not exist. The presence check reads the class
 * file as a resource and never loads Baritone classes.
 */
public class BaritoneBridgeMixinPlugin implements IMixinConfigPlugin {

    private static final boolean APPLY = shouldApply(
            BaritoneBridgeMixinPlugin.class.getClassLoader().getResource("baritone/api/BaritoneAPI.class") != null,
            FabricLoader.getInstance().isModLoaded("baritone")
    );

    /** Hooks apply to the bundled Baritone only. */
    public static boolean shouldApply(boolean baritonePresent, boolean standaloneInstalled) {
        return baritonePresent && !standaloneInstalled;
    }

    @Override
    public void onLoad(String mixinPackage) {
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return APPLY;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }
}
