package net.ccbluex.liquidbounce.integration.theme.component.components.frankenstein

import net.ccbluex.liquidbounce.frankenstein.cruise.CruiseView
import net.ccbluex.liquidbounce.frankenstein.cruise.TripCounters
import net.ccbluex.liquidbounce.frankenstein.cruise.TripView
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudCard
import net.ccbluex.liquidbounce.integration.theme.component.hud.HudDefaults
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CruiseCardRowsTest {

    private fun trip(
        cruisedMs: Long = 754_000,
        travelled: Double = 12345.0,
        averageSpeed: Double = 33.2,
        remaining: Double? = 12345.0,
        timeLeftSeconds: Int? = 754,
    ) = TripView(
        cruisedMs = cruisedMs, pausedMs = 754_000, travelled = travelled, speed = 33.2, averageSpeed = averageSpeed,
        remaining = remaining, timeLeftSeconds = timeLeftSeconds, progress = 0.5f, pauses = 1,
        counters = TripCounters(rockets = 3),
    )

    private fun view(threat: String?, hint: String?) = CruiseView(
        enabled = true, engaged = true, phase = "ENGAGED", blockedBy = null, driver = "Flying", status = "Flying",
        destination = "1000, 64, -2000", pauseReason = null, trip = null, stats = "", nearestThreat = threat, hint = hint,
        cameraYaw = 0f, cameraPitch = 0f, bodyYaw = 0f, bodyPitch = 0f, renderYaw = 0f, renderPitch = 0f,
        perspective = "FIRST_PERSON",
    )

    /**
     * The advance of each glyph in vanilla's default font, in GUI pixels: six for most, less for the
     * narrow ones. Enough for the characters the trip rows are made of.
     */
    private fun width(text: String): Int = text.sumOf { c ->
        when (c) {
            'i', '.', ':', ',', '!', '·' -> 2
            'l' -> 3
            't', ' ', 'I' -> 4
            'f', 'k' -> 5
            else -> 6
        }.toInt()
    }

    private val inner = (HudDefaults.CRUISE.width - 2 * HudCard.PADDING).toInt()

    @Test fun `the done row names time, distance and the average speed with its unit`() {
        assertEquals("12:34 · 12345 m · avg 33.2 m/s", CruiseCardRows.doneRow(trip(), paused = false))
        assertEquals("12:34 · 12345 m · paused 12:34", CruiseCardRows.doneRow(trip(), paused = true))
        assertEquals("12345 m · 12:34 left · 33.2 m/s", CruiseCardRows.leftRow(trip()))
        assertEquals("0:07", CruiseCardRows.clock(7))
    }

    @Test fun `the trip rows fit the card's width on a long trip`() {
        // An elytra trip of ten minutes and ten kilometres, and one of a hundred minutes and 180 km; the pause
        // is 12:34 in both (a pause of 100:00 on the longer trip would be 2 px too wide and lose its last digit)
        val long = trip(cruisedMs = 6_000_000, travelled = 180_000.0, remaining = 180_000.0, timeLeftSeconds = 6_000)
        for (t in listOf(trip(), long)) {
            for (row in listOf(CruiseCardRows.leftRow(t), CruiseCardRows.doneRow(t, false), CruiseCardRows.doneRow(t, true))) {
                assertTrue(width(row) <= inner, "'$row' is ${width(row)} px wide, the card has $inner")
            }
        }
    }

    @Test fun `the card has at most five rows, and its default height is its tallest content`() {
        val hint = "Disengage: G · double-tap W"
        val counts = listOf(view("Lava 6 m ahead", hint), view(null, hint), view("Lava 6 m", null), view(null, null))
            .flatMap { v -> listOf(0L, 9_000L).map { CruiseCardRows.rows(v, trip(), paused = false, nowMs = it).size } }
        assertEquals(CruiseCardRows.MAX_ROWS, counts.max())
        assertEquals(listOf(5, 5, 5, 5, 5, 5, 4, 4), counts)
        // What HudCard measures for a title, five rows and the thin bar; the place tests rely on it
        assertEquals(83f, CruiseCardRows.TALLEST)
        assertEquals(CruiseCardRows.TALLEST, HudDefaults.CRUISE.height)
    }

    @Test fun `the compact card has three rows and keeps the threat and the way out`() {
        val hint = "Disengage: G"
        fun texts(v: CruiseView, ms: Long) = CruiseCardRows.compactRows(v, trip(), paused = false, nowMs = ms).map { it.text }
        val left = "12345 m · 12:34 left · 33.2 m/s"
        val done = "12:34 · 12345 m · avg 33.2 m/s"
        assertEquals(listOf(left, done, hint), texts(view(null, hint), 0))
        assertEquals(listOf(left, done, "Pauses 1 · Rockets 3"), texts(view(null, null), 0))
        assertEquals(listOf(left, done, "Lava 6 m"), texts(view("Lava 6 m", null), 9_000))
        // The threat holds the last row and gives it to the way out for four seconds of every ten
        assertEquals(listOf(left, done, "Lava 6 m"), texts(view("Lava 6 m", hint), 0))
        assertEquals(listOf(left, done, hint), texts(view("Lava 6 m", hint), 6_000))
        val tones = CruiseCardRows.compactRows(view("Lava 6 m", hint), trip(), paused = true, nowMs = 0).map { it.tone }
        assertEquals(listOf(CruiseRowTone.VALUE, CruiseRowTone.VALUE, CruiseRowTone.WARN), tones)
        // What HudCard measures for a title, three rows and the thin bar
        assertEquals(61f, CruiseCardRows.TALLEST_COMPACT)
        assertEquals(CruiseCardRows.COMPACT_ROWS, texts(view("Lava 6 m", hint), 0).size)
        assertTrue(CruiseCardRows.COMPACT_ROWS_ABOVE_BAR < CruiseCardRows.COMPACT_ROWS)
    }

    @Test fun `without a threat the card shows the statistics and the way out`() {
        val rows = CruiseCardRows.rows(view(null, "Disengage: G"), trip(), paused = false, nowMs = 0)
        assertEquals(listOf("Pauses 1 · Rockets 3", "Disengage: G"), rows.takeLast(2).map { it.text })
        assertEquals(listOf(CruiseRowTone.MUTED, CruiseRowTone.MUTED), rows.takeLast(2).map { it.tone })
    }

    @Test fun `with a threat listed the way out takes turns with the statistics`() {
        val v = view("Player Steve 23 m", "Disengage: G")
        fun at(ms: Long) = CruiseCardRows.rows(v, trip(), paused = false, nowMs = ms).takeLast(2)
        // The threat keeps the last row all the time
        for (ms in 0L until 2 * CruiseCardRows.HINT_PERIOD_MS step 500) {
            assertEquals(CruiseCardRow("Player Steve 23 m", CruiseRowTone.WARN), at(ms).last())
        }
        assertEquals("Pauses 1 · Rockets 3", at(0).first().text)
        assertEquals("Pauses 1 · Rockets 3", at(5_999).first().text)
        assertEquals("Disengage: G", at(6_000).first().text)
        assertEquals("Disengage: G", at(9_999).first().text)
        assertEquals("Pauses 1 · Rockets 3", at(10_000).first().text)
        // No bind and no movement-key rule: nothing to take turns with
        val bare = CruiseCardRows.rows(view("Lava 6 m", null), trip(), paused = false, nowMs = 9_000).takeLast(2)
        assertEquals(listOf("Pauses 1 · Rockets 3", "Lava 6 m"), bare.map { it.text })
    }
}
