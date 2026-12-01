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

import net.ccbluex.liquidbounce.injection.mixins.baritone.BaritoneBridgeMixinPlugin
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BaritoneReviewFixesTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() {
            MinecraftBootstrap.ensureInitialized()
        }
    }

    @Test
    fun `a standalone Baritone wins over the bundled one`() {
        assertEquals(BaritoneStatus.Source.STANDALONE, detectSource { it == "baritone" || it == "baritone-meteor" })
        assertEquals(BaritoneStatus.Source.BUNDLED, detectSource { it == "baritone-meteor" })
        assertEquals(BaritoneStatus.Source.NONE, detectSource { false })
    }

    @Test
    fun `hooks apply to the bundled Baritone only`() {
        assertEquals(true, BaritoneBridgeMixinPlugin.shouldApply(true, false))
        assertEquals(false, BaritoneBridgeMixinPlugin.shouldApply(true, true))
        assertEquals(false, BaritoneBridgeMixinPlugin.shouldApply(false, false))
    }

    @Test
    fun `a failed action reports its own reason at once`() {
        BaritoneService.goto(BaritoneGoal.Block(0, 64, 0))
        assertEquals("not installed", BaritoneService.lastActionError)
    }

    @Test
    fun `unknown blocks are rejected before anything starts`() {
        val known = setOf("diamond_ore", "minecraft:stone")
        assertEquals("unknown block 'diamon_ore'", validateBlocks(listOf("diamond_ore", "diamon_ore")) { it in known })
        assertNull(validateBlocks(listOf("diamond_ore", "minecraft:stone")) { it in known })
        assertEquals("no blocks given", validateBlocks(emptyList()) { true })
    }

    @Test
    fun `queue changes are reported for saving`() {
        val queue = BaritoneTaskQueue()
        var saved = 0
        queue.onChange = { saved++ }
        queue.add(BaritoneTask("goto 0 0"))
        queue.add(BaritoneTask("mine stone 1"))
        queue.move(1, 0)
        queue.remove(0)
        queue.clear()
        assertEquals(5, saved)
    }

    @Test
    fun `queued commands round-trip through text`() {
        val tasks = listOf(BaritoneTask("goto 1 2 3"), BaritoneTask("mine \"diamond_ore\" 4"))
        assertEquals(tasks, BaritoneTaskQueue.decode(BaritoneTaskQueue.encode(tasks)))
        assertEquals(emptyList(), BaritoneTaskQueue.decode(""))
    }
}
