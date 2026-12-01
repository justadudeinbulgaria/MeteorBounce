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

package net.ccbluex.liquidbounce.frankenstein.bridge

import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.client.multiplayer.chat.GuiMessage
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.Vec3
import net.wurstclient.events.AirStrafingSpeedListener
import net.wurstclient.events.CameraTransformViewBobbingListener
import net.wurstclient.events.ChatInputListener
import net.wurstclient.events.HandleBlockBreakingListener
import net.wurstclient.events.IsNormalCubeListener
import net.wurstclient.events.IsPlayerInLavaListener
import net.wurstclient.events.IsPlayerInWaterListener
import net.wurstclient.events.KnockbackListener
import net.wurstclient.events.StopUsingItemListener
import net.wurstclient.events.VelocityFromEntityCollisionListener
import net.wurstclient.events.VelocityFromFluidListener
import net.wurstclient.events.VisGraphListener

/**
 * Wurst events that have no LiquidBounce counterpart, fired from the wurst-bridge mixins at the same
 * points upstream Wurst's own mixins use. Every hook returns the vanilla result unchanged when no
 * Wurst hack listens, so the hot ones (fluid and flying speed checks) stay cheap.
 */
@Suppress("TooManyFunctions") // one hook per vanilla injection point
object WurstMixinHooks {

    /**
     * Set while Wurst's `isTouchingWaterBypass()` asks for the real water state, so the
     * IsPlayerInWater event (which hacks use to fake it) is skipped. Render/game thread only.
     */
    @JvmField
    var bypassWaterEvent = false

    /** GameRenderer.bobView. @return true to skip view bobbing (used by ESP/tracer hacks) */
    @JvmStatic
    fun cancelViewBobbing(): Boolean {
        if (!WurstEventTransmuter.hasListeners(CameraTransformViewBobbingListener::class.java)) return false
        val event = CameraTransformViewBobbingListener.CameraTransformViewBobbingEvent()
        WurstEventTransmuter.fire("CameraTransformViewBobbing", event)
        return event.isCancelled
    }

    /**
     * ChatComponent.addMessage.
     * @return null to drop the line, otherwise the (possibly rewritten) message
     */
    @JvmStatic
    fun onChatInput(message: Component, lines: List<GuiMessage.Line>): Component? {
        if (!WurstEventTransmuter.hasListeners(ChatInputListener::class.java)) return message
        val event = ChatInputListener.ChatInputEvent(message, lines)
        WurstEventTransmuter.fire("ChatInput", event)
        return if (event.isCancelled) null else event.component
    }

    /** Entity.lerpMotion for the local player: server-set velocity, i.e. knockback. */
    @JvmStatic
    fun onKnockback(motion: Vec3): Vec3 {
        if (!WurstEventTransmuter.hasListeners(KnockbackListener::class.java)) return motion
        val event = KnockbackListener.KnockbackEvent(motion.x, motion.y, motion.z)
        WurstEventTransmuter.fire("Knockback", event)
        return if (event.x == motion.x && event.y == motion.y && event.z == motion.z) {
            motion
        } else {
            Vec3(event.x, event.y, event.z)
        }
    }

    @JvmStatic
    fun isPlayerInWater(normally: Boolean): Boolean {
        if (bypassWaterEvent) return normally
        if (!WurstEventTransmuter.hasListeners(IsPlayerInWaterListener::class.java)) return normally
        val event = IsPlayerInWaterListener.IsPlayerInWaterEvent(normally)
        WurstEventTransmuter.fire("IsPlayerInWater", event)
        return event.isInWater
    }

    @JvmStatic
    fun isPlayerInLava(normally: Boolean): Boolean {
        if (!WurstEventTransmuter.hasListeners(IsPlayerInLavaListener::class.java)) return normally
        val event = IsPlayerInLavaListener.IsPlayerInLavaEvent(normally)
        WurstEventTransmuter.fire("IsPlayerInLava", event)
        return event.isInLava
    }

    @JvmStatic
    fun airStrafingSpeed(speed: Float): Float {
        if (!WurstEventTransmuter.hasListeners(AirStrafingSpeedListener::class.java)) return speed
        val event = AirStrafingSpeedListener.AirStrafingSpeedEvent(speed)
        WurstEventTransmuter.fire("AirStrafingSpeed", event)
        return event.speed
    }

    /** Player.isPushedByFluid. @return true to stop fluids pushing the player */
    @JvmStatic
    fun cancelFluidPush(): Boolean {
        if (!WurstEventTransmuter.hasListeners(VelocityFromFluidListener::class.java)) return false
        val event = VelocityFromFluidListener.VelocityFromFluidEvent(mc.player ?: return false)
        WurstEventTransmuter.fire("VelocityFromFluid", event)
        return event.isCancelled
    }

    /** LivingEntity.push(Entity) on the local player. @return true to stop the push */
    @JvmStatic
    fun cancelEntityPush(): Boolean {
        if (!WurstEventTransmuter.hasListeners(VelocityFromEntityCollisionListener::class.java)) return false
        val event = VelocityFromEntityCollisionListener.VelocityFromEntityCollisionEvent(mc.player ?: return false)
        WurstEventTransmuter.fire("VelocityFromEntityCollision", event)
        return event.isCancelled
    }

    /** MultiPlayerGameMode.releaseUsingItem */
    @JvmStatic
    fun onStopUsingItem() {
        if (!WurstEventTransmuter.hasListeners(StopUsingItemListener::class.java)) return
        WurstEventTransmuter.fire("StopUsingItem", StopUsingItemListener.StopUsingItemEvent.INSTANCE)
    }

    /** Minecraft.continueAttack. @return true to skip block breaking this tick */
    @JvmStatic
    fun cancelBlockBreaking(): Boolean {
        if (!WurstEventTransmuter.hasListeners(HandleBlockBreakingListener::class.java)) return false
        val event = HandleBlockBreakingListener.HandleBlockBreakingEvent()
        WurstEventTransmuter.fire("HandleBlockBreaking", event)
        return event.isCancelled
    }

    /** Camera.extractRenderState. @return true to turn off cave culling (X-Ray, Freecam) */
    @JvmStatic
    fun disableSmartCull(): Boolean {
        if (!WurstEventTransmuter.hasListeners(VisGraphListener::class.java)) return false
        val event = VisGraphListener.VisGraphEvent()
        WurstEventTransmuter.fire("VisGraph", event)
        return event.isCancelled
    }

    /**
     * BlockStateBase.isCollisionShapeFullBlock, called very often (also from chunk builder threads).
     * @return true to report the block as not a full cube (X-Ray)
     */
    @JvmStatic
    fun cancelNormalCube(): Boolean {
        if (!WurstEventTransmuter.hasListeners(IsNormalCubeListener::class.java)) return false
        val event = IsNormalCubeListener.IsNormalCubeEvent()
        WurstEventTransmuter.fire("IsNormalCube", event)
        return event.isCancelled
    }
}
