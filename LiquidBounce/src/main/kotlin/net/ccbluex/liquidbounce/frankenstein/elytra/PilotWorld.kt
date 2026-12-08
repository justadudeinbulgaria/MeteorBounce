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
package net.ccbluex.liquidbounce.frankenstein.elytra

import net.ccbluex.liquidbounce.frankenstein.baritone.rules.ScanRings
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.tags.BlockTags
import net.minecraft.tags.FluidTags
import net.minecraft.world.level.block.Blocks
import kotlin.math.floor

/** The live world as the pilot's pure parts see it (game thread only) */
internal object PilotWorld {

    private val HAZARDS = setOf(
        Blocks.MAGMA_BLOCK, Blocks.CAMPFIRE, Blocks.SOUL_CAMPFIRE, Blocks.POWDER_SNOW, Blocks.CACTUS,
        Blocks.SWEET_BERRY_BUSH, Blocks.WITHER_ROSE,
    )

    fun flight(level: ClientLevel): FlightWorld {
        val pos = BlockPos.MutableBlockPos()
        val ground = ground(level)
        return object : FlightWorld {
            override fun passable(x: Int, y: Int, z: Int): Boolean {
                val state = level.getBlockState(pos.set(x, y, z))
                return state.isAir || state.getCollisionShape(level, pos).isEmpty && state.fluidState.isEmpty && !state.`is`(BlockTags.FIRE)
            }

            override fun landable(x: Int, y: Int, z: Int) = ground.at(x, y, z) == Ground.SAFE

            override fun isWater(x: Int, y: Int, z: Int): Boolean =
                !level.getBlockState(pos.set(x, y, z)).fluidState.isEmpty
        }
    }

    fun ground(level: ClientLevel): GroundView {
        val pos = BlockPos.MutableBlockPos()
        return GroundView { x, y, z ->
            val state = level.getBlockState(pos.set(x, y, z))
            when {
                state.fluidState.`is`(FluidTags.LAVA) || state.`is`(BlockTags.FIRE) || state.block in HAZARDS -> Ground.HAZARD
                !state.fluidState.isEmpty -> Ground.SAFE
                state.isAir || state.getCollisionShape(level, pos).isEmpty -> Ground.AIR
                else -> Ground.SAFE
            }
        }
    }

    /** Blocks of air above the player's head, over all of its hitbox (see [TakeoffSpot.headroom]) */
    fun headroom(level: ClientLevel, player: LocalPlayer): Int = TakeoffSpot.headroom(flight(level), player.x, player.blockY, player.z)

    /** The nearest standing spot within [radius] blocks with enough air above to take off (see [TakeoffSpot]) */
    fun takeoffSpot(level: ClientLevel, feet: BlockPos, radius: Int): BlockPos? = TakeoffSpot.find(flight(level), feet, radius)
}

/**
 * Where to walk to take off: the nearest spot within reach of walking (up to 3 blocks down, at most
 * 1 up — a roof over the start is not a spot) with solid ground below and room to jump and deploy.
 */
object TakeoffSpot {
    private const val AIR_ABOVE = 4

    private const val STANDING_HALF_WIDTH = 0.3

    /** Blocks of air above the head over every column the standing hitbox at (x, z) overlaps, up to [limit] */
    fun headroom(world: FlightWorld, x: Double, feetY: Int, z: Double, limit: Int = 8): Int {
        val columns = (floor(x - STANDING_HALF_WIDTH).toInt()..floor(x + STANDING_HALF_WIDTH).toInt()).flatMap { cx ->
            (floor(z - STANDING_HALF_WIDTH).toInt()..floor(z + STANDING_HALF_WIDTH).toInt()).map { cz -> cx to cz }
        }
        var n = 0
        while (n < limit && columns.all { (cx, cz) -> world.passable(cx, feetY + 2 + n, cz) }) n++
        return n
    }

    fun find(world: FlightWorld, feet: BlockPos, radius: Int): BlockPos? {
        for (ring in 1..radius) {
            var found: BlockPos? = null
            ScanRings.ring(ring, radius) { dx, dz ->
                if (found != null) return@ring
                for (dy in 1 downTo -3) {
                    val x = feet.x + dx
                    val y = feet.y + dy
                    val z = feet.z + dz
                    if (isSafeTakeoffBase(world, x, y, z)) {
                        found = BlockPos(x, y, z)
                        return@ring
                    }
                }
            }
            found?.let { return it }
        }
        return null
    }

    private fun isSafeTakeoffBase(world: FlightWorld, x: Int, y: Int, z: Int): Boolean =
        world.landable(x, y - 1, z) && !world.isWater(x, y - 1, z) && !world.isWater(x, y, z) &&
            (0 until 2 + AIR_ABOVE).all { world.passable(x, y + it, z) }
}
