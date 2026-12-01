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

import net.ccbluex.liquidbounce.render.engine.type.BoundingBox2f

/**
 * Keeps HUD cards from overlapping. Cards are grouped by anchor; within a group they are taken in
 * screen order (top-down, or bottom-up for [Box.growsUp]) and a card that would overlap any card
 * placed before it, from any group, moves just past it. A stack that runs off the screen continues
 * in a new column. If a card still finds no room, the whole layout is redone largest card first,
 * each at the free spot nearest to where it wants to be; and if that leaves a card without room as
 * well, [HudColumns] sorts all of them into columns. Cards that touch nothing stay where they were
 * put, and every card is kept inside the screen.
 */
object HudLayout {

    /**
     * [growsUp] for bottom anchors, [growsLeft] for right anchors: the direction a new column
     * opens when a stack runs off the screen.
     */
    data class Box(
        val key: Any,
        val group: Any,
        val rect: BoundingBox2f,
        val growsUp: Boolean,
        val growsLeft: Boolean = false,
    )

    /** A stack opens at most this many extra columns before giving up on a free spot */
    private const val MAX_COLUMNS = 6

    fun resolve(boxes: List<Box>, screenW: Float, screenH: Float, gap: Float = 2f): Map<Any, BoundingBox2f> {
        val result = HashMap<Any, BoundingBox2f>(boxes.size * 2)
        // Every card avoids every card placed before it, whatever its anchor. Small groups (single
        // cards such as Baritone or the target card) go first, so long stacks flow around them
        // (unless the crowded fallback below has to move everything).
        val placed = ArrayList<BoundingBox2f>(boxes.size)
        for (group in boxes.groupBy { it.group }.values.sortedBy { it.size }) {
            placeGroup(group, screenW, screenH, gap, placed, result)
        }
        if (!anyOverlap(placed)) return result
        return packCrowded(boxes, screenW, screenH, gap) ?: HudColumns.pack(boxes, screenW, screenH, gap) ?: result
    }

    /**
     * A crowded screen where stacking left a card without room: place every card, largest first,
     * at the free spot nearest to where it wants to be. Null when even that leaves no room.
     */
    private fun packCrowded(boxes: List<Box>, screenW: Float, screenH: Float, gap: Float): Map<Any, BoundingBox2f>? {
        val placed = ArrayList<BoundingBox2f>(boxes.size)
        val result = HashMap<Any, BoundingBox2f>(boxes.size * 2)
        for (box in boxes.sortedByDescending { it.rect.width * it.rect.height }) {
            val wanted = HudGeometry.clamp(box.rect, screenW, screenH)
            val rect = if (fits(wanted, placed, screenW, screenH)) {
                wanted
            } else {
                freeSpot(wanted, placed, screenW, screenH, gap) ?: return null
            }
            placed += rect
            result[box.key] = rect
        }
        return result
    }

    private fun anyOverlap(rects: List<BoundingBox2f>): Boolean =
        rects.indices.any { i -> (i + 1 until rects.size).any { j -> overlaps(rects[i], rects[j]) } }

    @Suppress("LongParameterList")
    private fun placeGroup(
        group: List<Box>,
        screenW: Float,
        screenH: Float,
        gap: Float,
        placed: MutableList<BoundingBox2f>,
        result: MutableMap<Any, BoundingBox2f>,
    ) {
        val stack = Stack(group.first().growsUp, group.first().growsLeft, Area(screenW, screenH, gap), placed)
        val ordered = if (stack.growsUp) group.sortedByDescending { it.rect.yMax } else group.sortedBy { it.rect.yMin }
        for (box in ordered) {
            result[box.key] = stack.place(box.rect)
        }
    }

    /** One group's stack of cards, placed card by card among the cards [placed] so far */
    private class Stack(
        val growsUp: Boolean,
        val growsLeft: Boolean,
        val area: Area,
        val placed: MutableList<BoundingBox2f>,
    ) {
        private val column = ArrayList<BoundingBox2f>()

        /** Every column starts where the stack's first card sits (its top, or bottom when growing up) */
        private var edge: Float? = null

        /** Once the stack has wrapped, later cards continue in the newest column */
        private var wrapped = false

        fun place(wanted: BoundingBox2f): BoundingBox2f {
            var rect = pushPast(inCurrentColumn(HudGeometry.clamp(wanted, area.width, area.height)), placed, growsUp, area.gap)

            // Off the screen (or on another card after being kept inside it): next columns
            val edge = edge
            if (edge != null && column.isNotEmpty() && !fits(rect, placed, area.width, area.height)) {
                rect = wrapIntoColumns(rect, column, edge, placed, area, growsUp, growsLeft)
                column.clear()
                wrapped = true
            }
            rect = HudGeometry.clamp(rect, area.width, area.height)

            // No column has room: the free spot nearest to where the card wants to be, outside any column
            val inColumn = fits(rect, placed, area.width, area.height)
            if (!inColumn) {
                rect = freeSpot(wanted, placed, area.width, area.height, area.gap) ?: rect
            }
            placed += rect
            if (inColumn) column += rect
            if (this.edge == null) this.edge = if (growsUp) rect.yMax else rect.yMin
            return rect
        }

        private fun inCurrentColumn(rect: BoundingBox2f): BoundingBox2f {
            if (!wrapped || column.isEmpty()) return rect
            val x = if (growsLeft) column.first().xMax - rect.width else column.first().xMin
            return rect.copy(xMin = x, xMax = x + rect.width)
        }
    }

