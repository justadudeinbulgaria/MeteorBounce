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

import net.ccbluex.liquidbounce.event.EventListener
import net.ccbluex.liquidbounce.event.events.WorldRenderEvent
import net.ccbluex.liquidbounce.event.handler
import net.ccbluex.liquidbounce.features.misc.SelfDestruct
import net.ccbluex.liquidbounce.frankenstein.baritone.ModuleBaritone
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.WorldRenderEnvironment
import net.ccbluex.liquidbounce.render.drawBox
import net.ccbluex.liquidbounce.render.drawCustomMesh
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.renderEnvironment
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3

/**
 * Single-batch 3D visualization of Unified Tungsten automation:
 * - Planned macro A* route ribbon (emerald ground, cyan parkour/slime jumps, gold pillar/ascend)
 * - Cost-colored `20 Hz` MPPI physics rollout fan (capped at [MAX_FAN_SEGMENTS] segments)
 * - Upcoming queued block break (amber) and block placement (cyan) wireframes
 */
@Suppress("MagicNumber")
internal object TungstenWorldRenderer : EventListener {

    const val MAX_FAN_SEGMENTS = 512
    private const val MAX_RENDER_DISTANCE_SQ = 96.0 * 96.0
    private const val MAX_BLOCK_BOXES = 8
    private const val RIBBON_LIFT = 0.08f

    private const val ROUTE_GROUND_ARGB = 0xCC10B981.toInt()
    private const val ROUTE_PARKOUR_ARGB = 0xE038BDF8.toInt()
    private const val ROUTE_VERTICAL_ARGB = 0xDCFBBF24.toInt()

    private val breakFaceColor = Color4b(245, 158, 11, 45)
    private val breakOutlineColor = Color4b(245, 158, 11, 210)
    private val placeFaceColor = Color4b(56, 189, 248, 50)
    private val placeOutlineColor = Color4b(56, 189, 248, 220)
    private val fullBlockBox = AABB(0.0, 0.0, 0.0, 1.0, 1.0, 1.0)

    /** Synced from `TungstenAutomationHudComponent`'s `ShowWorldRollouts` toggle. */
    @Volatile
    var hudShowWorldRollouts: Boolean = true

    fun register() {
        // Touches singleton so EventListener handlers bind on initialization
    }

    /**
     * Reads the pre-normalized `[0.0f .. 1.0f]` cost stored by native `MppiController` in the 4th float
     * of each `outFanXYZCost` vertex (`MppiController.cpp:616-625`) without re-shifting by `minCost`.
     */
    internal fun fanVertexArgbAt(decision: MppiDecision, vertexIndex: Int, alpha: Int = 0xBF): Int =
        costToArgb(decision.fanVerticesXYZCost[vertexIndex * 4 + 3], alpha)

