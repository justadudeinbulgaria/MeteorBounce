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

import baritone.api.utils.BetterBlockPos;
import baritone.pathing.calc.AStarPathFinder;
import baritone.pathing.calc.PathNode;
import baritone.pathing.calc.openset.BinaryHeapOpenSet;
import baritone.utils.pathing.Favoring;
import net.ccbluex.liquidbounce.frankenstein.baritone.rules.DangerFields;
import net.ccbluex.liquidbounce.frankenstein.boat.BoatBaritoneBridge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Feeds MeteorBounce's danger field and boat surface cost model into Baritone's A*: every step's
 * cost is multiplied by the danger factor and boat cost factor for the step. Baritone's position
 * hash cannot be reversed, so the coordinates are taken from the hash call made just before each
 * favoring lookup (one search runs on one thread per path finder).
 */
@Mixin(value = AStarPathFinder.class, remap = false)
public abstract class MixinAStarPathFinder {

    @Unique
    private int liquidbounce$x;
    @Unique
    private int liquidbounce$y;
    @Unique
    private int liquidbounce$z;
    @Unique
    private PathNode liquidbounce$currentNode;

    @Redirect(method = "calculate0", at = @At(value = "INVOKE",
            target = "Lbaritone/pathing/calc/openset/BinaryHeapOpenSet;removeLowest()Lbaritone/pathing/calc/PathNode;"), require = 0)
    private PathNode liquidbounce$captureCurrentNode(BinaryHeapOpenSet openSet) {
        PathNode node = openSet.removeLowest();
        liquidbounce$currentNode = node;
        return node;
    }

    @Redirect(method = "calculate0", at = @At(value = "INVOKE",
            target = "Lbaritone/api/utils/BetterBlockPos;longHash(III)J"), require = 0)
    private long liquidbounce$captureDestination(int x, int y, int z) {
        liquidbounce$x = x;
        liquidbounce$y = y;
        liquidbounce$z = z;
        return BetterBlockPos.longHash(x, y, z);
    }

    @Redirect(method = "calculate0", at = @At(value = "INVOKE",
            target = "Lbaritone/utils/pathing/Favoring;calculate(J)D"), require = 0)
    private double liquidbounce$applyDanger(Favoring favoring, long hash) {
        double factor = favoring.calculate(hash)
                * DangerFields.INSTANCE.getCurrent().costFactor(liquidbounce$x, liquidbounce$y, liquidbounce$z);
        PathNode src = liquidbounce$currentNode;
        if (src != null) {
            PathNode prev = src.previous;
            factor = BoatBaritoneBridge.adjustStepCost(
                    prev != null ? prev.x : 0,
                    prev != null ? prev.z : 0,
                    prev != null,
                    src.x,
                    src.y,
                    src.z,
                    liquidbounce$x,
                    liquidbounce$y,
                    liquidbounce$z,
                    factor
            );
        }
        return factor;
    }

    /** Baritone skips favoring when it has none of its own; a non-neutral danger field or boat cost still counts */
    @Redirect(method = "calculate0", at = @At(value = "INVOKE",
            target = "Lbaritone/utils/pathing/Favoring;isEmpty()Z"), require = 0)
    private boolean liquidbounce$favoringEmpty(Favoring favoring) {
        DangerFields.INSTANCE.countSearch();
        return favoring.isEmpty()
                && DangerFields.INSTANCE.getCurrent().isNeutral()
                && !BoatBaritoneBridge.isCostActive();
    }
}