    /**
     * The free position nearest to [wanted]. Candidates line up with the screen edges and the edges
     * of placed cards, which is where a free spot for a card always starts; null when none fits.
     */
    private fun freeSpot(
        wanted: BoundingBox2f,
        placed: List<BoundingBox2f>,
        screenW: Float,
        screenH: Float,
        gap: Float,
    ): BoundingBox2f? {
        val w = wanted.width
        val h = wanted.height
        val xs = buildList {
            add(0f)
            add(screenW - w)
            for (p in placed) {
                add(p.xMax + gap)
                add(p.xMin - gap - w)
            }
        }
        val ys = buildList {
            add(0f)
            add(screenH - h)
            for (p in placed) {
                add(p.yMax + gap)
                add(p.yMin - gap - h)
            }
        }
        var best: BoundingBox2f? = null
        var bestDistance = Float.MAX_VALUE
        for (x in xs) {
            for (y in ys) {
                val distance = kotlin.math.abs(x - wanted.xMin) + kotlin.math.abs(y - wanted.yMin)
                if (distance >= bestDistance) continue
                val candidate = BoundingBox2f(x, y, x + w, y + h)
                if (fits(candidate, placed, screenW, screenH)) {
                    best = candidate
                    bestDistance = distance
                }
            }
        }
        return best
    }

    /** Inside the screen and clear of every placed card */
    private fun fits(rect: BoundingBox2f, placed: List<BoundingBox2f>, screenW: Float, screenH: Float) =
        rect.xMin >= 0f && rect.yMin >= 0f && rect.xMax <= screenW && rect.yMax <= screenH &&
            placed.none { overlaps(it, rect) }

    private class Area(val width: Float, val height: Float, val gap: Float)

    /**
     * Tries the columns beside [column], each starting at the stack's [edge], until one has room
     * (at most [MAX_COLUMNS]); returns the last position tried.
     */
    @Suppress("LongParameterList")
    private fun wrapIntoColumns(
        start: BoundingBox2f,
        column: List<BoundingBox2f>,
        edge: Float,
        placed: List<BoundingBox2f>,
        area: Area,
        growsUp: Boolean,
        growsLeft: Boolean,
    ): BoundingBox2f {
        var rect = start
        var tried: List<BoundingBox2f> = column
        repeat(MAX_COLUMNS) {
            val candidate = nextColumn(rect, tried, edge, growsUp, growsLeft, area.gap)
            rect = pushPast(candidate, placed, growsUp, area.gap)
            if (fits(rect, placed, area.width, area.height)) return rect
            tried = listOf(candidate)
        }
        return rect
    }

    /** [rect] moved to a new column beside [column], starting at the stack's [edge] */
    private fun nextColumn(
        rect: BoundingBox2f,
        column: List<BoundingBox2f>,
        edge: Float,
        growsUp: Boolean,
        growsLeft: Boolean,
        gap: Float,
    ): BoundingBox2f {
        val x = if (growsLeft) column.minOf { it.xMin } - gap - rect.width else column.maxOf { it.xMax } + gap
        val y = if (growsUp) edge - rect.height else edge
        return BoundingBox2f(x, y, x + rect.width, y + rect.height)
    }

    /** Moves [start] down (or up) past every placed card it overlaps; each placed card at most once */
    private fun pushPast(start: BoundingBox2f, placed: List<BoundingBox2f>, growsUp: Boolean, gap: Float): BoundingBox2f {
        var rect = start
        repeat(placed.size) {
            val hit = placed.firstOrNull { overlaps(it, rect) } ?: return rect
            val y = if (growsUp) hit.yMin - gap - rect.height else hit.yMax + gap
            rect = rect.copy(yMin = y, yMax = y + rect.height)
        }
        return rect
    }

    private fun overlaps(a: BoundingBox2f, b: BoundingBox2f) =
        a.xMin < b.xMax && b.xMin < a.xMax && a.yMin < b.yMax && b.yMin < a.yMax
}
