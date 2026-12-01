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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import net.ccbluex.liquidbounce.frankenstein.tungsten.SimOverridesAbi
import net.minecraft.world.phys.Vec3

/** Physics overrides for one rollout: jump impulse, step height, and the tick-0 velocity. */
internal data class SimOverrides(
    val jumpImpulse: Float? = null,
    val stepHeight: Float? = null,
    val velocity: Vec3? = null,
) {
    val ovHash: Long = run {
        var h = ControlPlan.mix(OV_TAG, (jumpImpulse?.toRawBits()?.toLong() ?: ABSENT))
        h = ControlPlan.mix(h, stepHeight?.toRawBits()?.toLong() ?: ABSENT)
        h = ControlPlan.mix(h, velocity?.x?.toRawBits() ?: ABSENT)
        h = ControlPlan.mix(h, velocity?.y?.toRawBits() ?: ABSENT)
        ControlPlan.mix(h, velocity?.z?.toRawBits() ?: ABSENT)
    }

    val isNone: Boolean get() = jumpImpulse == null && stepHeight == null && velocity == null

    fun toAbi(): SimOverridesAbi = SimOverridesAbi(
        jumpImpulse = jumpImpulse,
        stepHeight = stepHeight,
        velX = velocity?.x?.toFloat(),
        velY = velocity?.y?.toFloat(),
        velZ = velocity?.z?.toFloat(),
    )

    companion object {
        private const val OV_TAG = 0x0005_1A0EL
        private const val ABSENT = 0x7FF8_DEAD_BEEFL
        val NONE = SimOverrides()
    }
}
