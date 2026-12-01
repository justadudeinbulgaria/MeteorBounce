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
package net.ccbluex.liquidbounce.integration.theme.component.hud

/** Fixed-size history of samples; index 0 is the oldest kept sample. */
class RingBuffer(val capacity: Int) {

    private val data = FloatArray(capacity)
    private var start = 0

    var size = 0
        private set

    fun add(value: Float) {
        if (size < capacity) {
            data[(start + size) % capacity] = value
            size++
        } else {
            data[start] = value
            start = (start + 1) % capacity
        }
    }

    operator fun get(index: Int): Float {
        require(index in 0 until size) { "index $index outside 0 until $size" }
        return data[(start + index) % capacity]
    }

    fun last(): Float? = if (size == 0) null else get(size - 1)

    fun max(): Float? = if (size == 0) null else (0 until size).maxOf(::get)
}
