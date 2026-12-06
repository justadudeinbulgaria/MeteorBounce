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
package net.ccbluex.liquidbounce.frankenstein.anubis

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.ccbluex.liquidbounce.render.ClientRenderPipelines
import net.ccbluex.liquidbounce.render.WorldRenderEnvironment
import net.ccbluex.liquidbounce.render.drawCustomMesh
import net.ccbluex.liquidbounce.render.engine.type.Color4b
import net.ccbluex.liquidbounce.render.withPositionRelativeToCamera
import net.minecraft.util.ARGB
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin

/**
 * Renders 2D [AnubisGlyphShapes] tables, 3D rings/arcs, and lines into LiquidBounce's [WorldRenderEnvironment]
 * using [ClientRenderPipelines.quads] and [ClientRenderPipelines.lines].
 *
 * All world positions passed into these helpers are absolute world coordinates; camera-relative
 * translation is handled internally.
 */
object AnubisGlyphRenderer {

    private const val MIN_ALPHA = 3

    val DEFAULT_MAIN_COLOR = Color4b(0x10, 0xB9, 0x81, 0xFF) // Jade scarab emerald
    val DEFAULT_SECOND_COLOR = Color4b(0xF5, 0x9E, 0x0B, 0xFF) // Egyptian gold
    val DEFAULT_HIT_COLOR = Color4b(0xEF, 0x44, 0x44, 0xFF) // Hit flash crimson
    val THEME_MAIN_COLOR = Color4b(0xA8, 0x55, 0xF7, 0xFF) // Cosmic violet
    val THEME_SECOND_COLOR = Color4b(0xF5, 0x9E, 0x0B, 0xFF) // Warm gold

    data class BillboardSpec(
        val width: Float,
        val height: Float = width,
        val angle: Float = 0f,
        val shiftU: Float = 0f,
        val shiftV: Float = 0f,
    )

    data class RingBandSpec(
        val innerRadius: Float,
        val outerRadius: Float,
        val fromAngle: Float = 0f,
        val toAngle: Float = (Math.PI * 2.0).toFloat(),
        val segments: Int = 32,
    )

    /**
     * Draws a camera-facing billboarded [shape] centered at world [pos].
     */
    fun WorldRenderEnvironment.drawGlyphBillboard(
        shape: FloatArray,
        pos: Vec3,
        size: Float,
        angle: Float = 0f,
        argb: Int,
        noDepthTest: Boolean = false,
    ) {
        drawGlyphBillboard(
            shape = shape,
            pos = pos,
            spec = BillboardSpec(width = size, height = size, angle = angle),
            argb = argb,
            noDepthTest = noDepthTest,
        )
    }

    /**
     * Draws a camera-facing billboarded [shape] with asymmetric width/height and UV-plane offset.
     */
    fun WorldRenderEnvironment.drawGlyphBillboard(
        shape: FloatArray,
        pos: Vec3,
        spec: BillboardSpec,
        argb: Int,
        noDepthTest: Boolean = false,
    ) {
        if (ARGB.alpha(argb) < MIN_ALPHA || shape.size < 8) {
            return
        }

        val left = camera.leftVector()
        val up = camera.upVector()
        val rightX = -left.x().toDouble()
        val rightY = -left.y().toDouble()
        val rightZ = -left.z().toDouble()

        val cosA = cos(spec.angle.toDouble())
        val sinA = sin(spec.angle.toDouble())

        val axisU = Vec3(
            (rightX * cosA + up.x() * sinA) * spec.width,
            (rightY * cosA + up.y() * sinA) * spec.width,
            (rightZ * cosA + up.z() * sinA) * spec.width,
        )
        val axisV = Vec3(
            (up.x() * cosA - rightX * sinA) * spec.height,
            (up.y() * cosA - rightY * sinA) * spec.height,
            (up.z() * cosA - rightZ * sinA) * spec.height,
        )
        val shiftedOrigin = if (spec.shiftU == 0f && spec.shiftV == 0f) {
            pos
        } else {
            pos.add(
                axisU.x * spec.shiftU + axisV.x * spec.shiftV,
                axisU.y * spec.shiftU + axisV.y * spec.shiftV,
                axisU.z * spec.shiftU + axisV.z * spec.shiftV,
            )
        }
        drawGlyphOriented(shape, shiftedOrigin, axisU, axisV, argb, noDepthTest)
    }

