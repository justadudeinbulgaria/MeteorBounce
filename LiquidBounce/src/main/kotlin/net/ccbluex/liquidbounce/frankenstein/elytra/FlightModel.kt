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
package net.ccbluex.liquidbounce.frankenstein.elytra

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Vanilla elytra flight, one tick at a time. [step] is ported from Baritone's
 * `ElytraBehavior.step` (LGPL-3.0); both match a glide recorded in game to 1e-4.
 */
object FlightModel {

    private const val DEG = Math.PI / 180

    /** The look vector for a rotation (yaw and pitch in degrees, as the game uses them) */
    fun look(yaw: Float, pitch: Float): V3 {
        val y = yaw * DEG
        val p = pitch * DEG
        return V3(-sin(y) * cos(p), -sin(p), cos(y) * cos(p))
    }

    /** The motion after one tick of fall flying from [motion] while looking at (yaw, pitch) */
    fun step(motion: V3, yaw: Float, pitch: Float): V3 {
        val look = look(yaw, pitch)
        var mx = motion.x
        var my = motion.y
        var mz = motion.z
        val pitchRad = pitch * DEG
        val horizontalLook = sqrt(look.x * look.x + look.z * look.z)
        val flat = sqrt(mx * mx + mz * mz)
        var lift = cos(pitchRad)
        lift = lift * lift * minOf(1.0, look.length() / 0.4)
        my += -0.08 + lift * 0.06
        if (my < 0 && horizontalLook > 0) {
            val speedUp = my * -0.1 * lift
            my += speedUp
            mx += look.x * speedUp / horizontalLook
            mz += look.z * speedUp / horizontalLook
        }
        if (pitchRad < 0 && horizontalLook > 0) {
            val climb = flat * -sin(pitchRad) * 0.04
            my += climb * 3.2
            mx -= look.x * climb / horizontalLook
            mz -= look.z * climb / horizontalLook
        }
        if (horizontalLook > 0) {
            mx += (look.x / horizontalLook * flat - mx) * 0.1
            mz += (look.z / horizontalLook * flat - mz) * 0.1
        }
        return V3(mx * 0.99, my * 0.98, mz * 0.99)
    }

    /** A firework rocket's push for one tick (FireworkRocketEntity), toward [look] */
    fun boost(motion: V3, look: V3): V3 = V3(
        motion.x + look.x * 0.1 + (look.x * 1.5 - motion.x) * 0.5,
        motion.y + look.y * 0.1 + (look.y * 1.5 - motion.y) * 0.5,
        motion.z + look.z * 0.1 + (look.z * 1.5 - motion.z) * 0.5,
    )

    /**
     * A boosted tick: the rocket ticks after the player, so it pushes along the previous tick's look
     * ([boostLook]) before the player's next fall-flying step (fitted to the recorded glide).
     */
    fun boostedStep(motion: V3, boostLook: V3, yaw: Float, pitch: Float): V3 = step(boost(motion, boostLook), yaw, pitch)

    /**
     * Exact look yaw that cancels horizontal velocity slip perpendicular to [targetYaw] over
     * [horizonTicks] under vanilla's horizontal turn recurrence `v_{t+1} = 0.891 * v_t + 0.099 * flat * u_look`.
     */
    fun compensateSlipYaw(
        motion: V3,
        targetYaw: Float,
        horizonTicks: Int = 10,
        maxLeadDeg: Float = 32f
    ): Float {
        val flat = motion.horizontalLength()
        if (flat < 0.05) return targetYaw
        val rad = targetYaw * DEG
        val uX = -sin(rad)
        val uZ = cos(rad)
        val vLat = motion.x * uZ - motion.z * uX
        if (kotlin.math.abs(vLat) < 1e-4) return targetYaw
        val r = 0.891
        val rH = r.pow(horizonTicks.coerceAtLeast(1))
        val deltaV = 0.099 * flat * (1.0 - rH) / (1.0 - r)
        val maxSin = sin(maxLeadDeg.coerceIn(1f, 75f) * DEG)
        val sinTheta = ((vLat * rH) / deltaV.coerceAtLeast(1e-4)).coerceIn(-maxSin, maxSin)
        val thetaDeg = (asin(sinTheta) / DEG).toFloat()
        return wrapDegrees(targetYaw + thetaDeg)
    }

    fun wrapDegrees(angle: Float): Float {
        var d = angle % 360.0f
        if (d >= 180.0f) d -= 360.0f
        if (d < -180.0f) d += 360.0f
        return d
    }
}
