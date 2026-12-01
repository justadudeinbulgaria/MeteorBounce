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

package net.ccbluex.liquidbounce.frankenstein.baritone

import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/** The unit-test classpath has no Baritone, which is exactly the "not installed" case. */
class BaritoneServiceUnavailableTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `actions fail cleanly without Baritone`() {
        assertFalse(BaritoneService.available)
        assertFalse(BaritoneService.goto(BaritoneGoal.Block(0, 64, 0)))
        assertFalse(BaritoneService.mine(listOf("stone"), 5))
        assertFalse(BaritoneService.follow("Steve"))
        recordingDrivers { BaritoneService.stop() }

        val status = BaritoneService.status
        assertFalse(status.available)
        assertNotNull(status.unavailableReason)
        assertFalse(status.isActive)
    }

    /** The pilots and Tungsten drive without Baritone too, so a stop (`.b stop`, a cruise disengage) must reach them. */
    @Test
    fun `stop still ends what drives without Baritone`() {
        assertFalse(BaritoneService.available)
        assertEquals(listOf("user", "rule"), recordingDrivers { BaritoneService.stop(); BaritoneService.stop("rule") })
    }

    /** Runs [block] with the drivers' stop recorded, not run: it needs a client. Returns the owners it was asked by. */
    private fun recordingDrivers(block: () -> Unit): List<String> {
        val real = BaritoneService.stopDrivers
        val owners = ArrayList<String>()
        BaritoneService.stopDrivers = { owners += it }
        try {
            block()
        } finally {
            BaritoneService.stopDrivers = real
        }
        return owners
    }

    @Test
    fun `settings report nothing without Baritone`() {
        assert(BaritoneService.settingNames().isEmpty())
        assert(BaritoneService.getSetting("allowBreak") == null)
        assert(BaritoneService.setSetting("allowBreak", "false").isFailure)
    }
}
