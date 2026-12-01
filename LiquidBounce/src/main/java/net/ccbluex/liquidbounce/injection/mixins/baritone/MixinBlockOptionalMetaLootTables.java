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

import net.minecraft.core.RegistryAccess;
import net.minecraft.server.ReloadableServerRegistries;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.CompletableFuture;

/**
 * Fixes Baritone's block drop lookup (used by {@code mine <block> <count>} to count mined items).
 * <p>
 * Baritone builds the loot-table holder from the client level's registries whenever a world is
 * open, but on 26.x loot tables only exist in the server's reloadable registries, so every block
 * "dropped nothing", the count never rose and counted mining never stopped. The registries Baritone
 * loads from the vanilla data pack (its own fallback) do contain the loot tables; use those.
 */
@Mixin(targets = "baritone.api.utils.BlockOptionalMeta$ServerLevelStub", remap = false)
public abstract class MixinBlockOptionalMetaLootTables {

    @Shadow
    private static CompletableFuture<RegistryAccess> registryAccess;

    @Inject(method = "holder", at = @At("HEAD"), cancellable = true, require = 0)
    private void baritone$useVanillaLootTables(CallbackInfoReturnable<ReloadableServerRegistries.Holder> cir) {
        cir.setReturnValue(new ReloadableServerRegistries.Holder(registryAccess.join().freeze()));
    }
}
