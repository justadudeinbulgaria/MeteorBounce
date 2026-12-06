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

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Procedural 2D glyph quad tables ported verbatim from Anubis `GlyphShapes` and `RelicGlyphs`.
 *
 * Each [FloatArray] contains packed quads of 8 floats: `[x0, y0, x1, y1, x2, y2, x3, y3]`.
 */
object AnubisGlyphShapes {

    val ANKH: FloatArray = EgyptianGlyphs.ankh()
    val SCARAB: FloatArray = EgyptianGlyphs.scarab()
    val SPARK: FloatArray = EgyptianGlyphs.spark()
    val GRAIN: FloatArray = GlyphBuilder().quads(
        -0.8f, -0.62f, 0.72f, -0.88f, 0.9f, 0.46f, -0.52f, 0.82f,
    ).build()
    val DIAMOND: FloatArray = GlyphBuilder().quads(
        0.0f, -1.0f, 1.0f, 0.0f, 0.0f, 1.0f, -1.0f, 0.0f,
    ).build()
    val DISK: FloatArray = GlyphBuilder().disk(cx = 0.0f, cy = 0.0f, rx = 1.0f, ry = 1.0f, sides = 12).build()
    val OCTAGON: FloatArray = GlyphBuilder().disk(cx = 0.0f, cy = 0.0f, rx = 1.0f, ry = 1.0f, sides = 8).build()
    val HALO: FloatArray = GlyphBuilder().arc(
        cx = 0.0f,
        cy = 0.0f,
        innerX = 0.84f,
        innerY = 0.84f,
        outerX = 1.0f,
        outerY = 1.0f,
        from = 0.0f,
        to = (PI * 2.0).toFloat(),
        steps = 20,
    ).build()
    val EYE: FloatArray = EgyptianGlyphs.horusEye()
    val EYE_PUPIL: FloatArray = GlyphBuilder()
        .offset(-0.14f, 0.04f)
        .disk(cx = -0.08f, cy = 0.07f, rx = 0.19f, ry = 0.19f, sides = 8)
        .build()
    val EYE_COMPLETE: FloatArray = CurrencyGlyphs.joinGlyphs(EYE, EYE_PUPIL)
    val DJED: FloatArray = EgyptianGlyphs.djed()
    val FEATHER: FloatArray = EgyptianGlyphs.feather()
    val WAS: FloatArray = EgyptianGlyphs.was()
    val DOLLAR: FloatArray = CurrencyGlyphs.dollar()
    val EURO: FloatArray = CurrencyGlyphs.euro()
    val BITCOIN: FloatArray = CurrencyGlyphs.bitcoin()
}

private object EgyptianGlyphs {

    fun ankh(): FloatArray {
        val b = GlyphBuilder()
        b.quads(
            -0.17f, -1.0f, 0.17f, -1.0f, 0.09f, 0.06f, -0.09f, 0.06f,
            -0.56f, -0.02f, -0.09f, 0.04f, -0.09f, 0.2f, -0.56f, 0.26f,
            -0.09f, 0.04f, 0.09f, 0.04f, 0.09f, 0.2f, -0.09f, 0.2f,
            0.09f, 0.04f, 0.56f, -0.02f, 0.56f, 0.26f, 0.09f, 0.2f,
        )
        b.arc(
            cx = 0.0f,
            cy = 0.6f,
            innerX = 0.19f,
            innerY = 0.28f,
            outerX = 0.3f,
            outerY = 0.42f,
            from = (-PI / 2.0).toFloat(),
            to = (PI * 3.0 / 2.0).toFloat(),
            steps = 10,
        )
        return b.build()
    }