    /**
     * Draws an arbitrarily oriented [shape] at world [origin] spanned by basis vectors [axisU] and [axisV].
     */
    fun WorldRenderEnvironment.drawGlyphOriented(
        shape: FloatArray,
        origin: Vec3,
        axisU: Vec3,
        axisV: Vec3,
        argb: Int,
        noDepthTest: Boolean = false,
    ) {
        if (ARGB.alpha(argb) < MIN_ALPHA || shape.size < 8) {
            return
        }

        withPositionRelativeToCamera(origin) {
            drawCustomMesh(ClientRenderPipelines.quads(noDepthTest)) { pose ->
                var i = 0
                while (i + 7 < shape.size) {
                    emitQuadVertex(pose, axisU, axisV, shape[i], shape[i + 1], argb)
                    emitQuadVertex(pose, axisU, axisV, shape[i + 2], shape[i + 3], argb)
                    emitQuadVertex(pose, axisU, axisV, shape[i + 4], shape[i + 5], argb)
                    emitQuadVertex(pose, axisU, axisV, shape[i + 6], shape[i + 7], argb)
                    i += 8
                }
            }
        }
    }

    /**
     * Draws a flat horizontal 3D full ring on the XZ plane centered at world [center].
     */
    fun WorldRenderEnvironment.drawRing3D(
        center: Vec3,
        innerRadius: Float,
        outerRadius: Float,
        segments: Int = 32,
        argb: Int,
        noDepthTest: Boolean = false,
    ) {
        drawBand3D(
            center = center,
            spec = RingBandSpec(innerRadius = innerRadius, outerRadius = outerRadius, segments = segments),
            argb = argb,
            noDepthTest = noDepthTest,
        )
    }

    /**
     * Draws a flat horizontal 3D ring or partial arc band on the XZ plane centered at world [center].
     */
    fun WorldRenderEnvironment.drawBand3D(
        center: Vec3,
        spec: RingBandSpec,
        argb: Int,
        noDepthTest: Boolean = false,
    ) {
        if (spec.outerRadius <= spec.innerRadius || spec.segments <= 0 || ARGB.alpha(argb) < MIN_ALPHA) {
            return
        }

        val flip = if (camera.position().y >= center.y) -1f else 1f
        val step = (spec.toAngle - spec.fromAngle) / spec.segments

        withPositionRelativeToCamera(center) {
            drawCustomMesh(ClientRenderPipelines.quads(noDepthTest)) { pose ->
                var cosA = cos(spec.fromAngle.toDouble()).toFloat()
                var sinA = sin(spec.fromAngle.toDouble()).toFloat()
                for (i in 1..spec.segments) {
                    val angle = (spec.fromAngle + step * i).toDouble()
                    val cosB = cos(angle).toFloat()
                    val sinB = sin(angle).toFloat()
                    addVertex(pose, cosA * spec.innerRadius, 0f, flip * sinA * spec.innerRadius).setColor(argb)
                    addVertex(pose, cosA * spec.outerRadius, 0f, flip * sinA * spec.outerRadius).setColor(argb)
                    addVertex(pose, cosB * spec.outerRadius, 0f, flip * sinB * spec.outerRadius).setColor(argb)
                    addVertex(pose, cosB * spec.innerRadius, 0f, flip * sinB * spec.innerRadius).setColor(argb)
                    cosA = cosB
                    sinA = sinB
                }
            }
        }
    }

    /**
     * Draws a single 3D line segment between world coordinates [from] and [to].
     */
    fun WorldRenderEnvironment.drawLine3D(
        from: Vec3,
        to: Vec3,
        argb: Int,
        noDepthTest: Boolean = false,
    ) {
        if (ARGB.alpha(argb) < MIN_ALPHA) {
            return
        }

        withPositionRelativeToCamera(from) {
            val dx = (to.x - from.x).toFloat()
            val dy = (to.y - from.y).toFloat()
            val dz = (to.z - from.z).toFloat()
            drawCustomMesh(ClientRenderPipelines.lines(noDepthTest)) { pose ->
                addVertex(pose, 0f, 0f, 0f).setColor(argb)
                addVertex(pose, dx, dy, dz).setColor(argb)
            }
        }
    }

    fun lerpArgb(from: Int, to: Int, t: Float): Int =
        Color4b(from).interpolateTo(Color4b(to), t.coerceIn(0f, 1f).toDouble()).argb

    fun withAlpha(argb: Int, alphaFactor: Float): Int {
        val alpha = (ARGB.alpha(argb) * alphaFactor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        return ARGB.color(alpha, ARGB.red(argb), ARGB.green(argb), ARGB.blue(argb))
    }

    private fun VertexConsumer.emitQuadVertex(
        pose: PoseStack.Pose,
        axisU: Vec3,
        axisV: Vec3,
        u: Float,
        v: Float,
        argb: Int,
    ) {
        val x = (axisU.x * u + axisV.x * v).toFloat()
        val y = (axisU.y * u + axisV.y * v).toFloat()
        val z = (axisU.z * u + axisV.z * v).toFloat()
        addVertex(pose, x, y, z).setColor(argb)
    }
}
