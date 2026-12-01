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

package net.ccbluex.liquidbounce.injection.mixins.meteor;

import meteordevelopment.meteorclient.mixininterface.IServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Bridge for Meteor's IServerboundMovePlayerPacket: a tag Meteor puts on packets it sends itself so
 * its own handlers skip them. NoFall and Criticals threw ClassCastException without it.
 */
@Mixin(ServerboundMovePlayerPacket.class)
public abstract class MixinServerboundMovePlayerPacketMeteor implements IServerboundMovePlayerPacket {

    @Unique
    private int meteor$tag;

    @Override
    public int meteor$getTag() {
        return meteor$tag;
    }

    @Override
    public void meteor$setTag(int tag) {
        this.meteor$tag = tag;
    }
}
