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

import net.ccbluex.liquidbounce.frankenstein.tungsten.PlayerPhysicsSnapshot

/** When in the client tick a local prediction starts (spec §5.1). */
internal enum class PredictionPhase { PRE_TICK, IN_INPUT, FINAL_INPUT, POST_MOVE }

/** What is being predicted. */
internal sealed interface Subject {
    data object Local : Subject

    @JvmInline
    value class Entity(val id: Int) : Subject
}

/** How a non-local entity is rolled forward. */
internal enum class EntityModel { AUTO, GUESSED_INPUT, BALLISTIC, LINEAR }

internal enum class InterestPriority { LOW, NORMAL, HIGH }

/** Where a trajectory came from; anything but NATIVE / JVM is a fallback with a reason. */
internal enum class TrajectorySource { NATIVE, JVM, STALE_SHIFTED, CONSTANT, LINEAR }

/** Start state for candidate / landing queries. */
internal sealed interface StartRef {
    data class Local(val phase: PredictionPhase) : StartRef
    data class Snapshot(val state: PlayerPhysicsSnapshot, val ignoreEntityId: Int) : StartRef
}
