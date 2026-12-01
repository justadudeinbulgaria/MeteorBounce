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
package net.ccbluex.liquidbounce.features.module.modules.misc

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import net.ccbluex.liquidbounce.config.types.group.ToggleableValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.NotificationEvent
import net.ccbluex.liquidbounce.event.events.PacketEvent
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.ModuleManager
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.utils.client.MessageMetadata
import net.ccbluex.liquidbounce.utils.client.chat
import net.ccbluex.liquidbounce.utils.client.notification
import net.ccbluex.liquidbounce.utils.client.regular
import net.ccbluex.liquidbounce.utils.math.Easing
import net.ccbluex.liquidbounce.utils.render.WireframePlayer
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.phys.Vec3
import org.apache.commons.lang3.StringUtils
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.seconds

/**
 * Lowercase name fragments of the modules the setback watchdog turns off, matched by `contains`.
 * File-level so that the Smart Automation flaggable set can read it without the module object.
 */
internal val WATCHDOG_DISRUPTIVE_NAMES: Set<String> = setOf(
    "flight", "fly", "speed", "longjump", "step", "fastclimb",
    "strafe", "jesus", "parkour", "noslow", "blink", "freeze"
)

/**
 * Smart Anti-Flag & Rubberband Watchdog Module.
 *
 * Alerts you about setbacks, tracks flag rates, and automatically throttles
 * or disables aggressive movement modules upon detection.
 */
