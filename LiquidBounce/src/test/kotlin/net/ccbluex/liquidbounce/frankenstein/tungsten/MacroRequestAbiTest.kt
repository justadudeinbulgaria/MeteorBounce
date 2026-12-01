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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout

/** `TungstenMacroRequestPod` layout: throwawayCount is appended at offset 80 so offsets 0..79 never move */
class MacroRequestAbiTest {

    private fun request(throwawayCount: Int = Int.MAX_VALUE) = MacroPlanRequest(
        startX = 1, startY = 64, startZ = -2,
        goalType = MacroGoalKind.EXACT_BLOCK, goalX = 9, goalY = 65, goalZ = 3,
        hasThrowaway = true, canSwimLava = true, throwawayCount = throwawayCount,
    )

    private fun encode(req: MacroPlanRequest, block: (MemorySegment) -> Unit) {
        Arena.ofConfined().use { arena ->
            val seg = arena.allocate(TungstenAbi.MACRO_REQ_BYTES, 8L)
            TungstenAbi.writeMacroRequest(seg, req)
            block(seg)
        }
    }

    @Test
    fun `pod is 88 bytes with the hotbar block count at offset 80`() {
        assertEquals(88L, TungstenAbi.MACRO_REQ_BYTES)
        encode(request(throwawayCount = 5)) { seg ->
            assertEquals(5, seg.get(ValueLayout.JAVA_INT, 80L))
            assertEquals(1.toByte(), seg.get(ValueLayout.JAVA_BYTE, 76L), "hasThrowaway stays at 76")
            assertEquals(1.toByte(), seg.get(ValueLayout.JAVA_BYTE, 79L), "canSwimLava stays at 79")
            assertEquals(9, seg.get(ValueLayout.JAVA_INT, 16L))
            assertEquals(0, seg.get(ValueLayout.JAVA_INT, 84L), "tail padding is zeroed")
        }
    }

    @Test
    fun `default request leaves the native budget unlimited`() {
        encode(request()) { seg -> assertEquals(Int.MAX_VALUE, seg.get(ValueLayout.JAVA_INT, 80L)) }
    }
}
