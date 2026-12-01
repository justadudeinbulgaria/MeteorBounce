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


package net.ccbluex.liquidbounce.frankenstein.smart.automation

import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Activity
import net.ccbluex.liquidbounce.frankenstein.smart.SmartContext.Danger

/** Everything the gate needs to know for one decision; plain values, so it is tested without a game. */
internal data class GateInput(
    val master: Boolean,
    val switchOn: Boolean,
    val allowUnsafe: Boolean,
    val paused: Boolean,
    val activity: Activity,
    val danger: Danger,
    val pathing: Boolean = false,
)

/**
 * Decides whether a smart feature may act. It only answers "may it"; it changes nothing about how a
 * feature acts.
 */
internal object SmartGate {

    /** A missing AllowUnsafe is reported before a pause, so the tab names the setting to change. */
    fun decide(feature: SmartFeature, input: GateInput): FeatureState = when {
        !input.master || !input.switchOn -> FeatureState.OFF
        feature.risk.unsafe && !input.allowUnsafe -> FeatureState.BLOCKED_UNSAFE
        input.paused && feature.kind == Kind.ACTION -> FeatureState.PAUSED
        !feature.situation.matches(input.activity, input.danger, input.pathing) -> FeatureState.WAITING
        else -> FeatureState.ACTIVE
    }
}