object ModuleFlagCheck : ClientModule(
    "FlagCheck",
    ModuleCategories.MISC,
    aliases = listOf("FlagDetect", "RubberbandWatchdog")
) {

    private var chatMessage by boolean("ChatMessage", true)
    private var notification by boolean("Notification", true)
    private var invalidAttributes by boolean("InvalidAttributes", false)
    val autoDisableMovement by boolean("AutoDisableMovement", true)
    val autoResetVelocity by boolean("AutoResetVelocity", true)
    val flagThreshold by int("FlagThreshold", 3, 1..10, "flags")
    val timeWindowMs by int("TimeWindow", 4000, 1000..15000, "ms")

    val currentPreset by enumChoice("AntiCheatPreset", AntiCheatPreset.GRIM_AC).also(::tagBy)

    enum class AntiCheatPreset(override val tag: String) : Tagged {
        GRIM_AC("GrimAC"),
        VULCAN("Vulcan"),
        POLAR("Polar"),
        HYPIXEL("Hypixel"),
        CUSTOM("Custom")
    }

    private object ResetFlags : ToggleableValueGroup(this, "ResetFlags", true) {

        private val afterSeconds by int("After", 30, 1..300, "s")

        @Suppress("unused")
        private val repeatable = tickHandler(Dispatchers.Default) {
            flagCount.getAndSet(0)
            delay(afterSeconds.seconds)
        }

    }

    private object Render : ToggleableValueGroup(this, "Render", true) {

        private val notInFirstPerson by boolean("NotInFirstPerson", true)
        private val renderTime by int("Alive", 1000, 0..3000, "ms")
        private val fadeOut by easing("FadeOut", Easing.QUAD_OUT)
        private val outTime by int("OutTime", 500, 0..2000, "ms")
        private var color by color("Color", Color4b.RED.with(a = 100).darker())
        private var outlineColor by color("OutlineColor", Color4b.RED.darker())

        val wireframePlayer = WireframePlayer()
        var creationTime = 0L
        var finished = true

        override fun onEnabled() {
            finished = true
        }

        @Suppress("unused")
        val renderHandler = handler<WorldRenderEvent> {
            if (finished || notInFirstPerson && mc.options.cameraType.isFirstPerson) {
                return@handler
            }

            val time = System.currentTimeMillis()
            val withinRenderDuration = time - creationTime < renderTime

            if (withinRenderDuration) {
                wireframePlayer.render(it, color, outlineColor)
            } else {
                val factor = 1f - fadeOut.getFactor(creationTime + renderTime, time, outTime.toFloat())
                if (factor == 0f) {
                    finished = true
                    return@handler
                }

                wireframePlayer.render(it, color.fade(factor), outlineColor.fade(factor))
            }
        }

        fun reset() {
            creationTime = System.currentTimeMillis()
            finished = false
        }

    }

    init {
        tree(ResetFlags)
        tree(Render)
    }

    private val flagCount = atomic(0)
    private var lastYaw = 0F
    private var lastPitch = 0F

    private val recentFlagTimestamps = ArrayDeque<Long>()

    @Volatile
    var lastSetbackDelta: Vec3 = Vec3.ZERO
        private set

    @Volatile
    var lastSetbackTime: Long = 0L
        private set

    val totalFlags: Int
        get() = flagCount.value

    val flagRatePerMinute: Float
        get() {
            val now = System.currentTimeMillis()
            cleanOldTimestamps(now)
            return (recentFlagTimestamps.size * (60000.0f / timeWindowMs.coerceAtLeast(1000)))
        }

    private fun cleanOldTimestamps(now: Long) {
        val window = timeWindowMs.toLong()
        while (recentFlagTimestamps.isNotEmpty() && now - recentFlagTimestamps.first > window) {
            recentFlagTimestamps.removeFirst()
        }
    }

    @Suppress("unused")
    private val packetHandler = handler<PacketEvent> { event ->
        if (player.tickCount <= 25) {
            return@handler
        }

        when (val packet = event.packet) {
            is ClientboundPlayerPositionPacket -> {
                val change = packet.change
                val deltaYaw = calculateAngleDelta(change.yRot, lastYaw)
                val deltaPitch = calculateAngleDelta(change.xRot, lastPitch)
                val now = System.currentTimeMillis()

                flagCount.incrementAndGet()
                recentFlagTimestamps.addLast(now)
                cleanOldTimestamps(now)

                val playerPos = player.position()
                val targetPos = change.position
                lastSetbackDelta = Vec3(
                    targetPos.x - playerPos.x,
                    targetPos.y - playerPos.y,
                    targetPos.z - playerPos.z
                )
                lastSetbackTime = now

                if (deltaYaw >= 90 || deltaPitch >= 90) {
                    alert(AlertReason.FORCEROTATE, "(${deltaYaw.roundToLong()}° | ${deltaPitch.roundToLong()}°)")
                } else {
                    alert(AlertReason.LAGBACK)
                }

                // Auto-recovery: reset velocity to prevent continuous rubberbanding
                if (autoResetVelocity) {
                    player.deltaMovement = Vec3.ZERO
                }

                // Auto-disable movement modules if threshold reached in time window
                if (autoDisableMovement && recentFlagTimestamps.size >= flagThreshold) {
                    triggerWatchdogDisables()
                }

                Render.reset()
                val position = change.position
                Render.wireframePlayer.setPosRot(position.x, position.y, position.z, change.yRot, change.xRot)

                lastYaw = player.yHeadRot
                lastPitch = player.xRot
            }

            is ClientboundDisconnectPacket -> {
                flagCount.getAndSet(0)
                recentFlagTimestamps.clear()
            }
        }
    }

    private fun triggerWatchdogDisables() {
        val disabledModules = mutableListOf<String>()

        for (module in ModuleManager) {
            if (module.enabled && (module.category == ModuleCategories.MOVEMENT ||
                    WATCHDOG_DISRUPTIVE_NAMES.any { module.name.lowercase().contains(it) })) {
                module.enabled = false
                disabledModules.add(module.name)
            }
        }

        if (disabledModules.isNotEmpty()) {
            val listStr = disabledModules.joinToString(", ")
            chat(regular("§c[Watchdog] §eMultiple setbacks detected! Auto-disabled: §f$listStr"))
            notification("Watchdog Triggered", "Disabled: $listStr", NotificationEvent.Severity.ERROR)
            recentFlagTimestamps.clear()
        }
    }

    @Suppress("unused")
    private val repeatable = tickHandler {
        if (!invalidAttributes) {
            return@tickHandler
        }

        val invalidHeath = player.health <= 0f && player.isAlive
        val invalidHunger = player.foodData.foodLevel <= 0

        if (!invalidHeath && !invalidHunger) {
            return@tickHandler
        }

        val invalidReasons = mutableListOf<String>()

        if (invalidHeath) {
            invalidReasons.add("Health")
        }

        if (invalidHunger) {
            invalidReasons.add("Hunger")
        }

        if (invalidReasons.isNotEmpty()) {
            flagCount.incrementAndGet()

            val reasonString = invalidReasons.joinToString()
            alert(AlertReason.INVALID, reasonString)
        }
    }

    private fun alert(reason: AlertReason, extra: String? = null) {
        val message = if (StringUtils.isEmpty(extra)) {
            message("alert", message(reason.key), flagCount)
        } else {
            message("alertWithExtra", message(reason.key), extra!!, flagCount)
        }

        if (notification) {
            notification(name, message, NotificationEvent.Severity.INFO)
        }

        if (chatMessage) {
            chat(message, metadata = MessageMetadata(id = "$name#${reason.key}"))
        }
    }

    private fun calculateAngleDelta(newAngle: Float, oldAngle: Float): Float {
        var delta = newAngle - oldAngle
        if (delta > 180) delta -= 360
        if (delta < -180) delta += 360
        return abs(delta)
    }

    @Suppress("SpellCheckingInspection")
    private enum class AlertReason(val key: String) {
        INVALID("invalid"),
        FORCEROTATE("forceRotate"),
        LAGBACK("lagback")
    }

}