    fun scarab(): FloatArray {
        val b = GlyphBuilder()
        val gap = 0.035f
        val cy = -0.12f
        val rx = 0.56f
        val ry = 0.78f
        val steps = 5

        for (i in 0 until steps) {
            val a0 = PI / 2.0 + PI * i / steps
            val a1 = PI / 2.0 + PI * (i + 1) / steps
            val y0 = cy + sin(a0).toFloat() * ry
            val y1 = cy + sin(a1).toFloat() * ry
            val x0 = cos(a0).toFloat() * rx - gap
            val x1 = cos(a1).toFloat() * rx - gap
            b.quads(
                -gap, y0, x0, y0, x1, y1, -gap, y1,
                gap, -y0 + 2.0f * cy, -x0, -y0 + 2.0f * cy, -x1, -y1 + 2.0f * cy, gap, -y1 + 2.0f * cy,
            )
        }

        b.quads(
            -0.44f, 0.62f, 0.44f, 0.62f, 0.33f, 0.86f, -0.33f, 0.86f,
            -0.24f, 0.86f, 0.24f, 0.86f, 0.13f, 1.0f, -0.13f, 1.0f,
        )
        b.stroke(0.055f, -0.34f, 0.7f, -0.62f, 0.8f, -0.74f, 0.98f)
        b.stroke(0.055f, 0.34f, 0.7f, 0.62f, 0.8f, 0.74f, 0.98f)
        b.stroke(0.055f, -0.5f, 0.12f, -0.82f, 0.2f, -0.92f, 0.04f)
        b.stroke(0.055f, 0.5f, 0.12f, 0.82f, 0.2f, 0.92f, 0.04f)
        b.stroke(0.055f, -0.44f, -0.52f, -0.74f, -0.72f, -0.8f, -0.96f)
        b.stroke(0.055f, 0.44f, -0.52f, 0.74f, -0.72f, 0.8f, -0.96f)
        return b.build()
    }

    fun spark(): FloatArray = GlyphBuilder().quads(
        0.0f, -1.0f, 0.15f, 0.0f, 0.0f, 1.0f, -0.15f, 0.0f,
        -0.62f, 0.0f, 0.0f, -0.13f, 0.62f, 0.0f, 0.0f, 0.13f,
    ).build()

    fun horusEye(): FloatArray {
        val b = GlyphBuilder().offset(-0.14f, 0.04f)
        val upper = quadCurve(x0 = -0.96f, y0 = 0.0f, cx = -0.08f, cy = 0.64f, x1 = 0.76f, y1 = 0.02f, steps = 9)
        b.stroke(0.1f, *appendPoint(upper, 1.3f, 0.02f))
        b.stroke(0.08f, *quadCurve(x0 = -0.96f, y0 = 0.0f, cx = -0.06f, cy = -0.46f, x1 = 0.76f, y1 = 0.02f, steps = 8))
        b.stroke(0.12f, *quadCurve(x0 = -1.0f, y0 = 0.46f, cx = 0.02f, cy = 0.98f, x1 = 1.28f, y1 = 0.52f, steps = 9))
        b.stroke(0.09f, -0.36f, -0.24f, -0.38f, -0.6f, -0.44f, -0.96f)
        b.stroke(
            0.08f,
            0.06f, -0.22f, 0.3f, -0.44f, 0.6f, -0.6f, 0.85f, -0.72f,
            0.98f, -0.86f, 0.95f, -0.99f, 0.83f, -1.03f, 0.74f, -0.96f,
            0.76f, -0.87f, 0.85f, -0.85f,
        )
        return b.build()
    }

    fun djed(): FloatArray {
        val b = GlyphBuilder()
        b.quads(
            -0.36f, -1.0f, 0.36f, -1.0f, 0.32f, -0.88f, -0.32f, -0.88f,
            -0.2f, -0.88f, 0.2f, -0.88f, 0.15f, 0.2f, -0.15f, 0.2f,
        )
        for (k in 0 until 4) {
            val low = 0.2f + k * 0.2f
            val high = low + 0.12f
            val reach = if (k == 3) 0.48f else 0.44f
            b.quads(-reach, low, reach, low, reach, high, -reach, high)
            if (k < 3) {
                b.quads(-0.15f, high, 0.15f, high, 0.15f, high + 0.08f, -0.15f, high + 0.08f)
            }
        }
        b.quads(-0.36f, 0.92f, 0.36f, 0.92f, 0.26f, 1.0f, -0.26f, 1.0f)
        return b.build()
    }

