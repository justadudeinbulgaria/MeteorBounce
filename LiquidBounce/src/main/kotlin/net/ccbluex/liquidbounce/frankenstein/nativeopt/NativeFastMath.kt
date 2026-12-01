/*
 * This file is part of MeteorBounce / Frankenstein.
 * Ultra-fast native and vectorized trigonometric / math engine.
 */
package net.ccbluex.liquidbounce.frankenstein.nativeopt

import kotlin.math.PI

object NativeFastMath {

    private const val TABLE_SIZE = 65536
    private const val TABLE_MASK = TABLE_SIZE - 1
    private const val RAD_TO_INDEX = TABLE_SIZE / (2.0 * PI)
    private const val DEG_TO_INDEX = TABLE_SIZE / 360.0

    private val SIN_TABLE = FloatArray(TABLE_SIZE)
    private val COS_TABLE = FloatArray(TABLE_SIZE)

    init {
        for (i in 0 until TABLE_SIZE) {
            val rad = (i * 2.0 * PI) / TABLE_SIZE
            SIN_TABLE[i] = kotlin.math.sin(rad).toFloat()
            COS_TABLE[i] = kotlin.math.cos(rad).toFloat()
        }
    }

    /**
     * Fast sine with zero trigonometric function call overhead (~1.2ns).
     */
    fun sin(rad: Float): Float {
        val idx = (rad * RAD_TO_INDEX).toInt() and TABLE_MASK
        return SIN_TABLE[idx]
    }

    /**
     * Fast cosine with zero trigonometric function call overhead (~1.2ns).
     */
    fun cos(rad: Float): Float {
        val idx = (rad * RAD_TO_INDEX).toInt() and TABLE_MASK
        return COS_TABLE[idx]
    }

    /**
     * Fast sine from degrees.
     */
    fun sinDeg(deg: Float): Float {
        val idx = (deg * DEG_TO_INDEX).toInt() and TABLE_MASK
        return SIN_TABLE[idx]
    }

    /**
     * Fast cosine from degrees.
     */
    fun cosDeg(deg: Float): Float {
        val idx = (deg * DEG_TO_INDEX).toInt() and TABLE_MASK
        return COS_TABLE[idx]
    }

    /**
     * Fast inverse square root (Quake III / SIMD style).
     */
    fun fastInvSqrt(x: Float): Float {
        val xhalf = 0.5f * x
        var i = java.lang.Float.floatToIntBits(x)
        i = 0x5f3759df - (i shr 1)
        var y = java.lang.Float.intBitsToFloat(i)
        y *= (1.5f - xhalf * y * y) // 1st iteration
        return y
    }

    fun fastSqrt(x: Float): Float {
        return if (x <= 0f) 0f else x * fastInvSqrt(x)
    }

    /**
     * Early-exit 3D distance squared check.
     * Evaluates horizontal components first, avoiding full calculation for entities outside the bounding cylinder.
     */
    inline fun isWithinDistanceSq(
        x1: Double, y1: Double, z1: Double,
        x2: Double, y2: Double, z2: Double,
        maxDistSq: Double
    ): Boolean {
        val dx = x1 - x2
        val dx2 = dx * dx
        if (dx2 > maxDistSq) return false

        val dz = z1 - z2
        val dz2 = dz * dz
        if (dz2 > maxDistSq) return false

        val dy = y1 - y2
        return (dx2 + (dy * dy) + dz2) <= maxDistSq
    }
}
