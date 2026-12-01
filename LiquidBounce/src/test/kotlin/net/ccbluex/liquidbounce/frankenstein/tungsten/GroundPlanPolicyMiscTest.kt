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

import net.ccbluex.liquidbounce.frankenstein.elytra.V3
import net.ccbluex.liquidbounce.test.MinecraftBootstrap
import net.minecraft.world.item.Items
import net.minecraft.world.level.EmptyBlockGetter
import org.junit.jupiter.api.BeforeAll
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ElytraCorridorTest {

    @Test
    fun `the elytra corridor starts at the route leg nearest the player`() {
        val route = (0..40).map { V3(it.toDouble(), 100.0, 0.0) }
        val corridor = ElytraCorridor.slice(route, V3(29.6, 100.0, 0.3), limit = 24)
        assertEquals(29.0f, corridor[0], 1e-4f)
        assertEquals(12 * 3, corridor.size)
        assertEquals(40.0f, corridor[corridor.size - 3], 1e-4f)
        val atStart = ElytraCorridor.slice(route, V3(-3.0, 100.0, 0.0), limit = 24)
        assertEquals(0.0f, atStart[0], 1e-4f)
        assertEquals(24 * 3, atStart.size)
        assertEquals(3, ElytraCorridor.slice(listOf(V3(1.0, 2.0, 3.0)), V3.ZERO, limit = 24).size)
    }
}

class ThrowawayBlocksTest {

    companion object {
        @JvmStatic
        @BeforeAll
        fun bootstrap() = MinecraftBootstrap.ensureInitialized()
    }

    private val world = EmptyBlockGetter.INSTANCE

    @Test
    fun `without a Baritone setting only plain full blocks are throwaway`() {
        assertTrue(ThrowawayBlocks.isThrowaway(Items.COBBLESTONE, null, world))
        assertFalse(ThrowawayBlocks.isThrowaway(Items.TORCH, null, world))
        assertFalse(ThrowawayBlocks.isThrowaway(Items.OAK_SAPLING, null, world))
        assertFalse(ThrowawayBlocks.isThrowaway(Items.CHEST, null, world))
        assertFalse(ThrowawayBlocks.isThrowaway(Items.SAND, null, world))
        assertFalse(ThrowawayBlocks.isThrowaway(Items.AIR, null, world))
    }

    @Test
    fun `Baritone's acceptableThrowawayItems decides when it is set`() {
        val configured = ThrowawayBlocks.parseConfigured("minecraft:dirt, NETHERRACK,")
        assertEquals(setOf("dirt", "netherrack"), configured)
        assertTrue(ThrowawayBlocks.isThrowaway(Items.DIRT, configured, world))
        assertFalse(ThrowawayBlocks.isThrowaway(Items.COBBLESTONE, configured, world))
        assertEquals(null, ThrowawayBlocks.parseConfigured(" , "))
    }

    @Test
    fun `the throwaway count adds up every accepted stack`() {
        val stacks = listOf(
            Items.COBBLESTONE to 64,
            Items.TORCH to 32,
            Items.DIRT to 10,
            Items.AIR to 0,
        )
        assertEquals(74, ThrowawayBlocks.count(stacks, null, world))
    }
}