    fun feather(): FloatArray {
        val spine = floatArrayOf(
            0.0f, -0.72f, 0.0f, -0.54f, 0.01f, -0.3f, 0.02f, 0.0f,
            0.03f, 0.26f, 0.06f, 0.48f, 0.11f, 0.64f, 0.19f, 0.77f,
            0.3f, 0.86f, 0.42f, 0.9f, 0.53f, 0.87f, 0.6f, 0.8f,
        )
        val edge = floatArrayOf(0.05f, 0.21f, 0.28f, 0.3f, 0.29f, 0.26f, 0.22f, 0.17f, 0.13f, 0.09f, 0.05f, 0.02f)
        val rachis = FloatArray(edge.size) { min(0.026f, edge[it] * 0.45f) }
        val outer = FloatArray(edge.size) { -edge[it] }
        val inner = FloatArray(edge.size) { -rachis[it] }

        val b = GlyphBuilder()
        b.quads(-0.04f, -1.0f, 0.04f, -1.0f, 0.04f, -0.7f, -0.04f, -0.7f)
        b.band(spine, rachis, edge)
        b.band(spine, outer, inner)
        return b.build()
    }

    fun was(): FloatArray {
        val b = GlyphBuilder()
        b.quads(
            -0.08f, -0.7f, 0.08f, -0.7f, 0.08f, 0.5f, -0.08f, 0.5f,
            -0.3f, -1.0f, -0.16f, -1.0f, 0.03f, -0.7f, -0.08f, -0.7f,
            0.16f, -1.0f, 0.3f, -1.0f, 0.08f, -0.7f, -0.03f, -0.7f,
            -0.08f, 0.5f, 0.08f, 0.5f, 0.26f, 0.78f, 0.06f, 0.86f,
        )
        b.bandStroke(0.15f, floatArrayOf(0.12f, 0.8f, 0.36f, 0.84f, 0.62f, 0.7f))
        b.bandStroke(0.1f, floatArrayOf(0.08f, 0.82f, -0.02f, 1.0f))
        return b.build()
    }

    private fun quadCurve(
        x0: Float,
        y0: Float,
        cx: Float,
        cy: Float,
        x1: Float,
        y1: Float,
        steps: Int,
    ): FloatArray {
        val out = FloatArray((steps + 1) * 2)
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val s = 1.0f - t
            out[i * 2] = s * s * x0 + 2.0f * s * t * cx + t * t * x1
            out[i * 2 + 1] = s * s * y0 + 2.0f * s * t * cy + t * t * y1
        }
        return out
    }

    private fun appendPoint(points: FloatArray, x: Float, y: Float): FloatArray {
        val out = points.copyOf(points.size + 2)
        out[points.size] = x
        out[points.size + 1] = y
        return out
    }
}

private object CurrencyGlyphs {

    fun dollar(): FloatArray {
        val r = 0.34f
        val upper = degArc(cx = 0.0f, cy = r, radius = r, from = 28.0f, to = 270.0f, steps = 16)
        val lower = degArc(cx = 0.0f, cy = -r, radius = r, from = 90.0f, to = -152.0f, steps = 16)
        val b = GlyphBuilder()
        b.bandStroke(0.17f, joinGlyphs(upper, lower.copyOfRange(2, lower.size)))
        b.quads(-0.055f, -0.98f, 0.055f, -0.98f, 0.055f, 0.98f, -0.055f, 0.98f)
        return b.build()
    }

    fun euro(): FloatArray {
        val b = GlyphBuilder()
        b.bandStroke(0.17f, degArc(cx = 0.1f, cy = 0.0f, radius = 0.62f, from = 48.0f, to = 312.0f, steps = 26))
        b.quads(
            -0.82f, 0.06f, 0.16f, 0.06f, 0.16f, 0.2f, -0.82f, 0.2f,
            -0.82f, -0.22f, 0.1f, -0.22f, 0.1f, -0.08f, -0.82f, -0.08f,
        )
        return b.build()
    }

