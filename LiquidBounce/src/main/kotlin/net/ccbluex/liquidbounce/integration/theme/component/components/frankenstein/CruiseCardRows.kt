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
package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseView
import net.ccbluex.liquidbounce.frankenstein.cruise.TripView
import net.ccbluex.liquidbounce.frankenstein.cruise.cardStatsRow
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudFormat

/** How a row of the Cruise card is coloured. */
internal enum class CruiseRowTone { VALUE, MUTED, WARN }

internal data class CruiseCardRow(val text: String, val tone: CruiseRowTone = CruiseRowTone.VALUE)

/**
 * The trip rows of the Cruise card as plain text, so their number and their width can be tested
 * without a client. [CruiseHudComponent] draws exactly these rows, with the progress bar after the
 * first [ROWS_ABOVE_BAR].
 */
internal object CruiseCardRows {

    /** The most rows [rows] returns. `HudDefaults.CRUISE` is placed for a card of this height. */
    const val MAX_ROWS = 5

    /** The rows of the compact card, see [compact] */
    const val COMPACT_ROWS = 3

    /**
     * A screen lower than this many GUI pixels gets the compact card: under the Baritone card at its tallest
     * (which ends 124 px down, so this card starts at 126) the full card would reach into the 49 px of
     * armour, hearts and hotbar at the bottom. Pinned in CruiseCardPlaceTest.
     */
    const val COMPACT_BELOW_HEIGHT = 258f

    /** The progress bar is drawn under the rows that tell where the trip stands. */
    const val ROWS_ABOVE_BAR = 3
    const val COMPACT_ROWS_ABOVE_BAR = 2
    const val BAR_HEIGHT = 2f

    /** With a threat listed, the statistics row names the way out for [HINT_SHOWN_MS] of every [HINT_PERIOD_MS]. */
    const val HINT_PERIOD_MS = 10_000L
    const val HINT_SHOWN_MS = 4_000L

    /** The height of everything but the rows as [HudCard] measures it: padding, title and the bar. */
    private const val AROUND_ROWS = HudCard.PADDING + HudCard.TITLE_HEIGHT +
        (BAR_HEIGHT + HudCard.ROW_GAP + 1f) - HudCard.ROW_GAP + HudCard.PADDING

    /** The card's tallest content as [HudCard] measures it: title, [MAX_ROWS] rows and the bar. */
    const val TALLEST = AROUND_ROWS + MAX_ROWS * HudCard.ROW

    /** The same for the compact card. */
    const val TALLEST_COMPACT = AROUND_ROWS + COMPACT_ROWS * HudCard.ROW

    private const val MS_PER_SECOND = 1000L
    private const val SECONDS_PER_MINUTE = 60L
    private const val SEPARATOR = " · "

    /**
     * At most [MAX_ROWS] rows: where to, what is left, what is done, what happened, and the nearest
     * threat or, with none near, how to disengage. While a threat holds the last row, the way out
     * takes turns with the statistics by [nowMs], so the card never stops saying how to take the
     * controls back.
     */
    fun rows(view: CruiseView, trip: TripView, paused: Boolean, nowMs: Long): List<CruiseCardRow> {
        val rows = ArrayList<CruiseCardRow>(MAX_ROWS)
        rows += CruiseCardRow(view.destination ?: HudFormat.UNKNOWN)
        rows += CruiseCardRow(leftRow(trip))
        rows += CruiseCardRow(doneRow(trip, paused))
        val threat = view.nearestThreat
        val hint = view.hint
        // Incidents first: the row is cut at the card's width, and the REST view keeps the fixed order
        val stats = CruiseCardRow(cardStatsRow(trip.pauses, trip.counters), CruiseRowTone.MUTED)
        when {
            threat == null -> {
                rows += stats
                hint?.let { rows += CruiseCardRow(it, CruiseRowTone.MUTED) }
            }

            else -> {
                rows += if (hint != null && hintTurn(nowMs)) CruiseCardRow(hint, CruiseRowTone.MUTED) else stats
                rows += CruiseCardRow(threat, CruiseRowTone.WARN)
            }
        }
        return rows
    }

    /** True on a screen of [screenHeight] GUI pixels that is too low for the full card. */
    fun compact(screenHeight: Float): Boolean = screenHeight < COMPACT_BELOW_HEIGHT

    /** The card's tallest content on a screen of [screenHeight] GUI pixels. */
    fun tallest(screenHeight: Float): Float = if (compact(screenHeight)) TALLEST_COMPACT else TALLEST

    /**
     * The [COMPACT_ROWS] rows of the card on a low screen: what is left, what is done, and one row for the
     * rest. That row is the nearest threat, which takes turns with the way out as in [rows]; with no threat
     * it is the way out, and the statistics only when there is no way out to name. The destination is left
     * to the Baritone card.
     */
    fun compactRows(view: CruiseView, trip: TripView, paused: Boolean, nowMs: Long): List<CruiseCardRow> {
        val hint = view.hint?.let { CruiseCardRow(it, CruiseRowTone.MUTED) }
        val threat = view.nearestThreat?.let { CruiseCardRow(it, CruiseRowTone.WARN) }
        val last = when {
            threat == null -> hint ?: CruiseCardRow(cardStatsRow(trip.pauses, trip.counters), CruiseRowTone.MUTED)
            hint != null && hintTurn(nowMs) -> hint
            else -> threat
        }
        return listOf(CruiseCardRow(leftRow(trip)), CruiseCardRow(doneRow(trip, paused)), last)
    }

    /** True during the part of each period in which the hint replaces the statistics. */
    fun hintTurn(nowMs: Long): Boolean = Math.floorMod(nowMs, HINT_PERIOD_MS) >= HINT_PERIOD_MS - HINT_SHOWN_MS

    /** Distance and time left, and the speed now. */
    fun leftRow(trip: TripView): String {
        val remaining = trip.remaining?.let { "${HudFormat.whole(it)} m" } ?: HudFormat.UNKNOWN
        val left = trip.timeLeftSeconds?.let { "${clock(it.toLong())} left" } ?: HudFormat.UNKNOWN
        return remaining + SEPARATOR + left + SEPARATOR + "${HudFormat.oneDecimal(trip.speed)} m/s"
    }

    /**
     * Time cruised, distance travelled, and the average speed or, during a pause, how long it has lasted.
     * The time carries no word: the row above says "left", and with a word the row no longer fits the
     * card on a trip of ten minutes and ten kilometres.
     */
    fun doneRow(trip: TripView, paused: Boolean): String {
        val cruised = clock(trip.cruisedMs / MS_PER_SECOND)
        val travelled = "${HudFormat.whole(trip.travelled)} m"
        val last = if (paused) {
            "paused ${clock(trip.pausedMs / MS_PER_SECOND)}"
        } else {
            "avg ${HudFormat.oneDecimal(trip.averageSpeed)} m/s"
        }
        return cruised + SEPARATOR + travelled + SEPARATOR + last
    }

    /** Minutes and seconds, "m:ss"; the minutes keep counting past an hour. */
    fun clock(seconds: Long): String {
        val s = seconds.coerceAtLeast(0L)
        val rest = s % SECONDS_PER_MINUTE
        return "${s / SECONDS_PER_MINUTE}:${if (rest < 10) "0" else ""}$rest"
    }
}
