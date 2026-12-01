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

/**
 * Module Jesus
 *
 * Native rewrite of Wurst's Jesus hack: lets you walk on liquids by giving
 * them a solid collision shape while you are not submerged.
 */
package net.ccbluex.liquidbounce.frankenstein.modules

import net.ccbluex.liquidbounce.event.events.BlockShapeEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.event.tickHandler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.utils.client.mc
import net.minecraft.world.phys.shapes.Shapes

object ModuleJesus : ClientModule("Jesus", ModuleCategories.MOVEMENT, aliases = listOf("WaterWalk")) {

    private var tickTimer = 10

    @Suppress("unused")
    private val shapeHandler = handler<BlockShapeEvent> { event ->
        if (event.state.fluidState.isEmpty) {
            return@handler
        }

        if (shouldBeSolid()) {
            event.shape = Shapes.block()
        }
    }

    @Suppress("unused")
    private val tick = tickHandler {
        val player = mc.player ?: return@tickHandler

        if (mc.options.keyShift.isDown) {
            return@tickHandler
        }

        val velocity = player.deltaMovement

        // move up in liquid
        if (player.isInWater || player.isInLava) {
            player.setDeltaMovement(velocity.x, 0.11, velocity.z)
            tickTimer = 0
            return@tickHandler
        }

        // simulate jumping out of water
        when (tickTimer) {
            0 -> player.setDeltaMovement(velocity.x, 0.30, velocity.z)
            1 -> player.setDeltaMovement(velocity.x, 0.0, velocity.z)
        }

        tickTimer++
    }

    private fun shouldBeSolid(): Boolean {
        val player = mc.player ?: return false
        return player.fallDistance <= 3f &&
            !mc.options.keyShift.isDown &&
            !player.isInWater &&
            !player.isInLava
    }
}