    fun bitcoin(): FloatArray {
        val b = GlyphBuilder()
        b.quads(-0.3f, -0.56f, -0.17f, -0.56f, -0.17f, 0.56f, -0.3f, 0.56f)
        b.bandStroke(
            0.13f,
            joinGlyphs(
                floatArrayOf(-0.24f, 0.5f),
                degArc(cx = 0.06f, cy = 0.27f, radius = 0.23f, from = 90.0f, to = -90.0f, steps = 12),
                floatArrayOf(-0.24f, 0.04f),
            ),
        )
        b.bandStroke(
            0.13f,
            joinGlyphs(
                floatArrayOf(-0.24f, 0.04f),
                degArc(cx = 0.1f, cy = -0.24f, radius = 0.28f, from = 90.0f, to = -90.0f, steps = 12),
                floatArrayOf(-0.24f, -0.52f),
            ),
        )
        b.quads(
            -0.21f, 0.5f, -0.13f, 0.5f, -0.13f, 0.74f, -0.21f, 0.74f,
            -0.03f, 0.5f, 0.05f, 0.5f, 0.05f, 0.74f, -0.03f, 0.74f,
            -0.21f, -0.74f, -0.13f, -0.74f, -0.13f, -0.5f, -0.21f, -0.5f,
            -0.03f, -0.74f, 0.05f, -0.74f, 0.05f, -0.5f, -0.03f, -0.5f,
        )

        val mark = b.build()
        val tilt = Math.toRadians(-14.0)
        val c = cos(tilt).toFloat()
        val sn = sin(tilt).toFloat()
        for (i in mark.indices step 2) {
            val x = mark[i] + 0.04f
            val y = mark[i + 1]
            mark[i] = x * c - y * sn
            mark[i + 1] = x * sn + y * c
        }

        val rim = GlyphBuilder()
        rim.bandStroke(0.1f, degArc(cx = 0.0f, cy = 0.0f, radius = 0.92f, from = 0.0f, to = 360.0f, steps = 44))
        return joinGlyphs(rim.build(), mark)
    }

    fun joinGlyphs(vararg parts: FloatArray): FloatArray {
        val totalLength = parts.sumOf { it.size }
        val out = FloatArray(totalLength)
        var offset = 0
        for (part in parts) {
            part.copyInto(out, destinationOffset = offset)
            offset += part.size
        }
        return out
    }

    private fun degArc(
        cx: Float,
        cy: Float,
        radius: Float,
        from: Float,
        to: Float,
        steps: Int,
    ): FloatArray {
        val points = FloatArray((steps + 1) * 2)
        for (i in 0..steps) {
            val angle = Math.toRadians((from + (to - from) * i / steps).toDouble())
            points[i * 2] = cx + radius * cos(angle).toFloat()
            points[i * 2 + 1] = cy + radius * sin(angle).toFloat()
        }
        return points
    }
}

private class GlyphBuilder {
    private var data = FloatArray(64)
    private var size = 0
    private var offsetX = 0.0f
    private var offsetY = 0.0f

    fun offset(x: Float, y: Float): GlyphBuilder {
        offsetX = x
        offsetY = y
        return this
    }

    fun quads(vararg coords: Float): GlyphBuilder {
        require(coords.size % 8 == 0) { "Quad coordinates must come in multiples of 8" }
        ensureCapacity(coords.size)
        for (i in coords.indices step 2) {
            data[size++] = coords[i] + offsetX
            data[size++] = coords[i + 1] + offsetY
        }
        return this
    }

    fun arc(
        cx: Float,
        cy: Float,
        innerX: Float,
        innerY: Float,
        outerX: Float,
        outerY: Float,
        from: Float,
        to: Float,
        steps: Int,
    ): GlyphBuilder {
        for (i in 0 until steps) {
            val a0 = from.toDouble() + (to - from).toDouble() * i / steps
            val a1 = from.toDouble() + (to - from).toDouble() * (i + 1) / steps
            val c0 = cos(a0).toFloat()
            val s0 = sin(a0).toFloat()
            val c1 = cos(a1).toFloat()
            val s1 = sin(a1).toFloat()
            quads(
                cx + c0 * innerX, cy + s0 * innerY,
                cx + c0 * outerX, cy + s0 * outerY,
                cx + c1 * outerX, cy + s1 * outerY,
                cx + c1 * innerX, cy + s1 * innerY,
            )
        }
        return this
    }

    fun disk(cx: Float, cy: Float, rx: Float, ry: Float, sides: Int): GlyphBuilder {
        val ring = FloatArray(sides * 2)
        for (i in 0 until sides) {
            val a = PI * 2.0 * i / sides + PI / sides
            ring[i * 2] = cx + cos(a).toFloat() * rx
            ring[i * 2 + 1] = cy + sin(a).toFloat() * ry
        }
        for (i in 1 until sides - 1 step 2) {
            val j = min(i + 2, sides - 1)
            quads(
                ring[0], ring[1],
                ring[i * 2], ring[i * 2 + 1],
                ring[(i + 1) * 2], ring[(i + 1) * 2 + 1],
                ring[j * 2], ring[j * 2 + 1],
            )
        }
        return this
    }

