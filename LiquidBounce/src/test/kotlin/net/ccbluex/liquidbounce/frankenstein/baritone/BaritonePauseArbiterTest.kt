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

import net.ccbluex.liquidbounce.event.EventManager
import net.ccbluex.liquidbounce.event.events.ModuleToggleEvent
import net.ccbluex.liquidbounce.event.events.WorldChangeEvent
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Pauses must never outlive the module or world that took them. */
class BaritonePauseArbiterTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @BeforeEach
    fun reset() {
        EventManager.callEvent(WorldChangeEvent(null))
    }

    @Test
    fun `disabling a module releases its pause`() {
        BaritonePauseArbiter.pause("KillAura", "rotating")
        BaritonePauseArbiter.pause("user", "manual")
        EventManager.callEvent(ModuleToggleEvent("KillAura", hidden = false, enabled = false))
        assertEquals(listOf("user"), BaritonePauseArbiter.holds.map { it.owner })
    }

    @Test
    fun `enabling a module keeps other pauses`() {
        BaritonePauseArbiter.pause("KillAura", "rotating")
        EventManager.callEvent(ModuleToggleEvent("KillAura", hidden = false, enabled = true))
        assertTrue(BaritonePauseArbiter.isHeldBy("KillAura"))
    }

    @Test
    fun `changing world releases every pause`() {
        BaritonePauseArbiter.pause("KillAura", "rotating")
        BaritonePauseArbiter.pause("user", "manual")
        EventManager.callEvent(WorldChangeEvent(null))
        assertFalse(BaritonePauseArbiter.isPaused)
    }

    @Test
    fun `status lists the pause owners`() {
        BaritonePauseArbiter.pause("Scaffold", "placing")
        assertEquals(listOf("Scaffold"), BaritoneService.pausedBy())
    }
}
