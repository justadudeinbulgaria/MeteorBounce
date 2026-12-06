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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis.modules

import com.mojang.blaze3d.platform.InputConstants
import com.mojang.blaze3d.vertex.PoseStack
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.AttackEntityEvent
import net.ccbluex.liquidbounce.event.events.GameTickEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.utils.client.mc
import net.ccbluex.liquidbounce.utils.item.isAxe
import net.ccbluex.liquidbounce.utils.item.isSpear
import net.ccbluex.liquidbounce.utils.item.isSword
import net.minecraft.util.Mth
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.HumanoidArm
import net.minecraft.world.item.Item
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import org.joml.Quaternionf
import org.lwjgl.glfw.GLFW
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.min

/**
 * Port of Anubis `WeaponInspectModule` — CS-style first-person weapon inspection and equip-deploy
 * animation applied directly to the held item's [PoseStack].
 */
object ModuleWeaponInspect : ClientModule(
    name = "WeaponInspect",
    category = ModuleCategories.RENDER,
), AnubisModule {

    enum class Style(override val tag: String) : Tagged {
        CLASSIC("Classic"),
        TWIRL("Twirl"),
    }

    enum class ItemsFilter(override val tag: String) : Tagged {
        SWORDS("Swords"),
        WEAPONS("Weapons"),
        ANY_ITEM("AnyItem"),
    }

    data class InspectPose(
        val translateX: Float = 0f,
        val translateY: Float = 0f,
        val translateZ: Float = 0f,
        val yawDeg: Float = 0f,
        val pitchDeg: Float = 0f,
        val rollDeg: Float = 0f,
        val flipDeg: Float = 0f,
        val spinDeg: Float = 0f,
    ) {
        val isIdentity: Boolean
            get() = translateX == 0f &&
                translateY == 0f &&
                translateZ == 0f &&
                yawDeg == 0f &&
                pitchDeg == 0f &&
                rollDeg == 0f &&
                flipDeg == 0f &&
                spinDeg == 0f

        companion object {
            val IDENTITY = InspectPose()
        }
    }

    private const val CH_X = 0
    private const val CH_Y = 1
    private const val CH_Z = 2
    private const val CH_YAW = 3
    private const val CH_PITCH = 4
    private const val CH_ROLL = 5
    private const val CH_FLIP = 6
    private const val CH_SPIN = 7
    private const val CHANNELS = 8

    private const val EASE_OUT_SECONDS = 0.15f
    private const val INSPECT_SECONDS = 3.2f
    private const val DEPLOY_SECONDS = 0.45f
    private const val DEG_TO_RAD = (PI / 180.0).toFloat()

    // Vanilla ItemInHandRenderer.applyItemArmTransform offset; conjugating around this anchor
    // ensures rotations pivot around the weapon grip/blade rather than the camera origin.
    private const val ARM_ANCHOR_X = 0.56f
    private const val ARM_ANCHOR_Y = -0.52f
    private const val ARM_ANCHOR_Z = -0.72f

    private const val GRIP_X = 0.07f
    private const val GRIP_Y = -0.05f
    private const val GRIP_Z = -0.02f
    private const val CENTER_X = 0.07f
    private const val CENTER_Y = 0.2f
    private const val CENTER_Z = 0.07f
    private const val BLADE_Y = 0.94f
    private const val BLADE_Z = 0.342f

    private const val MODE_IDLE = 0
    private const val MODE_INSPECT = 1
    private const val MODE_DEPLOY = 2

    private val CLASSIC_KEYS = arrayOf(
        floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f),
        floatArrayOf(0.14f, -0.24f, 0.17f, 0.1f, 60.0f, -10.0f, 50.0f, 0.0f, 0.0f),
        floatArrayOf(0.3f, -0.25f, 0.18f, 0.11f, 70.0f, -5.0f, 46.0f, 0.0f, 0.0f),
        floatArrayOf(0.4f, -0.24f, 0.21f, 0.11f, 66.0f, -6.0f, 48.0f, 180.0f, 0.0f),
        floatArrayOf(0.46f, -0.24f, 0.2f, 0.11f, 64.0f, -7.0f, 49.0f, 184.0f, 0.0f),
        floatArrayOf(0.56f, -0.25f, 0.19f, 0.11f, 70.0f, -5.0f, 46.0f, 360.0f, 0.0f),
        floatArrayOf(0.62f, -0.25f, 0.18f, 0.11f, 70.0f, -5.0f, 46.0f, 360.0f, 0.0f),
        floatArrayOf(0.8f, -0.23f, 0.19f, 0.1f, 56.0f, -10.0f, 52.0f, 366.0f, 0.0f),
        floatArrayOf(1.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 360.0f, 0.0f),
    )

    private val TWIRL_KEYS = arrayOf(
        floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f),
        floatArrayOf(0.12f, -0.2f, 0.15f, 0.08f, 75.0f, -6.0f, 20.0f, 0.0f, -20.0f),
        floatArrayOf(0.22f, -0.21f, 0.2f, 0.09f, 78.0f, -6.0f, 22.0f, 0.0f, 0.0f),
        floatArrayOf(0.34f, -0.22f, 0.3f, 0.1f, 80.0f, -4.0f, 24.0f, 0.0f, 180.0f),
        floatArrayOf(0.46f, -0.21f, 0.2f, 0.09f, 78.0f, -6.0f, 22.0f, 0.0f, 360.0f),
        floatArrayOf(0.7f, -0.24f, 0.17f, 0.1f, 68.0f, -8.0f, 42.0f, 0.0f, 360.0f),
        floatArrayOf(1.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 360.0f),
    )

    private val DEPLOY_KEYS = arrayOf(
        floatArrayOf(0.0f, 0.02f, -0.14f, 0.02f, 0.0f, -26.0f, -18.0f, 0.0f, -360.0f),
        floatArrayOf(0.45f, 0.0f, 0.01f, 0.0f, 0.0f, 4.0f, 5.0f, 0.0f, -28.0f),
        floatArrayOf(0.75f, 0.0f, 0.0f, 0.0f, 0.0f, -2.0f, -2.0f, 0.0f, 8.0f),
        floatArrayOf(1.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f),
    )

    private val CLASSIC_CLIP = Clip(CLASSIC_KEYS, INSPECT_SECONDS, loopEnter = 0.3f, loopExit = 0.62f)
    private val TWIRL_CLIP = Clip(TWIRL_KEYS, INSPECT_SECONDS, loopEnter = 0.22f, loopExit = 0.46f)
    private val DEPLOY_CLIP = Clip(DEPLOY_KEYS, DEPLOY_SECONDS)

    private val inspectKey by bind("InspectKey", GLFW.GLFW_KEY_F)
    private val style by enumChoice("Style", Style.CLASSIC)
    private val items by enumChoice("Items", ItemsFilter.SWORDS)
    private val speed by float("Speed", 1.0f, 0.5f..2.0f)
    private val deployAnimation by boolean("DeployAnimation", true)
    private val sneakSkipsInspect by boolean("SneakSkipsInspect", true)

    private val state = InspectStateMachine()

    override fun onEnabled() = state.reset()

    override fun onDisabled() = state.reset()

    @Suppress("unused")
    private val worldChangeHandler = handler<WorldChangeEvent> {
        state.reset()
    }

    @Suppress("unused")
    private val attackHandler = handler<AttackEntityEvent> { event ->
        if (!event.isCancelled && event.entity !== mc.player) {
            state.cancelImmediate()
        }
    }

    @Suppress("unused")
    private val tickHandler = handler<GameTickEvent> {
        val player = mc.player
        if (player == null) {
            state.reset()
            return@handler
        }

        val held = player.mainHandItem
        val selected = player.inventory.selectedSlot
        if (state.onHeldItemCheck(selected, held)) {
            if (deployAnimation && isItemEligible(held)) {
                state.startClip(MODE_DEPLOY, DEPLOY_CLIP, held)
            } else {
                state.easeOutIfActive(speed)
            }
            return@handler
        }

        state.tickActive(player, speed, isItemEligible(held), isKeyHeldDown())
    }

    /**
     * Pure input-consumption decision tested without a live Minecraft window.
     */
    @Suppress("LongParameterList")
    internal fun evaluateConsumeDecision(
        running: Boolean,
        action: Int,
        hasScreen: Boolean,
        matchesKey: Boolean,
        itemEligible: Boolean,
        isSneaking: Boolean,
        sneakSkipsInspect: Boolean,
        hasOverlay: Boolean = false,
        isDebugModifierDown: Boolean = false,
    ): Boolean {
        if (!running || action != GLFW.GLFW_PRESS || !matchesKey || !itemEligible) {
            return false
        }
        if (hasScreen || hasOverlay || isDebugModifierDown) {
            return false
        }
        return !(sneakSkipsInspect && isSneaking)
    }

    /**
     * Pure pose evaluator at normalized clip [progress] in `(0, 1)`.
     */
    fun computeInspectPose(progress: Float, style: Style, rightHand: Boolean): InspectPose {
        if (!progress.isFinite() || progress <= 0f || progress >= 1f) {
            return InspectPose.IDENTITY
        }
        val clip = if (style == Style.TWIRL) TWIRL_CLIP else CLASSIC_CLIP
        val buf = FloatArray(CHANNELS)
        clip.sample(progress, loop = false, out = buf)
        return InspectCurves.buildPose(buf, weight = 1f, rightHand = rightHand)
    }

    /**
     * Called by `MixinKeyboardHandler` and `MixinMouseHandler` on input events.
     * Consumes the configured `InspectKey` press when in-game with an eligible item and not sneaking.
     */
    @JvmStatic
    @JvmOverloads
    fun shouldConsumeInput(
        key: InputConstants.Key,
        action: Int,
        hasScreen: Boolean,
        isSneaking: Boolean,
        hasOverlay: Boolean = false,
        isDebugModifierDown: Boolean = false,
    ): Boolean {
        val boundKey = inspectKey.boundKey
        val matchesKey = boundKey != InputConstants.UNKNOWN && key == boundKey
        if (!running || action != GLFW.GLFW_PRESS || hasScreen || hasOverlay) {
            return false
        }
        if (isDebugModifierDown || !matchesKey) {
            return false
        }

        val player = mc.player ?: return false
        val held = player.mainHandItem
        val eligible = !player.isSpectator && isItemEligible(held)
        val shouldConsume = evaluateConsumeDecision(
            running = true,
            action = action,
            hasScreen = false,
            matchesKey = true,
            itemEligible = eligible,
            isSneaking = isSneaking,
            sneakSkipsInspect = sneakSkipsInspect,
            hasOverlay = false,
            isDebugModifierDown = false,
        )
        if (!shouldConsume) return false

        if (!player.isUsingItem) {
            val clip = if (style == Style.TWIRL) TWIRL_CLIP else CLASSIC_CLIP
            state.startClip(MODE_INSPECT, clip, held)
        }
        return true
    }

    /**
     * Called by `MixinItemInHandRenderer.hookRenderFirstPersonItem` right after `PoseStack.pushPose()`.
     */
    @JvmStatic
    @Suppress("UNUSED_PARAMETER")
    fun applyTransform(
        poseStack: PoseStack,
        hand: InteractionHand,
        arm: HumanoidArm,
        itemStack: ItemStack,
        partialTicks: Float,
    ) {
        if (!running || hand != InteractionHand.MAIN_HAND || itemStack.isEmpty) {
            return
        }
        val player = mc.player ?: return
        if (player.swinging) {
            state.cancelImmediate()
            return
        }
        if (player.isUsingItem) {
            state.easeOutIfActive(speed)
        }

        val weight = state.sampleCurrent(itemStack, System.nanoTime(), speed, isKeyHeldDown())
        if (weight <= 0f) return

        val pose = InspectCurves.buildPose(state.sampleBuffer, weight, rightHand = arm == HumanoidArm.RIGHT)
        if (pose.isIdentity) return

        val side = if (arm == HumanoidArm.RIGHT) 1f else -1f
        InspectCurves.applyPoseToStack(poseStack, pose, side)
    }

    private fun isItemEligible(stack: ItemStack): Boolean {
        if (stack.isEmpty) return false
        return when (items) {
            ItemsFilter.ANY_ITEM -> true
            ItemsFilter.SWORDS -> stack.isSword
            ItemsFilter.WEAPONS -> stack.isSword ||
                stack.isAxe ||
                stack.isSpear ||
                stack.`is`(Items.MACE) ||
                stack.`is`(Items.TRIDENT)
        }
    }

    private fun isKeyHeldDown(): Boolean {
        if (mc.gui.screen() != null) return false
        val key = inspectKey.boundKey
        if (key == InputConstants.UNKNOWN) return false
        return when (key.type) {
            InputConstants.Type.KEYSYM -> InputConstants.isKeyDown(mc.window, key.value)
            InputConstants.Type.MOUSE -> GLFW.glfwGetMouseButton(mc.window.handle(), key.value) == GLFW.GLFW_PRESS
            else -> false
        }
    }

    private class InspectStateMachine {
        private var mode: Int = MODE_IDLE
        private var activeClip: Clip = CLASSIC_CLIP
        private var startedAtNs: Long = 0L
        private var easingOut: Boolean = false
        private var easeStartedAtNs: Long = 0L
        private var easeFrom: Float = 0f
        private var activeItem: Item? = null
        private var heldSlot: Int = -1
        private var heldItem: Item? = null
        val sampleBuffer = FloatArray(CHANNELS)

        fun reset() {
            mode = MODE_IDLE
            easingOut = false
            activeItem = null
            heldSlot = -1
            heldItem = null
        }

        fun cancelImmediate() {
            mode = MODE_IDLE
            easingOut = false
        }

        fun onHeldItemCheck(selected: Int, held: ItemStack): Boolean {
            if (selected == heldSlot && held.item === heldItem) return false
            heldSlot = selected
            heldItem = if (held.isEmpty) null else held.item
            return true
        }

        fun tickActive(
            player: net.minecraft.client.player.LocalPlayer,
            speedValue: Float,
            eligible: Boolean,
            heldDown: Boolean,
        ) {
            if (mode == MODE_IDLE || easingOut) return
            when {
                player.swinging -> mode = MODE_IDLE
                player.isUsingItem || !eligible -> startEaseOut(speedValue)
                loopedProgress(System.nanoTime(), speedValue, heldDown) >= 1f -> mode = MODE_IDLE
            }
        }

        fun startClip(nextMode: Int, clip: Clip, held: ItemStack) {
            activeClip = clip
            mode = nextMode
            easingOut = false
            startedAtNs = System.nanoTime()
            activeItem = held.item
        }

        fun easeOutIfActive(speedValue: Float) {
            if (mode != MODE_IDLE && !easingOut) {
                startEaseOut(speedValue)
            }
        }

        private fun startEaseOut(speedValue: Float) {
            val now = System.nanoTime()
            easeFrom = min(rawProgress(now, speedValue), 1f)
            easeStartedAtNs = now
            easingOut = true
        }

        private fun rawProgress(nowNs: Long, speedValue: Float): Float =
            (nowNs - startedAtNs) / 1.0e9f / (activeClip.seconds / speedValue)

        private fun loopedProgress(nowNs: Long, speedValue: Float, heldDown: Boolean): Float {
            val progress = rawProgress(nowNs, speedValue)
            if (mode == MODE_INSPECT && activeClip.loops && progress >= activeClip.loopExit && heldDown) {
                val duration = activeClip.seconds / speedValue
                val cycleNs = ((activeClip.loopExit - activeClip.loopEnter) * duration * 1.0e9f).toLong()
                if (cycleNs <= 0L) return progress

                val overNs = ((progress - activeClip.loopExit) * duration * 1.0e9f).toLong()
                startedAtNs += (overNs / cycleNs + 1L) * cycleNs
                return rawProgress(nowNs, speedValue)
            }
            return progress
        }

        fun sampleCurrent(stack: ItemStack, nowNs: Long, speedValue: Float, heldDown: Boolean): Float {
            if (mode == MODE_IDLE || stack.item !== activeItem) {
                return 0f
            }

            val weight: Float
            if (easingOut) {
                val t = (nowNs - easeStartedAtNs) / 1.0e9f / EASE_OUT_SECONDS
                if (t >= 1f) {
                    cancelImmediate()
                    return 0f
                }
                weight = 1f - t * t * (3f - 2f * t)
                activeClip.sample(easeFrom, loop = false, out = sampleBuffer)
            } else {
                val progress = loopedProgress(nowNs, speedValue, heldDown)
                if (progress >= 1f) {
                    mode = MODE_IDLE
                    return 0f
                }
                weight = 1f
                activeClip.sample(progress, loop = mode == MODE_INSPECT && heldDown, out = sampleBuffer)
            }
            return weight
        }
    }

    private class Clip(
        private val keys: Array<FloatArray>,
        val seconds: Float,
        val loopEnter: Float = 0f,
        val loopExit: Float = 0f,
    ) {
        private val loopKeys: Array<FloatArray>? =
            if (loopExit > loopEnter) InspectCurves.cutLoop(keys, loopEnter, loopExit) else null

        val loops: Boolean
            get() = loopKeys != null

        fun sample(t: Float, loop: Boolean, out: FloatArray) {
            val activeLoop = loopKeys
            if (loop && activeLoop != null && t > loopEnter && t < loopExit) {
                InspectCurves.sampleLoop(activeLoop, (t - loopEnter) / (loopExit - loopEnter), out)
            } else {
                InspectCurves.sampleClip(keys, t, out)
            }
        }
    }

    private object InspectCurves {
        fun buildPose(at: FloatArray, weight: Float, rightHand: Boolean): InspectPose {
            val side = if (rightHand) 1f else -1f
            return InspectPose(
                translateX = at[CH_X] * weight * side,
                translateY = at[CH_Y] * weight,
                translateZ = at[CH_Z] * weight,
                yawDeg = Mth.wrapDegrees(at[CH_YAW]) * weight * side,
                pitchDeg = Mth.wrapDegrees(at[CH_PITCH]) * weight,
                rollDeg = Mth.wrapDegrees(at[CH_ROLL]) * weight * side,
                flipDeg = Mth.wrapDegrees(at[CH_FLIP]) * weight * side,
                spinDeg = Mth.wrapDegrees(at[CH_SPIN]) * weight,
            )
        }

        fun applyPoseToStack(poseStack: PoseStack, pose: InspectPose, side: Float) {
            poseStack.translate(side * ARM_ANCHOR_X, ARM_ANCHOR_Y, ARM_ANCHOR_Z)
            poseStack.translate(pose.translateX, pose.translateY, pose.translateZ)

            val gripX = GRIP_X * side
            poseStack.rotateAround(
                Quaternionf()
                    .rotateX(pose.pitchDeg * DEG_TO_RAD)
                    .rotateZ(pose.rollDeg * DEG_TO_RAD)
                    .rotateY(pose.yawDeg * DEG_TO_RAD),
                gripX,
                GRIP_Y,
                GRIP_Z,
            )
            poseStack.rotateAround(
                Quaternionf().rotateX(pose.spinDeg * DEG_TO_RAD),
                CENTER_X * side,
                CENTER_Y,
                CENTER_Z,
            )
            poseStack.rotateAround(
                Quaternionf().rotateAxis(pose.flipDeg * DEG_TO_RAD, 0f, BLADE_Y, BLADE_Z),
                gripX,
                GRIP_Y,
                GRIP_Z,
            )
            poseStack.translate(-side * ARM_ANCHOR_X, -ARM_ANCHOR_Y, -ARM_ANCHOR_Z)
        }

        fun sampleClip(keys: Array<FloatArray>, rawT: Float, out: FloatArray) {
            val t = rawT.coerceIn(0f, 1f)
            var i = 0
            while (i < keys.size - 2 && t > keys[i + 1][0]) {
                i++
            }
            val from = keys[i]
            val to = keys[i + 1]
            val span = to[0] - from[0]
            val u = if (span <= 0f) 1f else (t - from[0]) / span

            for (c in 0 until CHANNELS) {
                out[c] = hermite(
                    channelValue(from, c),
                    channelValue(to, c),
                    clipSlope(keys, i, c) * span,
                    clipSlope(keys, i + 1, c) * span,
                    u,
                )
            }
        }

        fun sampleLoop(keys: Array<FloatArray>, rawT: Float, out: FloatArray) {
            val t = rawT - floor(rawT)
            val n = keys.size
            var i = 0
            while (i < n - 2 && t > keys[i + 1][0]) {
                i++
            }
            val from = keys[i]
            val to = keys[i + 1]
            val span = to[0] - from[0]
            val u = if (span <= 0f) 1f else (t - from[0]) / span

            for (c in 0 until CHANNELS) {
                out[c] = hermite(
                    channelValue(from, c),
                    channelValue(to, c),
                    loopSlope(keys, i, c) * span,
                    loopSlope(keys, i + 1, c) * span,
                    u,
                )
            }
        }

        private fun channelValue(key: FloatArray, channel: Int): Float =
            if (channel + 1 < key.size) key[channel + 1] else 0f

        private fun clipSlope(keys: Array<FloatArray>, i: Int, c: Int): Float {
            if (i == 0 || i == keys.size - 1) return 0f
            val prev = keys[i - 1]
            val next = keys[i + 1]
            return (channelValue(next, c) - channelValue(prev, c)) / (next[0] - prev[0])
        }

        private fun loopSlope(keys: Array<FloatArray>, i: Int, c: Int): Float {
            val n = keys.size
            val drift = channelValue(keys[n - 1], c) - channelValue(keys[0], c)
            val prevT = if (i == 0) keys[n - 2][0] - 1f else keys[i - 1][0]
            val prevV = if (i == 0) channelValue(keys[n - 2], c) - drift else channelValue(keys[i - 1], c)
            val nextT = if (i == n - 1) keys[1][0] + 1f else keys[i + 1][0]
            val nextV = if (i == n - 1) channelValue(keys[1], c) + drift else channelValue(keys[i + 1], c)
            return (nextV - prevV) / (nextT - prevT)
        }

        private fun hermite(p0: Float, p1: Float, m0: Float, m1: Float, u: Float): Float {
            val u2 = u * u
            val u3 = u2 * u
            return (2f * u3 - 3f * u2 + 1f) * p0 +
                (u3 - 2f * u2 + u) * m0 +
                (-2f * u3 + 3f * u2) * p1 +
                (u3 - u2) * m1
        }

        fun cutLoop(keys: Array<FloatArray>, enter: Float, exit: Float): Array<FloatArray> {
            var from = -1
            var to = -1
            for (i in keys.indices) {
                if (abs(keys[i][0] - enter) < 1.0e-4f) from = i
                if (abs(keys[i][0] - exit) < 1.0e-4f) to = i
            }
            require(from >= 0 && to > from) { "Loop boundaries must match keyframe timestamps" }
            return Array(to - from + 1) { idx ->
                keys[from + idx].copyOf().also { copy ->
                    copy[0] = (copy[0] - enter) / (exit - enter)
                }
            }
        }
    }
}