    fun stroke(width: Float, vararg points: Float): GlyphBuilder {
        val n = points.size / 2
        if (n < 2) {
            return this
        }

        val half = width * 0.5f
        val nx = FloatArray(n)
        val ny = FloatArray(n)
        for (i in 0 until n) {
            computeMiterNormal(points, i, n, half, nx, ny)
        }

        for (i in 0 until n - 1) {
            val ax = points[i * 2]
            val ay = points[i * 2 + 1]
            val bx = points[i * 2 + 2]
            val by = points[i * 2 + 3]
            quads(
                ax - nx[i], ay - ny[i],
                bx - nx[i + 1], by - ny[i + 1],
                bx + nx[i + 1], by + ny[i + 1],
                ax + nx[i], ay + ny[i],
            )
        }
        return this
    }

    fun bandStroke(width: Float, points: FloatArray): GlyphBuilder {
        val n = points.size / 2
        val low = FloatArray(n) { -width * 0.5f }
        val high = FloatArray(n) { width * 0.5f }
        return band(points, low, high)
    }

    fun band(points: FloatArray, low: FloatArray, high: FloatArray): GlyphBuilder {
        val n = points.size / 2
        val nx = FloatArray(n)
        val ny = FloatArray(n)
        for (i in 0 until n) {
            val a = max(0, i - 1)
            val b = min(n - 1, i + 1)
            val dx = points[b * 2] - points[a * 2]
            val dy = points[b * 2 + 1] - points[a * 2 + 1]
            val length = sqrt(dx * dx + dy * dy)
            if (length > 1.0e-6f) {
                nx[i] = -dy / length
                ny[i] = dx / length
            }
        }

        for (i in 0 until n - 1) {
            val j = i + 1
            val ax = points[i * 2]
            val ay = points[i * 2 + 1]
            val bx = points[j * 2]
            val by = points[j * 2 + 1]
            quads(
                ax + nx[i] * low[i], ay + ny[i] * low[i],
                bx + nx[j] * low[j], by + ny[j] * low[j],
                bx + nx[j] * high[j], by + ny[j] * high[j],
                ax + nx[i] * high[i], ay + ny[i] * high[i],
            )
        }
        return this
    }

    fun build(): FloatArray = data.copyOf(size)

    private fun computeMiterNormal(
        points: FloatArray,
        index: Int,
        count: Int,
        halfWidth: Float,
        outNx: FloatArray,
        outNy: FloatArray,
    ) {
        var sx = 0.0f
        var sy = 0.0f
        var px = 0.0f
        var py = 0.0f

        if (index > 0) {
            val prev = segmentNormal(points, index - 1)
            if (prev != null) {
                px = prev.first
                py = prev.second
                sx += px
                sy += py
            }
        }
        if (index < count - 1) {
            val next = segmentNormal(points, index)
            if (next != null) {
                sx += next.first
                sy += next.second
                if (index == 0) {
                    px = next.first
                    py = next.second
                }
            }
        }

        var len = sqrt(sx * sx + sy * sy)
        if (len < 1.0e-6f) {
            sx = px
            sy = py
            len = 1.0f
        }
        sx /= len
        sy /= len
        val dot = max(0.5f, sx * px + sy * py)
        outNx[index] = sx * halfWidth / dot
        outNy[index] = sy * halfWidth / dot
    }

    private fun segmentNormal(points: FloatArray, segmentIndex: Int): Pair<Float, Float>? {
        val dx = points[segmentIndex * 2 + 2] - points[segmentIndex * 2]
        val dy = points[segmentIndex * 2 + 3] - points[segmentIndex * 2 + 1]
        val len = sqrt(dx * dx + dy * dy)
        return if (len > 1.0e-6f) (-dy / len) to (dx / len) else null
    }

    private fun ensureCapacity(needed: Int) {
        if (size + needed > data.size) {
            data = data.copyOf(max(data.size * 2, size + needed))
        }
    }
}
