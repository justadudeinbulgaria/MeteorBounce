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
package net.ccbluex.liquidbounce.frankenstein.cruise

import net.ccbluex.liquidbounce.event.events.MouseRotationEvent
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * The view angles of a cruise: where the passenger looks while an automation steers the body.
 * The mouse turns these, and the camera is drawn from them. One thing besides the mouse turns the yaw:
 * the chase camera, which keeps the view behind the player ([follow]) while the mouse is left alone.
 */
internal class CruiseAngles {

    var yaw: Float = 0f
        private set

    var pitch: Float = 0f
        private set

    /** The mouse has moved since the view was taken: the view follows only after it was left alone a while. */
    var touched: Boolean = false
        private set

    /** Game ticks since the mouse last moved the view (or since the view was taken). */
    private var idleTicks = 0

    /** What the chase camera turned the yaw by on the last tick, so a turn starts and ends gently. */
    private var step = 0f

    /** The yaw one tick ago, for drawing a followed turn smoothly; the same as [yaw] when nothing follows. */
    private var yawBefore = 0f

    /** Starts from the view the user has now, so nothing jumps when the cruise takes the view. */
    fun seed(yaw: Float, pitch: Float) {
        this.yaw = yaw
        this.pitch = pitch.coerceIn(-MAX_PITCH, MAX_PITCH)
        yawBefore = yaw
        touched = false
        idleTicks = 0
        step = 0f
    }

    /**
     * Turns the view by a cursor delta, scaled and clamped as vanilla `Entity.turn` does. Only a delta
     * above [MIN_MOUSE_DELTA] counts as a mouse movement: the vanilla cinematic camera keeps sending a
     * vanishing rest of the last movement on every frame.
     */
    fun turn(cursorDeltaX: Double, cursorDeltaY: Double) {
        if (abs(cursorDeltaX) > MIN_MOUSE_DELTA || abs(cursorDeltaY) > MIN_MOUSE_DELTA) {
            touched = true
            idleTicks = 0
            step = 0f
        }
        yaw += cursorDeltaX.toFloat() * TURN_SCALE
        yawBefore += cursorDeltaX.toFloat() * TURN_SCALE
        pitch = (pitch + cursorDeltaY.toFloat() * TURN_SCALE).coerceIn(-MAX_PITCH, MAX_PITCH)
    }

    /**
     * One game tick of the chase camera: eases the yaw towards the travel [heading], so the view stays
     * behind the player along the route. It does nothing without a heading (standing, or nothing to
     * follow). A mouse movement stops it at once, and it starts again only when the mouse has been left
     * alone for [delayTicks]; with a delay of 0 it never does, until the view is taken anew. Within
     * [FOLLOW_SLACK] of the heading the view rests, and the turn speeds up by at most [FOLLOW_RAMP] a
     * tick. The pitch is never touched.
     */
    fun follow(heading: Float?, delayTicks: Int) {
        yawBefore = yaw
        idleTicks = min(idleTicks + 1, MAX_IDLE_TICKS)
        val free = touched && (delayTicks <= 0 || idleTicks < delayTicks)
        if (heading == null || free) {
            step = 0f
            return
        }
        val off = ((heading - yaw) % 360f + 540f) % 360f - 180f
        val wanted = sign(off) * min(FOLLOW_MAX_STEP, FOLLOW_SHARE * max(0f, abs(off) - FOLLOW_SLACK))
        val had = if (wanted * step > 0f) abs(step) else 0f
        step = sign(wanted) * min(abs(wanted), had + FOLLOW_RAMP)
        yaw += step
    }

    /** The yaw to draw at [partialTick] of the current tick. */
    fun yawAt(partialTick: Float): Float = yawBefore + (yaw - yawBefore) * partialTick

    /** Takes the whole mouse movement for the view, leaving nothing for the body or the steering. */
    fun consume(event: MouseRotationEvent) {
        turn(event.cursorDeltaX, event.cursorDeltaY)
        event.cursorDeltaX = 0.0
        event.cursorDeltaY = 0.0
        event.cancelEvent()
    }

    companion object {
        /** Degrees per cursor unit, as in vanilla `Entity.turn`. */
        const val TURN_SCALE = 0.15f

        /** The longest the hand-back waits for the automation to let go of the body. */
        const val HAND_BACK_MAX_TICKS = 5

        private const val MAX_PITCH = 90f

        /** Cursor units (0.00015 degrees) below which a delta is no mouse movement. */
        private const val MIN_MOUSE_DELTA = 1e-3

        /**
         * A followed view rests within [FOLLOW_SLACK] degrees of the heading. Beyond that it makes
         * [FOLLOW_SHARE] of the remaining turn per tick, at most [FOLLOW_MAX_STEP] degrees, and a turn
         * gains at most [FOLLOW_RAMP] degrees per tick on the tick before.
         */
        private const val FOLLOW_SHARE = 0.2f
        private const val FOLLOW_SLACK = 12f
        private const val FOLLOW_MAX_STEP = 6f
        private const val FOLLOW_RAMP = 1f

        /** Where the idle count stops: far beyond the longest delay. */
        private const val MAX_IDLE_TICKS = 1_000_000

        /** Slower than this (blocks per tick) there is no travel heading: mining, placing, waiting. */
        private const val MIN_TRAVEL_SPEED = 0.05

        /** The yaw of a movement of ([dx], [dz]) blocks in one tick, or null when that is no travel. */
        fun travelYaw(dx: Double, dz: Double): Float? {
            if (dx * dx + dz * dz < MIN_TRAVEL_SPEED * MIN_TRAVEL_SPEED) return null
            return Math.toDegrees(atan2(-dx, dz)).toFloat()
        }

        /**
         * Whether the view can be handed back now. A steering rotation that is still alive would snap the
         * body when it expires, and an automation that still feeds the movement input ([inputsOverridden],
         * a last tick after a stop) would move the body along the camera yaw instead of its path. The
         * hand-back waits for both, but never longer than [HAND_BACK_MAX_TICKS].
         */
        fun handBackDue(rotationActive: Boolean, inputsOverridden: Boolean, ticksWaited: Int): Boolean =
            !(rotationActive || inputsOverridden) || ticksWaited >= HAND_BACK_MAX_TICKS
    }
}
