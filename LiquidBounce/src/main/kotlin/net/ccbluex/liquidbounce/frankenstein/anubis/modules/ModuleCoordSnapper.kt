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
 *
 * Ported from Anubis 0.9.9 by 4ldenz (GPL-3.0-only).
 */
package net.ccbluex.liquidbounce.frankenstein.anubis.modules

import net.ccbluex.liquidbounce.config.types.list.Tagged
import net.ccbluex.liquidbounce.event.events.KeyboardKeyEvent
import net.ccbluex.liquidbounce.event.events.MouseButtonEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.module.ClientModule
import net.ccbluex.liquidbounce.features.module.ModuleCategories
import net.ccbluex.liquidbounce.features.module.modules.render.ModuleFreeCam
import net.ccbluex.liquidbounce.frankenstein.anubis.AnubisModule
import net.ccbluex.liquidbounce.frankenstein.anubis.CoordFormatter
import net.ccbluex.liquidbounce.utils.client.chat
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.VoxelShape

private const val STEP_PAST_BLOCK = 0.001

/**
 * Port of Anubis `CoordSnapperModule` — copies your current or aimed block coordinates to
 * the system clipboard on [SnapKey] press using [CoordFormatter].
 */
object ModuleCoordSnapper : ClientModule(
    name = "CoordSnapper",
    category = ModuleCategories.MISC,
), AnubisModule {

    enum class TargetMode(override val tag: String) : Tagged {
        LOOKED_AT("LookedAt"),
        OWN_POSITION("OwnPosition"),
    }

    enum class FormatOption(override val tag: String) : Tagged {
        XYZ("XYZ"),
        COMMA_XYZ("CommaXYZ"),
        TP_COMMAND("TpCommand"),
    }

    private val snapKey by bind("SnapKey")
    private val target by enumChoice("Target", TargetMode.LOOKED_AT)
    private val range by float("Range", 256.0f, 16.0f..512.0f, "blocks").visibleWhen {
        target == TargetMode.LOOKED_AT
    }
    private val stopAtFluids by boolean("StopAtFluids", false).visibleWhen {
        target == TargetMode.LOOKED_AT
    }
    private val format by enumChoice("Format", FormatOption.XYZ)
    private val includeDimension by boolean("IncludeDimension", true)
    private val chatConfirmation by boolean("ChatConfirmation", true)

    @Suppress("unused")
    private val keyboardHandler = handler<KeyboardKeyEvent> { event ->
        if (event.screen == null && !snapKey.isUnbound && snapKey.matchesKeyPress(event)) {
            snapIfReady(event.screen)
        }
    }

    @Suppress("unused")
    private val mouseHandler = handler<MouseButtonEvent> { event ->
        if (event.screen == null && !snapKey.isUnbound && snapKey.matchesMousePress(event)) {
            snapIfReady(event.screen)
        }
    }

    private fun snapIfReady(screen: Screen?) {
        if (screen != null || mc.gui.screen() != null) return
        val currentPlayer = mc.player ?: return
        val currentWorld = mc.level ?: return

        val pos: BlockPos = when (target) {
            TargetMode.OWN_POSITION -> currentPlayer.blockPosition()
            TargetMode.LOOKED_AT -> {
                val hitPos = raycastLookedAtBlock(currentPlayer, currentWorld)
                if (hitPos == null) {
                    chat("Nothing copied: no loaded block within ${range.toInt()} blocks", this)
                    return
                }
                if (format == FormatOption.TP_COMMAND) hitPos.above() else hitPos
            }
        }

        val dimLabel = if (includeDimension) CoordFormatter.dimensionLabel(currentWorld.dimension()) else null
        val formatted = CoordFormatter.format(pos.x, pos.y, pos.z, toCoordFormat(format), dimLabel)
        mc.keyboardHandler.clipboard = formatted

        if (chatConfirmation) {
            chat("Copied $formatted", this)
        }
    }

    private fun raycastLookedAtBlock(player: LocalPlayer, world: ClientLevel): BlockPos? {
        val origin: Vec3
        val direction: Vec3
        if (ModuleFreeCam.running) {
            val cam = mc.gameRenderer.mainCamera()
            origin = cam.position()
            direction = Vec3.directionFromRotation(cam.xRot(), cam.yRot())
        } else {
            origin = player.getEyePosition(1.0f)
            direction = player.getViewVector(1.0f)
        }

        val end = origin.add(direction.scale(range.toDouble()))
        val fluidMode = if (stopAtFluids) ClipContext.Fluid.ANY else ClipContext.Fluid.NONE
        var context = ClipContext(origin, end, ClipContext.Block.OUTLINE, fluidMode, player)

        val viewBlock = BlockPos.containing(origin)
        if (startsInside(context, world, viewBlock, origin)) {
            val exit = AABB(viewBlock).clip(end, origin)
            if (exit.isEmpty) {
                return null
            }
            val steppedOrigin = exit.get().add(direction.scale(STEP_PAST_BLOCK))
            context = ClipContext(steppedOrigin, end, ClipContext.Block.OUTLINE, fluidMode, player)
        }

        val hit = world.clip(context)
        return if (hit.type == HitResult.Type.BLOCK) hit.blockPos else null
    }

    private fun startsInside(
        context: ClipContext,
        world: ClientLevel,
        pos: BlockPos,
        point: Vec3,
    ): Boolean {
        val blockShape = context.getBlockShape(world.getBlockState(pos), world, pos)
        val fluidShape = context.getFluidShape(world.getFluidState(pos), world, pos)
        return shapeContains(blockShape, pos, point) || shapeContains(fluidShape, pos, point)
    }

    private fun shapeContains(shape: VoxelShape, pos: BlockPos, point: Vec3): Boolean =
        shape.toAabbs().any { box -> box.move(pos).contains(point) }

    fun toCoordFormat(option: FormatOption): CoordFormatter.Format = when (option) {
        FormatOption.XYZ -> CoordFormatter.Format.XYZ
        FormatOption.COMMA_XYZ -> CoordFormatter.Format.COMMA_XYZ
        FormatOption.TP_COMMAND -> CoordFormatter.Format.TP_COMMAND
    }
}
