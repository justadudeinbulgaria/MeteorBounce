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
package net.ccbluex.liquidbounce.frankenstein.tungsten.prediction

import net.ccbluex.liquidbounce.frankenstein.tungsten.NativeControlInput

/** Input over a rollout; [planHash] is stable across equal plans and keys the memo cache. */
internal sealed interface ControlPlan {
    val planHash: Long

    /** The player's own captured input for the requested phase (hash supplied by the input at query time). */
    data object Observed : ControlPlan {
        override val planHash: Long = OBSERVED_HASH
    }

    class Constant(val c: NativeControlInput) : ControlPlan {
        override val planHash: Long = mix(TAG_CONSTANT, inputHash(c))
    }

    class PerTick(val c: Array<NativeControlInput>) : ControlPlan {
        override val planHash: Long = c.fold(mix(TAG_PER_TICK, c.size.toLong())) { h, u -> mix(h, inputHash(u)) }
    }

    /** Segments of (startTick, input), startTick ascending from 0. */
    class Piecewise(val segs: List<Pair<Int, NativeControlInput>>) : ControlPlan {
        override val planHash: Long =
            segs.fold(mix(TAG_PIECEWISE, segs.size.toLong())) { h, (t, u) -> mix(mix(h, t.toLong()), inputHash(u)) }
    }

    companion object {
        private const val OBSERVED_HASH = 0x0B5E_12ED_0000_0001L
        private const val TAG_CONSTANT = 0x00C0_57A7L
        private const val TAG_PER_TICK = 0x0007_1C4BL
        private const val TAG_PIECEWISE = 0x0091_ECE5L

        /** 64-bit hash of every simulated field of [u]. */
        fun inputHash(u: NativeControlInput): Long {
            var bits = (u.forward + 2).toLong() or ((u.strafe + 2).toLong() shl 3)
            val flags = listOf(u.jump, u.sneak, u.sprint, u.paddleLeft, u.paddleRight, u.boost, u.forceSafeWalk,
                u.ignoreLedgeClip)
            flags.forEachIndexed { i, b -> if (b) bits = bits or (1L shl (6 + i)) }
            return mix(mix(bits, u.yawDelta.toRawBits().toLong()), u.pitchDelta.toRawBits().toLong())
        }

        /** splitmix64-style combine. */
        fun mix(h: Long, v: Long): Long {
            var z = h * -0x61c8864680b583ebL + v
            z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
            z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
            return z xor (z ushr 31)
        }
    }
}
