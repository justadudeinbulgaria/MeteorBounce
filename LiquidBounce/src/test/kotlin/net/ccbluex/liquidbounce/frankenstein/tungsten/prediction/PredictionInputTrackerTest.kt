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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.PlayerSafeWalkEvent
import net.ccbluex.liquidbounce.frankenstein.modules.SafeWalkReentrancyGuard
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.function.Consumer

class PredictionInputTrackerTest {

    @Test
    fun `safe-walk evaluation reaches handlers that guard against recursion`() {
        // ModuleSmartUtility's SafeWalkAssist wraps its handler in SafeWalkReentrancyGuard, as here.
        val listener = object : EventListener {}
        val hook = listener.on(PlayerSafeWalkEvent::class.java, Consumer { ev ->
            SafeWalkReentrancyGuard.runIfNotEntered { ev.isSafeWalk = true }
        })
        try {
            assertTrue(
                PredictionInputTracker.evaluateSafeWalk(),
                "the tracker must see the same safe-walk result SimulatedPlayerInput.fromClientPlayer gets",
            )
        } finally {
            hook.close()
        }
    }
}