    /** Normalized `[0..1]` trajectory cost mapped smoothly from emerald -> amber -> coral red. */
    fun costToArgb(normalizedCost: Float, alpha: Int = 0xBF): Int {
        val t = normalizedCost.coerceIn(0f, 1f)
        val r: Int
        val g: Int
        val b: Int
        if (t < 0.5f) {
            val u = t * 2f
            r = (52 + (251 - 52) * u).toInt()
            g = (211 + (191 - 211) * u).toInt()
            b = (153 + (36 - 153) * u).toInt()
        } else {
            val u = (t - 0.5f) * 2f
            r = (251 + (248 - 251) * u).toInt()
            g = (191 + (113 - 191) * u).toInt()
            b = (36 + (113 - 36) * u).toInt()
        }
        return ((alpha and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    }

    @Suppress("unused")
    private val worldRenderHandler = handler<WorldRenderEvent> { event ->
        if (SelfDestruct.isDestructed || !ModuleBaritone.enabled || !hudShowWorldRollouts) return@handler
        if (!ModuleBaritone.TungstenSettings.exportRolloutFan) return@handler
        if (!TungstenEngine.isActive && !TungstenExecutor.lastDecision.shouldOverrideInputs) return@handler

        val plan = TungstenEngine.currentPlan
        val decision = TungstenEngine.lastMppiDecision
        if (plan == null && decision == null) return@handler

        event.renderEnvironment {
            val cam = camera.position()
            withPositionRelativeToCamera {
                if (plan != null) {
                    drawPlannedRoute(plan, TungstenEngine.currentWaypointIndex, cam)
                }
                if (decision != null && decision.exportedFanCount > 0 && decision.exportedHorizon > 1) {
                    drawRolloutFan(decision, cam)
                }
            }
            if (plan != null) {
                drawUpcomingBlockActions(plan, TungstenEngine.currentWaypointIndex, cam)
            }
        }
    }

    private fun WorldRenderEnvironment.drawPlannedRoute(
        plan: MacroPlanData,
        startIdx: Int,
        cam: Vec3,
    ) {
        val wps = plan.waypoints
        if (wps.size < 2) return
        val first = (startIdx - 1).coerceIn(0, wps.size - 2)
        val last = minOf(wps.lastIndex, first + 96)
        if (last <= first) return

        drawCustomMesh(pipeline = ClientRenderPipelines.lines(noDepthTest = true)) { pose ->
            for (i in first until last) {
                val a = wps[i]
                val b = wps[i + 1]
                val ax = a.x + 0.5
                val ay = a.y + RIBBON_LIFT.toDouble()
                val az = a.z + 0.5
                if (cam.distanceToSqr(ax, ay, az) > MAX_RENDER_DISTANCE_SQ) continue

                val bx = b.x + 0.5
                val by = b.y + RIBBON_LIFT.toDouble()
                val bz = b.z + 0.5
                val color = when (b.moveKind) {
                    MacroMoveType.PARKOUR, MacroMoveType.SLIME_BOUNCE -> ROUTE_PARKOUR_ARGB
                    MacroMoveType.PILLAR, MacroMoveType.ASCEND, MacroMoveType.DOWNWARD -> ROUTE_VERTICAL_ARGB
                    else -> ROUTE_GROUND_ARGB
                }
                addVertex(pose, ax.toFloat(), ay.toFloat(), az.toFloat()).setColor(color)
                addVertex(pose, bx.toFloat(), by.toFloat(), bz.toFloat()).setColor(color)
            }
        }
    }

    private fun WorldRenderEnvironment.drawRolloutFan(
        decision: MppiDecision,
        cam: Vec3,
    ) {
        val fanCount = decision.exportedFanCount
        val horizon = decision.exportedHorizon
        val data = decision.fanVerticesXYZCost
        if (data.size < fanCount * horizon * 4 || horizon < 2) return

        val rawSegmentsPerSample = horizon - 1
        val stepStride = ((fanCount * rawSegmentsPerSample + MAX_FAN_SEGMENTS - 1) / MAX_FAN_SEGMENTS).coerceAtLeast(1)

        var emittedSegments = 0
        drawCustomMesh(pipeline = ClientRenderPipelines.lines(noDepthTest = true)) { pose ->
            for (k in 0 until fanCount) {
                val baseIdx = k * horizon * 4
                val sx = data[baseIdx].toDouble()
                val sy = data[baseIdx + 1].toDouble()
                val sz = data[baseIdx + 2].toDouble()
                if (cam.distanceToSqr(sx, sy, sz) > MAX_RENDER_DISTANCE_SQ) continue

                var t = 0
                while (t < horizon - 1 && emittedSegments < MAX_FAN_SEGMENTS) {
                    val nextT = minOf(horizon - 1, t + stepStride)
                    val v0 = k * horizon + t
                    val v1 = k * horizon + nextT
                    val i0 = v0 * 4
                    val i1 = v1 * 4
                    val c0 = fanVertexArgbAt(decision, v0)
                    val c1 = fanVertexArgbAt(decision, v1)
                    addVertex(pose, data[i0], data[i0 + 1] + RIBBON_LIFT, data[i0 + 2]).setColor(c0)
                    addVertex(pose, data[i1], data[i1 + 1] + RIBBON_LIFT, data[i1 + 2]).setColor(c1)
                    emittedSegments++
                    t = nextT
                }
            }
        }
    }

    private fun WorldRenderEnvironment.drawUpcomingBlockActions(
        plan: MacroPlanData,
        startIdx: Int,
        cam: Vec3,
    ) {
        val wps = plan.waypoints
        if (wps.isEmpty() || startIdx >= wps.size) return
        val first = startIdx.coerceAtLeast(0)
        val window = wps.subList(first, minOf(wps.size, first + 17))
        var drawn = 0
        for (wp in window) {
            drawn = drawWaypointBlockBoxes(wp, cam, drawn)
            if (drawn >= MAX_BLOCK_BOXES) return
        }
    }

    private fun WorldRenderEnvironment.drawWaypointBlockBoxes(
        wp: PlannedMacroWaypoint,
        cam: Vec3,
        alreadyDrawn: Int,
    ): Int {
        var drawn = alreadyDrawn
        for (bp in wp.toBreak) {
            if (drawn >= MAX_BLOCK_BOXES) return drawn
            if (drawActionBox(bp, cam, breakFaceColor, breakOutlineColor)) drawn++
        }
        val place = wp.placePos
        if (place != null && drawn < MAX_BLOCK_BOXES && drawActionBox(place, cam, placeFaceColor, placeOutlineColor)) {
            drawn++
        }
        return drawn
    }

    private fun WorldRenderEnvironment.drawActionBox(
        pos: BlockPos,
        cam: Vec3,
        face: Color4b,
        outline: Color4b,
    ): Boolean {
        if (cam.distanceToSqr(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) > MAX_RENDER_DISTANCE_SQ) return false
        withPositionRelativeToCamera(pos) {
            drawBox(
                fullBlockBox,
                faceColor = face,
                outlineColor = outline,
                noDepthTest = true,
            )
        }
        return true
    }
}
