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

import net.minecraft.world.level.block.entity.trialspawner.TrialSpawnerStateData;
import net.wurstclient.mixin.TrialSpawnerDataAccessor;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import java.util.Set;
import java.util.UUID;

/**
 * Bridge for Wurst's TrialSpawnerDataAccessor (used by TrialSpawnerESP). Wurst's own accessor
 * mixins are not applied in the headless sandbox, so without this the hack throws a
 * ClassCastException every tick.
 */
@Mixin(TrialSpawnerStateData.class)
public abstract class MixinTrialSpawnerStateDataWurst implements TrialSpawnerDataAccessor {

    @Shadow
    long cooldownEndsAt;

    @Shadow
    long nextMobSpawnsAt;

    @Shadow
    int totalMobsSpawned;

    @Shadow
    @Final
    Set<UUID> currentMobs;

    @Override
    public long getCooldownEnd() {
        return cooldownEndsAt;
    }

    @Override
    public long getNextMobSpawnsAt() {
        return nextMobSpawnsAt;
    }

    @Override
    public int getTotalSpawnedMobs() {
        return totalMobsSpawned;
    }

    @Override
    public Set<UUID> getSpawnedMobsAlive() {
        return currentMobs;
    }
}
