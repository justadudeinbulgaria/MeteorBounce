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

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.multiplayer.prediction.PredictiveAction;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.wurstclient.mixinterface.IMultiPlayerGameMode;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.At;
import net.ccbluex.liquidbounce.frankenstein.bridge.WurstMixinHooks;
import org.spongepowered.asm.mixin.Shadow;

/**
 * Bridge for Wurst Client's IMultiPlayerGameMode interface, required for the
 * headless Wurst sandbox. Implementations mirror upstream Wurst's
 * MultiPlayerGameModeMixin, minus the events (Wurst's own mixins stay inert;
 * event bridging happens through the WurstEventTransmuter instead).
 */
@Mixin(MultiPlayerGameMode.class)
public abstract class MixinMultiPlayerGameModeWurst implements IMultiPlayerGameMode {

    @Shadow
    @Final
    private Minecraft minecraft;

    @Shadow
    public abstract void handleContainerInput(int syncId, int slotId, int button,
                                              ContainerInput actionType, Player player);

    @Shadow
    public abstract InteractionResult useItem(Player player, InteractionHand hand);

    @Shadow
    public abstract InteractionResult useItemOn(LocalPlayer player, InteractionHand hand,
                                                BlockHitResult hitResult);

    @Shadow
    protected abstract void startPrediction(ClientLevel world, PredictiveAction packetCreator);

    @Override
    public void windowClick_PICKUP(int slot) {
        handleContainerInput(0, slot, 0, ContainerInput.PICKUP, minecraft.player);
    }

    @Override
    public void windowClick_QUICK_MOVE(int slot) {
        handleContainerInput(0, slot, 0, ContainerInput.QUICK_MOVE, minecraft.player);
    }

    @Override
    public void windowClick_THROW(int slot) {
        handleContainerInput(0, slot, 1, ContainerInput.THROW, minecraft.player);
    }

    @Override
    public void windowClick_SWAP(int from, int to) {
        handleContainerInput(0, from, to, ContainerInput.SWAP, minecraft.player);
    }

    @Override
    public void rightClickItem() {
        useItem(minecraft.player, InteractionHand.MAIN_HAND);
    }

    @Override
    public void rightClickBlock(BlockPos pos, Direction side, Vec3 hitVec) {
        BlockHitResult hitResult = new BlockHitResult(hitVec, side, pos, false);
        InteractionHand hand = InteractionHand.MAIN_HAND;
        useItemOn(minecraft.player, hand, hitResult);
        useItem(minecraft.player, hand);
    }

    @Override
    public void sendPlayerActionC2SPacket(ServerboundPlayerActionPacket.Action action,
                                          BlockPos blockPos, Direction direction) {
        startPrediction(minecraft.level,
            i -> new ServerboundPlayerActionPacket(action, blockPos, direction, i));
    }

    @Override
    public void sendPlayerInteractBlockPacket(InteractionHand hand, BlockHitResult blockHitResult) {
        startPrediction(minecraft.level,
            i -> new ServerboundUseItemOnPacket(hand, blockHitResult, i));
    }


    /**
     * Fires Wurst's StopUsingItemEvent, as upstream Wurst's MultiPlayerGameModeMixin does.
     */
    @Inject(method = "releaseUsingItem", at = @At("HEAD"))
    private void wurst$onReleaseUsingItem(Player player, CallbackInfo ci) {
        WurstMixinHooks.onStopUsingItem();
    }
}
