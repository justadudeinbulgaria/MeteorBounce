/*
 * This file is part of MeteorBounce / Frankenstein.
 */
package net.ccbluex.liquidbounce.injection.mixins.minecraft.world;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import it.unimi.dsi.fastutil.longs.LongAVLTreeSet;
import it.unimi.dsi.fastutil.longs.LongSortedSet;
import net.minecraft.world.level.entity.EntitySectionStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(EntitySectionStorage.class)
public abstract class MixinEntitySectionStorage {

    @WrapOperation(
        method = "forEachAccessibleNonEmptySection",
        at = @At(value = "INVOKE", target = "Lit/unimi/dsi/fastutil/longs/LongSortedSet;subSet(JJ)Lit/unimi/dsi/fastutil/longs/LongSortedSet;")
    )
    private LongSortedSet hookSubSet(LongSortedSet instance, long from, long to, Operation<LongSortedSet> original) {
        if (from > to) {
            long temp = from;
            from = to;
            to = temp;
        }
        return original.call(instance, from, to);
    }
}
