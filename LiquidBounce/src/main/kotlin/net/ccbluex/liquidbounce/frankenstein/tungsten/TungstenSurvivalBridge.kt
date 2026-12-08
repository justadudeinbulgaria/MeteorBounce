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
package net.ccbluex.liquidbounce.frankenstein.tungsten

/**
 * High-priority emergency survival movement directive emitted by `SurvivalSupervisor`
 * and consumed by [TungstenEngine] under [ActiveController.SURVIVAL_CONTROLLER].
 *
 * Lives in `frankenstein.tungsten` with zero dependency on `frankenstein.smart.survival`
 * to guarantee an acyclic module dependency graph.
 */
sealed interface SurvivalDirective {
    val issuedTick: Long

    data class EscapeLava(
        override val issuedTick: Long,
    ) : SurvivalDirective

    data class RetreatFrom(
        val threatX: Double,
        val threatY: Double,
        val threatZ: Double,
        val safeDist: Double = 8.5,
        override val issuedTick: Long,
    ) : SurvivalDirective

    data class SurfaceWater(
        override val issuedTick: Long,
    ) : SurvivalDirective
}

/**
 * Thread-safe coordination bridge between `SurvivalSupervisor` and [TungstenEngine].
 */
object TungstenSurvivalBridge {

    @Volatile
    var activeDirective: SurvivalDirective? = null

    @Volatile
    var isSurvivalSteeringActive: Boolean = false

    @Volatile
    var isSafeguardTripped: Boolean = false

    fun publishDirective(directive: SurvivalDirective) {
        activeDirective = directive
    }

    fun clearDirective() {
        activeDirective = null
        isSurvivalSteeringActive = false
    }

    internal fun reset() {
        activeDirective = null
        isSurvivalSteeringActive = false
        isSafeguardTripped = false
    }
}
