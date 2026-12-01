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

import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TungstenHudAndRendererTest {

    @Test
    fun `costToArgb maps low cost to green and high cost to coral red`() {
        val low = TungstenWorldRenderer.costToArgb(0f, alpha = 0xFF)
        val mid = TungstenWorldRenderer.costToArgb(0.5f, alpha = 0xFF)
        val high = TungstenWorldRenderer.costToArgb(1f, alpha = 0xFF)

        val lowR = (low ushr 16) and 0xFF
        val lowG = (low ushr 8) and 0xFF
        val midR = (mid ushr 16) and 0xFF
        val midG = (mid ushr 8) and 0xFF
        val highR = (high ushr 16) and 0xFF
        val highG = (high ushr 8) and 0xFF

        assertTrue(lowG > lowR, "low-cost rollout segment should be green-dominant")
        assertTrue(midR > lowR && midG > highG, "mid-cost rollout segment should be amber")
        assertTrue(highR > highG, "high-cost rollout segment should be red-dominant")
        assertEquals(0xFF, (low ushr 24) and 0xFF)
    }

    @Test
    fun `fanVertexToArgb consumes pre-normalized native vertex cost without double minCost shift`() {
        // Native MppiController already normalizes the 4th vertex float into [0.0f .. 1.0f], even when
        // decision.minCost is negative (forward progress reward) or > 1.0f (near-goal braking).
        val negativeMinDecision = MppiDecision(
            action = NativeControlInput(
                forward = 1,
                strafe = 0,
                jump = false,
                sneak = false,
                sprint = true,
                paddleLeft = false,
                paddleRight = false,
                boost = false,
                yawDelta = 0f,
                pitchDelta = 0f,
            ),
            minCost = -24.5f,
            meanCost = -18.0f,
            predictedDriftCm = 0f,
            exportedFanCount = 1,
            exportedHorizon = 2,
            allUnsafe = false,
            usedBestFallback = false,
            usedMetal = true,
            fanVerticesXYZCost = floatArrayOf(0f, 64f, 0f, 0.0f, 1f, 64f, 0f, 1.0f),
        )
        val optimalColor = TungstenWorldRenderer.fanVertexArgbAt(negativeMinDecision, vertexIndex = 0)
        val lethalColor = TungstenWorldRenderer.fanVertexArgbAt(
            negativeMinDecision.copy(minCost = 5.0f, meanCost = 8.0f),
            vertexIndex = 1,
        )

        val optR = (optimalColor ushr 16) and 0xFF
        val optG = (optimalColor ushr 8) and 0xFF
        val lethR = (lethalColor ushr 16) and 0xFF
        val lethG = (lethalColor ushr 8) and 0xFF

        assertTrue(optG > optR, "0.0f normalized vertex cost must stay green even when decision.minCost < 0")
        assertTrue(lethR > lethG, "1.0f normalized vertex cost must stay coral-red even when decision.minCost > 1")
    }

    @Test
    fun `HudDefaults registers Automation Simulation spec`() {
        val spec = HudDefaults.all["Automation Simulation"]
        assertNotNull(spec)
        assertTrue(spec.enabled)
        assertEquals(HudDefaults.AUTOMATION, spec)
    }
}
