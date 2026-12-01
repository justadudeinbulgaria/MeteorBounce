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

import net.ccbluex.liquidbounce.config.types.group.ValueGroup
import net.ccbluex.liquidbounce.config.types.list.Tagged

/** Which simulator answers prediction queries; Compare answers from native and samples the JVM side. */
internal enum class PredictionBackend(override val tag: String) : Tagged {
    NATIVE("Native"),
    JVM("JVM"),
    COMPARE("Compare"),
}

internal object TungstenPredictionSettings : ValueGroup("Prediction") {
    val backend by enumChoice("Backend", PredictionBackend.NATIVE)
    val compareSampleEvery by int("CompareSampleEvery", 20, 1..200, "ticks")
    val tickBudgetMicros by int("TickBudgetMicros", 1500, 100..20000, "us")
}
