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
package net.ccbluex.liquidbounce.frankenstein.split

import java.net.InetSocketAddress
import java.net.SocketAddress

private const val MIN_INNER_WINDOW_WIDTH = 320
private const val MIN_INNER_WINDOW_HEIGHT = 240
private const val MAIN_70_PERCENT_NUMERATOR = 70L
private const val PERCENT_DENOMINATOR = 100L

/**
 * Pure geometry helpers for Split Client multi-window tiling and monitor selection.
 */
object SplitWindowGeometry {

    /**
     * Splits [workArea] into a non-overlapping `(primaryRect, secondaryRect)` pair covering
     * 100% of [workArea] for [layout]. When [swapSides] is `true`, Primary and Secondary
     * swap positions while preserving layout proportions (e.g., 70% stays with Primary).
     */
    @JvmStatic
    fun computeTilePair(
        workArea: SplitRect,
        layout: SplitLayout,
        swapSides: Boolean,
    ): Pair<SplitRect, SplitRect> {
        val safeWidth = workArea.width.coerceAtLeast(2)
        val safeHeight = workArea.height.coerceAtLeast(2)

        return when (layout) {
            SplitLayout.SIDE_BY_SIDE_50_50 -> {
                val leftWidth = safeWidth / 2
                val rightWidth = safeWidth - leftWidth
                val left = SplitRect(workArea.x, workArea.y, leftWidth, safeHeight)
                val right = SplitRect(workArea.x + leftWidth, workArea.y, rightWidth, safeHeight)
                if (swapSides) right to left else left to right
            }
            SplitLayout.TOP_BOTTOM_50_50 -> {
                val topHeight = safeHeight / 2
                val bottomHeight = safeHeight - topHeight
                val top = SplitRect(workArea.x, workArea.y, safeWidth, topHeight)
                val bottom = SplitRect(workArea.x, workArea.y + topHeight, safeWidth, bottomHeight)
                if (swapSides) bottom to top else top to bottom
            }
            SplitLayout.MAIN_70_ALT_30 -> {
                val mainWidth = ((safeWidth.toLong() * MAIN_70_PERCENT_NUMERATOR) / PERCENT_DENOMINATOR)
                    .toInt()
                    .coerceIn(1, safeWidth - 1)
                val altWidth = safeWidth - mainWidth
                if (swapSides) {
                    val altLeft = SplitRect(workArea.x, workArea.y, altWidth, safeHeight)
                    val mainRight = SplitRect(workArea.x + altWidth, workArea.y, mainWidth, safeHeight)
                    mainRight to altLeft
                } else {
                    val mainLeft = SplitRect(workArea.x, workArea.y, mainWidth, safeHeight)
                    val altRight = SplitRect(workArea.x + mainWidth, workArea.y, altWidth, safeHeight)
                    mainLeft to altRight
                }
            }
        }
    }

    /**
     * Converts an [outer] decorated tile rectangle into the GLFW inner content rectangle by
     * subtracting window frame decoration insets (unless [borderless] is `true`), clamping the
     * minimum inner content size to `320x240`.
     */
    @JvmStatic
    fun insetForWindowDecorations(
        outer: SplitRect,
        frameLeft: Int,
        frameTop: Int,
        frameRight: Int,
        frameBottom: Int,
        borderless: Boolean,
    ): SplitRect {
        if (borderless) {
            return SplitRect(
                x = outer.x,
                y = outer.y,
                width = outer.width.coerceAtLeast(MIN_INNER_WINDOW_WIDTH),
                height = outer.height.coerceAtLeast(MIN_INNER_WINDOW_HEIGHT),
            )
        }

        val safeLeft = frameLeft.coerceAtLeast(0)
        val safeTop = frameTop.coerceAtLeast(0)
        val safeRight = frameRight.coerceAtLeast(0)
        val safeBottom = frameBottom.coerceAtLeast(0)

        return SplitRect(
            x = outer.x + safeLeft,
            y = outer.y + safeTop,
            width = (outer.width - safeLeft - safeRight).coerceAtLeast(MIN_INNER_WINDOW_WIDTH),
            height = (outer.height - safeTop - safeBottom).coerceAtLeast(MIN_INNER_WINDOW_HEIGHT),
        )
    }

    /**
     * Returns the index in [monitorAreas] containing [windowCenter], or the monitor whose
     * center is closest when [windowCenter] lies slightly outside all monitor work areas.
     */
    @JvmStatic
    fun selectBestMonitorIndex(
        windowCenter: Pair<Int, Int>,
        monitorAreas: List<SplitRect>,
    ): Int {
        if (monitorAreas.isEmpty()) {
            return -1
        }

        val (cx, cy) = windowCenter
        val containingIndex = monitorAreas.indexOfFirst { rect ->
            cx >= rect.x && cx < rect.x + rect.width && cy >= rect.y && cy < rect.y + rect.height
        }
        if (containingIndex >= 0) {
            return containingIndex
        }

        var bestIndex = 0
        var bestDistanceSq = Double.MAX_VALUE
        for (i in monitorAreas.indices) {
            val rect = monitorAreas[i]
            val dx = cx.toDouble() - (rect.x + rect.width / 2.0)
            val dy = cy.toDouble() - (rect.y + rect.height / 2.0)
            val distanceSq = dx * dx + dy * dy
            if (distanceSq < bestDistanceSq) {
                bestDistanceSq = distanceSq
                bestIndex = i
            }
        }
        return bestIndex
    }
}

/**
 * Authorization predicate governing whether the IntegratedServer login listener may accept a
 * loopback offline-mode login for a Split Client Secondary instance.
 */
object SplitLocalLanAuthorizer {

    /**
     * Returns `true` ONLY when:
     * 1. [isLocalSplitPublished] is `true`,
     * 2. [remoteAddress] is a resolved loopback [InetSocketAddress] (`127.0.0.1` / `::1`), and
     * 3. [requestedUsername] matches [allowedOfflineUsername] (non-blank, case-insensitive).
     */
    @JvmStatic
    fun shouldAcceptOfflineLoopbackLogin(
        isLocalSplitPublished: Boolean,
        remoteAddress: SocketAddress?,
        requestedUsername: String?,
        allowedOfflineUsername: String?,
    ): Boolean {
        if (!isLocalSplitPublished) {
            return false
        }
        if (requestedUsername.isNullOrBlank() || allowedOfflineUsername.isNullOrBlank()) {
            return false
        }
        if (!requestedUsername.equals(allowedOfflineUsername, ignoreCase = true)) {
            return false
        }
        val inetSocket = remoteAddress as? InetSocketAddress ?: return false
        val inetAddress = inetSocket.address ?: return false
        return inetAddress.isLoopbackAddress
    }
}
