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
import kotlin.math.ceil

/**
 * The last resort of [HudLayout] on a screen so full that no card order leaves every card a free spot
 * near its own place: the cards are sorted into columns, widest first, without regard to where they
 * were. A column is as wide as its widest card and is filled from the top; the search tries which cards
 * go together until every column is full enough for all of them to fit.
 */
internal object HudColumns {

    /** The search gives up after this many tries, so a screen that cannot hold the cards costs no frame */
    private const val MAX_STEPS = 20_000

    /** Room for float rounding when heights are added up */
    private const val SLACK = 0.01f

    /** A place for every card of [boxes] without overlaps, or null when the search finds none */
    fun pack(boxes: List<HudLayout.Box>, screenW: Float, screenH: Float, gap: Float): Map<Any, BoundingBox2f>? {
        if (boxes.isEmpty() || boxes.any { it.rect.width > screenW || it.rect.height > screenH }) return null
        // Widest first: the first card of a column is its widest, so the column is wide enough for every later one
        val cards = boxes.sortedWith(compareByDescending<HudLayout.Box> { it.rect.width }.thenByDescending { it.rect.height })
        val search = Search(cards.map { it.rect }, screenW, screenH + gap, gap)
        val total = cards.sumOf { (it.rect.height + gap).toDouble() }.toFloat()
        // With more columns than the cards need, more of each column may stay empty
        var columns = ceil(total / search.room).toInt().coerceAtLeast(1)
        while (columns <= cards.size && search.steps <= MAX_STEPS) {
            if (search.columns(0f, columns, columns * search.room - total + SLACK)) {
                return search.rects().mapKeys { (index, _) -> cards[index].key }
            }
            columns++
        }
        return null
    }

    /** Where the column being filled starts, how many columns may still be opened, and the height they may waste */
    private class Rest(val x: Float, val columns: Int, val waste: Float)

    /**
     * Depth-first search over [cards] (widest first). [room] is the height of a column, with one [gap]
     * added, as every card is counted with the gap below it.
     */
    private class Search(val cards: List<BoundingBox2f>, val screenW: Float, val room: Float, val gap: Float) {
        private val used = BooleanArray(cards.size)
        private val found = ArrayList<List<Int>>()
        private val narrowest = cards.minOf { it.width }
        var steps = 0
            private set

        private fun height(index: Int) = cards[index].height + gap

        /** Sorts the cards not [used] yet into at most [columns] columns from [x] on */
        fun columns(x: Float, columns: Int, waste: Float): Boolean {
            // The widest card left opens the next column: some column has to hold it, and it is that column's widest
            val first = used.indexOfFirst { !it }
            if (first < 0) return true
            if (columns == 0 || x + cards[first].width + (columns - 1) * (narrowest + gap) > screenW) return false
            used[first] = true
            val filled = fill(first + 1, height(first), listOf(first), Rest(x, columns, waste))
            if (!filled) used[first] = false
            return filled
        }

        /** Tries the column [column] with and without each card from [from] on that still fits under it */
        private fun fill(from: Int, height: Float, column: List<Int>, rest: Rest): Boolean {
            if (++steps > MAX_STEPS) return false
            val next = (from until cards.size).firstOrNull { !used[it] && height + height(it) <= room }
                ?: return close(height, column, rest)
            used[next] = true
            if (fill(next + 1, height + height(next), column + next, rest)) return true
            used[next] = false
            return fill(next + 1, height, column, rest)
        }

        private fun close(height: Float, column: List<Int>, rest: Rest): Boolean {
            val wasted = room - height
            // A column that could take one more card is never the better choice: only full ones are closed
            val full = cards.indices.none { !used[it] && height + height(it) <= room }
            if (!full || wasted > rest.waste) return false
            found += column
            if (columns(rest.x + cards[column.first()].width + gap, rest.columns - 1, rest.waste - wasted)) return true
            found.removeAt(found.lastIndex)
            return false
        }

        /** The place of every card, by its index in [cards]: columns from the left, cards from the top */
        fun rects(): Map<Int, BoundingBox2f> {
            val rects = HashMap<Int, BoundingBox2f>(cards.size * 2)
            var x = 0f
            for (column in found) {
                var y = 0f
                for (index in column) {
                    val card = cards[index]
                    rects[index] = BoundingBox2f(x, y, x + card.width, y + card.height)
                    y += height(index)
                }
                x += cards[column.first()].width + gap
            }
            return rects
        }
    }
}
